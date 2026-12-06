package com.monthbird.app.hub.lan

import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.pairing.ControllerRole
import dcc.v0.HubApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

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

    fun list(): LanResponse {
        val controllers = runBlocking { ctx.store.pairedControllers() }
        val profiles = runBlocking {
            ctx.store.ensureMemberProfilesMigrated()
            ctx.store.memberProfiles()
        }.associateBy { it.fingerprint }
        val list = HubApi.ControllerListResponse.newBuilder().setOk(true)
        controllers.forEach { c ->
            list.addControllers(
                WireMap.member(profiles[c.fingerprint] ?: WireMap.fallbackProfile(c), c.role)
            )
        }
        return respond(list.build())
    }

    fun updateProfile(request: HubApi.ProfileWrite): LanResponse {
        val actor = caller() ?: return forbidden("pair a controller first")
        return withGate(request.context) { opId ->
            val current = runBlocking { ctx.store.memberProfile(actor.fingerprint) }
                ?: MemberProfile(
                    fingerprint = actor.fingerprint,
                    displayName = actor.controllerName.ifBlank { "Member" },
                )
            val name = if (request.hasDisplayName()) {
                request.displayName.trim().take(MemberProfile.MAX_NAME)
                    .ifEmpty { current.displayName }
            } else current.displayName
            val avatar = if (request.hasAvatar()) {
                request.avatar.trim().take(MemberProfile.MAX_AVATAR)
            } else current.avatar
            val familyRole = if (request.hasFamilyRole()) {
                request.familyRole.trim().take(MemberProfile.MAX_ROLE)
            } else current.familyRole
            val color = if (request.hasColorIndex()) {
                val raw = request.colorIndex
                if (raw !in 0 until MemberProfile.COLOR_COUNT) {
                    return@withGate badRequest(
                        "color_index must be 0..${MemberProfile.COLOR_COUNT - 1}"
                    )
                }
                raw
            } else current.colorIndex

            if (color != current.colorIndex) {
                val others = runBlocking { ctx.store.memberProfiles() }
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
                ctx.store.upsertMemberProfile(profile)
                if (color != current.colorIndex) recolorSubscriptions(actor.fingerprint, color)
            }
            ctx.bump(type = "profile", entityId = actor.fingerprint, opId = opId)
            respond(
                HubApi.ProfileResponse.newBuilder()
                    .setOk(true)
                    .setProfile(WireMap.member(profile, currentRole()))
                    .build(),
            )
        }
    }

    /** A member owns one colour; their subscriptions follow them when it changes. */
    private suspend fun recolorSubscriptions(fingerprint: String, colorIndex: Int) {
        val subs = ctx.store.subscriptionsFlow.first()
        if (subs.none { it.ownerFingerprint == fingerprint }) return
        ctx.store.setSubscriptions(
            subs.map {
                if (it.ownerFingerprint == fingerprint) it.copy(colorIndex = colorIndex) else it
            }
        )
    }

    fun renameDevice(request: HubApi.DeviceRenameRequest): LanResponse {
        val name = request.name.trim().take(32)
        if (name.isEmpty()) return badRequest("name required")
        return withGate(request.context) { opId ->
            runBlocking { ctx.store.setDeviceName(name) }
            ctx.bump(type = "device", entityId = "name", opId = opId)
            respond(
                HubApi.DeviceNameResponse.newBuilder()
                    .setOk(true)
                    .setDeviceName(name)
                    .build(),
            )
        }
    }

    fun setRole(request: HubApi.RoleWrite): LanResponse {
        return withGate(request.context) { opId ->
            val fingerprint = request.fingerprint.trim()
            if (fingerprint.isEmpty()) {
                return@withGate badRequest("fingerprint and role required")
            }
            if (request.role == HubApi.ControllerRole.CONTROLLER_ROLE_UNSPECIFIED) {
                return@withGate badRequest("fingerprint and role required")
            }
            val role = WireMap.roleOf(request.role)

            val actor = caller()
            val actorRole = currentRole()
            val target = runBlocking { ctx.store.pairedControllers() }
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
                    ctx.store.setControllerRole(actor.fingerprint, ControllerRole.ADMIN)
                    ctx.store.setControllerRole(fingerprint, ControllerRole.OWNER)
                }
            } else {
                if (actorRole != ControllerRole.OWNER && target.role == ControllerRole.OWNER) {
                    return@withGate forbidden("only the owner can change the owner's role")
                }
                runBlocking { ctx.store.setControllerRole(fingerprint, role) }
            }
            ctx.bump(type = "controller", entityId = fingerprint, action = "role", opId = opId)
            ack()
        }
    }

    fun remove(request: HubApi.ControllerRemoveRequest): LanResponse {
        return withGate(request.context) { opId ->
            val fingerprint = request.fingerprint.trim()
            if (fingerprint.isEmpty()) return@withGate badRequest("fingerprint required")
            val actor = caller()
            val actorRole = currentRole()
            val target = runBlocking { ctx.store.pairedControllers() }
                .firstOrNull { it.fingerprint == fingerprint }
                ?: return@withGate notFound("unknown controller")
            // SERVICE_MODEL 4.2: leaving is your own act. A device removing
            // itself needs no admin — that is the 退出 the old code refused,
            // trapping a decommissioned panel in a household it no longer
            // belongs to. Removing someone else is admin, and even an admin
            // cannot remove an admin or the owner.
            val selfLeave = actor?.fingerprint == fingerprint
            if (!selfLeave) {
                if (!actorRole.atLeast(ControllerRole.ADMIN)) {
                    return@withGate forbidden("requires admin role")
                }
                if (actorRole == ControllerRole.ADMIN &&
                    target.role.atLeast(ControllerRole.ADMIN)
                ) {
                    return@withGate forbidden("admins cannot remove admins or the owner")
                }
            }
            runBlocking { ctx.store.removePairedController(fingerprint) }
            ctx.bump(
                type = "controller", entityId = fingerprint, action = "remove", opId = opId,
            )
            ack()
        }
    }
}
