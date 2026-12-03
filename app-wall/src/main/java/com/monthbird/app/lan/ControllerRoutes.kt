package com.monthbird.app.lan

import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.pairing.ControllerRole
import fi.iki.elonen.NanoHTTPD.Response
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * The people paired with this hub: their profiles, roles and removal.
 *
 * A member's profile is per-hub, not global: the same person can be "Dad" on
 * the kitchen wall and a plain name on another. Roles are wall-level, and the
 * rules for who may change whom are here because they are one ladder:
 *
 * - OWNER may change anyone and may transfer ownership.
 * - ADMIN may only manage EDITOR and VIEWER.
 * - Nobody may change their own role.
 */
class ControllerRoutes(ctx: LanContext) : Routes(ctx) {

    fun list(): Response {
        val controllers = runBlocking { ctx.settings.pairedControllers() }
        val profiles = runBlocking {
            ctx.settings.ensureMemberProfilesMigrated()
            ctx.settings.memberProfiles()
        }.associateBy { it.fingerprint }
        val arr = JSONArray()
        controllers.forEach { c ->
            arr.put(LanJson.member(profiles[c.fingerprint] ?: LanJson.fallbackProfile(c), c.role))
        }
        return json(Response.Status.OK, JSONObject().put("ok", true).put("controllers", arr))
    }

    fun updateProfile(body: JSONObject): Response {
        val actor = caller() ?: return forbidden("pair a controller first")
        return withGate(body) { opId ->
            val current = runBlocking { ctx.settings.memberProfile(actor.fingerprint) }
                ?: MemberProfile(
                    fingerprint = actor.fingerprint,
                    displayName = actor.controllerName.ifBlank { "Member" },
                )
            val name = if (body.has("display_name")) {
                body.optString("display_name").trim().take(MemberProfile.MAX_NAME)
                    .ifEmpty { current.displayName }
            } else current.displayName
            val avatar = if (body.has("avatar")) {
                body.optString("avatar").trim().take(MemberProfile.MAX_AVATAR)
            } else current.avatar
            val familyRole = if (body.has("family_role")) {
                body.optString("family_role").trim().take(MemberProfile.MAX_ROLE)
            } else current.familyRole
            val color = if (body.has("color_index")) {
                val raw = body.optInt("color_index", -1)
                if (raw !in 0 until MemberProfile.COLOR_COUNT) {
                    return@withGate badRequest(
                        "color_index must be 0..${MemberProfile.COLOR_COUNT - 1}"
                    )
                }
                raw
            } else current.colorIndex

            if (color != current.colorIndex) {
                val others = runBlocking { ctx.settings.memberProfiles() }
                if (MemberProfile.isColorTaken(others, color, actor.fingerprint)) {
                    return@withGate badRequest("color_index already used by another member")
                }
            }

            val profile = current.copy(
                displayName = name,
                avatar = avatar,
                familyRole = familyRole,
                colorIndex = color,
                updatedAt = System.currentTimeMillis() / 1000,
            )
            runBlocking {
                ctx.settings.upsertMemberProfile(profile)
                if (color != current.colorIndex) recolorSubscriptions(actor.fingerprint, color)
            }
            ctx.bump(type = "profile", entityId = actor.fingerprint, opId = opId)
            json(
                Response.Status.OK,
                JSONObject().put("ok", true).put("profile", profile.toJson()),
            )
        }
    }

    /** A member owns one colour; their subscriptions follow them when it changes. */
    private suspend fun recolorSubscriptions(fingerprint: String, colorIndex: Int) {
        val subs = ctx.settings.subscriptionsFlow.first()
        if (subs.none { it.ownerFingerprint == fingerprint }) return
        ctx.settings.setSubscriptions(
            subs.map {
                if (it.ownerFingerprint == fingerprint) it.copy(colorIndex = colorIndex) else it
            }
        )
    }

    fun renameDevice(body: JSONObject): Response {
        val name = body.optString("name").trim().take(32)
        if (name.isEmpty()) return badRequest("name required")
        return withGate(body) { opId ->
            runBlocking { ctx.settings.setDeviceName(name) }
            ctx.bump(type = "device", entityId = "name", opId = opId)
            json(
                Response.Status.OK,
                JSONObject().put("ok", true).put("device_name", name),
            )
        }
    }

    fun setRole(body: JSONObject): Response {
        return withGate(body) { opId ->
            val fingerprint = body.optString("fingerprint").trim()
            val raw = body.optString("role").trim()
            if (fingerprint.isEmpty() || raw.isEmpty()) {
                return@withGate badRequest("fingerprint and role required")
            }
            val role = ControllerRole.entries
                .firstOrNull { it.name.equals(raw, ignoreCase = true) }
                ?: return@withGate badRequest("unknown role")

            val actor = caller()
            val actorRole = currentRole()
            val target = runBlocking { ctx.settings.pairedControllers() }
                .firstOrNull { it.fingerprint == fingerprint }
                ?: return@withGate notFound("unknown controller")
            if (actor?.fingerprint == fingerprint) {
                return@withGate forbidden("cannot change your own role")
            }
            if (actorRole == ControllerRole.ADMIN && target.role.atLeast(ControllerRole.ADMIN)) {
                return@withGate forbidden("admins cannot manage admins or the owner")
            }

            if (role == ControllerRole.OWNER) {
                if (actorRole != ControllerRole.OWNER || actor == null) {
                    return@withGate forbidden("only the owner can transfer ownership")
                }
                runBlocking {
                    ctx.settings.setControllerRole(actor.fingerprint, ControllerRole.ADMIN)
                    ctx.settings.setControllerRole(fingerprint, ControllerRole.OWNER)
                }
            } else {
                if (actorRole != ControllerRole.OWNER && target.role == ControllerRole.OWNER) {
                    return@withGate forbidden("only the owner can change the owner's role")
                }
                runBlocking { ctx.settings.setControllerRole(fingerprint, role) }
            }
            ctx.bump(type = "controller", entityId = fingerprint, action = "role", opId = opId)
            okRevision()
        }
    }

    fun remove(body: JSONObject): Response {
        return withGate(body) { opId ->
            val fingerprint = body.optString("fingerprint").trim()
            if (fingerprint.isEmpty()) return@withGate badRequest("fingerprint required")
            val actor = caller()
            val actorRole = currentRole()
            val target = runBlocking { ctx.settings.pairedControllers() }
                .firstOrNull { it.fingerprint == fingerprint }
                ?: return@withGate notFound("unknown controller")
            if (actor?.fingerprint == fingerprint) {
                return@withGate forbidden("cannot remove this device")
            }
            if (actorRole == ControllerRole.ADMIN && target.role.atLeast(ControllerRole.ADMIN)) {
                return@withGate forbidden("admins cannot remove admins or the owner")
            }
            runBlocking { ctx.settings.removePairedController(fingerprint) }
            ctx.bump(
                type = "controller", entityId = fingerprint, action = "remove", opId = opId,
            )
            okRevision()
        }
    }
}
