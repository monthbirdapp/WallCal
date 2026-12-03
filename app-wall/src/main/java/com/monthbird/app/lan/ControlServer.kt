package com.monthbird.app.lan

import com.monthbird.app.hub.model.LocalEvents

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import com.monthbird.app.PerfTrace
import com.monthbird.app.hub.model.CalendarAccess
import com.monthbird.app.hub.model.CalendarGrant
import com.monthbird.app.hub.model.CalendarKind
import com.monthbird.app.hub.model.CalendarNode
import com.monthbird.app.hub.model.CalendarState
import com.monthbird.app.hub.model.FeedSubscription
import com.monthbird.app.data.IcsRepository
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.data.RevisionJournal
import com.monthbird.app.data.SettingsStore
import com.monthbird.app.hub.model.effectiveCalendarAccess
import com.monthbird.app.hub.model.isOnWall
import com.monthbird.app.hub.model.isVisibleTo
import com.monthbird.app.data.ViewMode
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.ics.OccurrenceExpander
import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.pairing.PairedController
import com.monthbird.app.pairing.Pairing
import com.monthbird.app.pairing.PairingPayload
import com.monthbird.app.pairing.PairingRequest
import com.monthbird.app.pairing.ReplayGuard
import com.monthbird.app.pairing.RequestAuth
import com.monthbird.app.pairing.SealedEnvelope
import com.monthbird.app.pairing.SignedRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Base64

/**
 * LAN control surface (device shadow): the phone control app drives this API.
 * Message shapes mirror the device-calendar-core shadow contract — `desired`
 * is what the controller wants, `reported` is what the wall unit is.
 * Mutations bump `revision` so controllers can detect stale reads.
 */
class ControlServer(
    private val context: Context,
    private val appScope: CoroutineScope,
    port: Int = DEFAULT_PORT,
) : NanoHTTPD(port) {

    companion object {
        const val DEFAULT_PORT = 8734
        private const val REVISION_KEY = "lan.revision"
        private const val MAX_PHOTO_BYTES = 12L * 1024 * 1024
    }

    private val settings = SettingsStore.get(context)
    private val repo = IcsRepository.get(context)
    private val journal = RevisionJournal.get(context)

    private val bootTime: Long = System.currentTimeMillis()

    /**
     * NanoHTTPD hands handlers a live stream, but signatures cover the exact
     * body bytes, so the body is read once here and handed to the router.
     * [RequestContext] carries what the response signer needs.
     */
    private val requestBody = ThreadLocal<ByteArray?>()
    private val requestContext = ThreadLocal<RequestContext?>()
    private val responseBody = ThreadLocal<String?>()
    private val replayGuard = ReplayGuard()

    private data class RequestContext(
        val fingerprint: String,
        val controllerName: String,
        val role: ControllerRole,
        val nonce: String,
        /** Caller asked for (or sent) a sealed body. */
        val sealed: Boolean = false,
        val method: String = "",
        val path: String = "",
        val publicIdentity: com.monthbird.app.crypto.PublicIdentity? = null,
    )

    /** No paired controller means open bootstrap mode: treat the caller as owner. */
    private fun currentRole(): ControllerRole = requestContext.get()?.role ?: ControllerRole.OWNER

    /**
     * Calendar ids this caller may read. Bootstrap calls (no paired controller,
     * e.g. first-run local UI traffic) see the whole wall; a paired phone only
     * sees its own and explicitly shared calendars, so `/status` and
     * `/events` never leak another member's private calendar.
     */
    private fun readableCalendarIds(
        actor: RequestContext?,
        nodes: List<CalendarNode>,
    ): Set<String> {
        val live = nodes.filterNot { it.deleted }
        if (actor == null) return live.map { it.id }.toSet()
        return live.filter { it.isVisibleTo(actor.fingerprint, nodes) }
            .map { it.id }.toSet()
    }

    /** Feed URLs are bearer secrets: only the calendar's owner or admin sees them. */
    private fun canSeeFeedUrl(
        node: CalendarNode,
        actorFp: String?,
        access: CalendarAccess?,
    ): Boolean = access != null &&
        (node.ownerFp == actorFp || access.atLeast(CalendarAccess.ADMIN))

    @Throws(IOException::class)
    fun startServing() {
        start(SOCKET_READ_TIMEOUT, false)
    }

    override fun serve(session: IHTTPSession): Response {
        requestBody.remove()
        requestContext.remove()
        responseBody.remove()
        return try {
            val rawBody = if (session.method == Method.POST) readRequestBytes(session) else ByteArray(0)
            requestBody.set(rawBody)
            val path = session.uri.trimEnd('/')
            val sealedRequest = rawBody.isNotEmpty() &&
                SealedEnvelope.isEnvelope(String(rawBody, Charsets.UTF_8))
            if (sealedRequest) {
                val fingerprint = session.headers["x-mb-fp"]
                if (fingerprint.isNullOrBlank()) return unauthorized("pairing required")
                val cipher = SealedEnvelope.ciphertext(String(rawBody, Charsets.UTF_8))
                    ?: return badRequest("malformed sealed body")
                val plain = runBlocking { settings.identity() }.open(
                    cipher,
                    SealedEnvelope.requestContext(session.method.name, path, fingerprint),
                ) ?: return badRequest("cannot unseal request")
                requestBody.set(plain)
            }
            val wantsSealed = sealedRequest ||
                session.headers[SealedEnvelope.HEADER] == "1"
            // Signatures cover the bytes on the wire; handlers see plaintext.
            val response = checkAuth(session, path, rawBody, wantsSealed) ?: route(session)
            signResponse(response)
            response
        } catch (e: Exception) {
            val response = json(
                Response.Status.INTERNAL_ERROR,
                JSONObject().put("error", e.message ?: "internal error"),
            )
            signResponse(response)
            response
        } finally {
            requestBody.remove()
            requestContext.remove()
            responseBody.remove()
        }
    }

    private fun route(session: IHTTPSession): Response {
        val path = session.uri.trimEnd('/')
        return when {
            session.method == Method.POST && path == "/pair" -> pair(readBody())
            session.method == Method.GET && path == "/status" -> status()
            session.method == Method.GET && path == "/sync" -> sync(session)
            session.method == Method.GET && path == "/live" -> live(session)
            session.method == Method.GET && path == "/occurrences" -> occurrences(session)
            session.method == Method.GET && path == "/controllers" -> listControllers()
            session.method == Method.POST && path == "/controllers/role" ->
                denied(ControllerRole.ADMIN) ?: setControllerRole(readBody())
            session.method == Method.POST && path == "/controllers/remove" ->
                denied(ControllerRole.ADMIN) ?: removeController(readBody())
            session.method == Method.POST && path == "/profile" -> updateProfile(readBody())
            session.method == Method.POST && path == "/device/name" ->
                denied(ControllerRole.ADMIN) ?: renameDevice(readBody())
            session.method == Method.GET && path == "/calendars" -> listCalendars()
            session.method == Method.POST && path == "/calendars/bind" ->
                bindCalendar(readBody())
            session.method == Method.POST && path == "/calendars/unbind" ->
                unbindCalendar(readBody())
            session.method == Method.POST && path == "/calendars/share" ->
                shareCalendar(readBody())
            session.method == Method.POST && path == "/calendars/revoke" ->
                revokeCalendar(readBody())
            session.method == Method.POST && path == "/calendars/visibility" ->
                setCalendarVisibility(readBody())
            session.method == Method.POST && path == "/settings" ->
                denied(ControllerRole.ADMIN) ?: applySettings(readBody())
            session.method == Method.POST && path == "/feeds" ->
                denied(ControllerRole.ADMIN) ?: applyFeeds(readBody())
            session.method == Method.GET && path == "/events" -> eventsList()
            session.method == Method.POST && path == "/events" ->
                denied(ControllerRole.EDITOR) ?: applyEvents(readBody())
            session.method == Method.POST && path == "/photo" ->
                denied(ControllerRole.ADMIN) ?: uploadPhoto()
            session.method == Method.POST && path == "/message" ->
                denied(ControllerRole.EDITOR) ?: postMessage(readBody())
            session.method == Method.POST && path == "/refresh" ->
                denied(ControllerRole.ADMIN) ?: triggerRefresh()
            else -> json(Response.Status.NOT_FOUND, JSONObject().put("error", "unknown route"))
        }
    }

    /** Null when the caller may continue; a signed 403 otherwise. */
    private fun denied(min: ControllerRole): Response? =
        if (currentRole().atLeast(min)) null
        else forbidden("requires ${min.name.lowercase()} role")

    /**
     * Bootstrap rule: while no controller is paired the wall stays open, so
     * existing installs keep working. Once one phone is paired every non-pair
     * route requires a valid signature from a known controller.
     */
    private fun checkAuth(
        session: IHTTPSession,
        path: String,
        body: ByteArray,
        wantsSealed: Boolean,
    ): Response? {
        if (path.startsWith("/pair")) return null
        val paired = runBlocking { settings.pairedControllers() }
        if (paired.isEmpty()) return null

        val fingerprint = session.headers["x-mb-fp"] ?: return unauthorized("pairing required")
        val timestamp = session.headers["x-mb-ts"]?.toLongOrNull() ?: return unauthorized("missing timestamp")
        val nonce = session.headers["x-mb-nonce"] ?: return unauthorized("missing nonce")
        val signature = session.headers["x-mb-sig"] ?: return unauthorized("missing signature")
        val controller = paired.firstOrNull { it.fingerprint == fingerprint }
            ?: return unauthorized("unknown controller")

        val signed = SignedRequest(fingerprint, timestamp, nonce, signature)
        if (!RequestAuth.verify(controller.publicIdentity(), session.method.name, path, body, signed)) {
            return unauthorized("bad signature")
        }
        val now = System.currentTimeMillis() / 1000
        if (!replayGuard.accept(fingerprint, nonce, now)) return unauthorized("replayed request")
        requestContext.set(
            RequestContext(
                fingerprint = controller.fingerprint,
                controllerName = controller.name,
                role = controller.role,
                nonce = nonce,
                sealed = wantsSealed,
                method = session.method.name,
                path = path,
                publicIdentity = controller.publicIdentity(),
            )
        )
        return null
    }

    /** Signs `ts + nonce + sha256(body)` so the phone can verify the wall. */
    private fun signResponse(response: Response) {
        val ctx = requestContext.get() ?: return
        val body = responseBody.get() ?: return
        addResponseSignature(response, body, ctx.nonce)
    }

    private fun addResponseSignature(response: Response, body: String, nonce: String) {
        val timestamp = System.currentTimeMillis() / 1000
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(body.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val payload = "$timestamp\n$nonce\n$digest".toByteArray(Charsets.UTF_8)
        val signature = runCatching {
            Base64.getUrlEncoder().withoutPadding()
                .encodeToString(runBlocking { settings.identity() }.sign(payload))
        }.getOrNull() ?: return
        response.addHeader("X-MB-WALL-TS", timestamp.toString())
        response.addHeader("X-MB-WALL-SIG", signature)
    }

    private fun pair(body: JSONObject): Response {
        val unitId = body.optString("unit_id").trim()
        val signKey = body.optString("sign_key")
        val sealKey = body.optString("seal_key")
        val proof = body.optString("proof")
        val timestamp = body.optLong("timestamp", 0L)
        if (unitId.isEmpty() || signKey.isEmpty() || sealKey.isEmpty() || proof.isEmpty() || timestamp <= 0) {
            return badRequest("incomplete pairing request")
        }

        val wallIdentity = runBlocking { settings.identity() }
        val storedUnit = runBlocking { settings.unitId() }
        if (unitId != storedUnit) return unauthorized("unknown unit")
        val secret = runBlocking { settings.pairingSecret() }
        val wall = wallIdentity.publicIdentity()
        val payload = PairingPayload(storedUnit, "", DEFAULT_PORT, wall.signKey, wall.sealKey, secret)
        val request = PairingRequest(
            unitId = unitId,
            name = body.optString("name", "Phone"),
            phoneSignKey = signKey,
            phoneSealKey = sealKey,
            timestamp = timestamp,
            proof = proof,
        )
        val existing = runBlocking { settings.pairedControllers() }
        // First phone owns the wall. Re-pairing the same phone keeps its role.
        val phoneFp = request.phoneIdentity().fingerprint()
        val role = existing.firstOrNull { it.fingerprint == phoneFp }?.role
            ?: if (existing.isEmpty()) ControllerRole.OWNER else ControllerRole.EDITOR
        val controller = Pairing.verify(payload, wallIdentity, request, role = role)
            ?: return unauthorized("pairing proof rejected")

        runBlocking {
            settings.addPairedController(controller)
            val profiles = settings.memberProfiles()
            if (profiles.none { it.fingerprint == controller.fingerprint }) {
                settings.upsertMemberProfile(
                    MemberProfile(
                        fingerprint = controller.fingerprint,
                        displayName = controller.name.ifBlank { "Member" },
                        colorIndex = MemberProfile.nextColor(profiles),
                        updatedAt = controller.pairedAt,
                    )
                )
            }
            // A code is single-use; the wall UI renders a fresh QR next time.
            settings.rotatePairingSecret()
        }
        bumpRevision()
        return json(
            Response.Status.OK,
            JSONObject()
                .put("ok", true)
                .put("unit_id", storedUnit)
                .put("wall_fp", wall.fingerprint())
                .put("role", controller.role.name.lowercase()),
        )
    }

    /** Member list: visible to every paired controller, profiles included. */
    private fun listControllers(): Response {
        val controllers = runBlocking { settings.pairedControllers() }
        val profiles = runBlocking {
            settings.ensureMemberProfilesMigrated()
            settings.memberProfiles()
        }.associateBy { it.fingerprint }
        val arr = JSONArray()
        controllers.forEach { c ->
            val profile = profiles[c.fingerprint] ?: fallbackProfile(c)
            arr.put(memberJson(profile, c.role))
        }
        return json(
            Response.Status.OK,
            JSONObject().put("ok", true).put("controllers", arr),
        )
    }

    private fun memberJson(profile: MemberProfile, role: ControllerRole): JSONObject =
        JSONObject()
            .put("fingerprint", profile.fingerprint)
            .put("display_name", profile.displayName)
            .put("avatar", profile.avatar)
            .put("family_role", profile.familyRole)
            .put("color_index", profile.colorIndex)
            .put("role", role.name.lowercase())

    private fun fallbackProfile(c: PairedController): MemberProfile = MemberProfile(
        fingerprint = c.fingerprint,
        displayName = c.name.ifBlank { "Member" },
        colorIndex = c.fingerprint.hashCode().mod(MemberProfile.COLOR_COUNT),
        updatedAt = c.pairedAt,
    )

    /**
     * A controller edits its own appearance on this wall: display name, avatar,
     * family role and colour. Roles are changed through /controllers/role.
     */
    private fun updateProfile(body: JSONObject): Response {
        val actor = requestContext.get() ?: return forbidden("pair a controller first")
        val gateResult = when (val g = gate(body)) {
            is OpGate.Duplicate -> return okRevision()
            is OpGate.Conflict -> return conflict("revision mismatch", g.revision)
            is OpGate.Proceed -> g
        }
        val current = runBlocking { settings.memberProfile(actor.fingerprint) } ?: MemberProfile(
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
                return badRequest("color_index must be 0..${MemberProfile.COLOR_COUNT - 1}")
            }
            raw
        } else current.colorIndex

        if (color != current.colorIndex) {
            val others = runBlocking { settings.memberProfiles() }
            if (MemberProfile.isColorTaken(others, color, actor.fingerprint)) {
                return badRequest("color_index already used by another member")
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
            settings.upsertMemberProfile(profile)
            if (color != current.colorIndex) recolorSubscriptions(actor.fingerprint, color)
        }
        bumpRevision(type = "profile", entityId = actor.fingerprint, opId = gateResult.opId)
        return json(Response.Status.OK, JSONObject().put("ok", true).put("profile", profile.toJson()))
    }

    private suspend fun recolorSubscriptions(fingerprint: String, colorIndex: Int) {
        val subs = settings.subscriptionsFlow.first()
        if (subs.none { it.ownerFingerprint == fingerprint }) return
        settings.setSubscriptions(
            subs.map {
                if (it.ownerFingerprint == fingerprint) it.copy(colorIndex = colorIndex) else it
            }
        )
    }

    private fun renameDevice(body: JSONObject): Response {
        val name = body.optString("name").trim().take(32)
        if (name.isEmpty()) return badRequest("name required")
        val gateResult = when (val g = gate(body)) {
            is OpGate.Duplicate -> return okRevision()
            is OpGate.Conflict -> return conflict("revision mismatch", g.revision)
            is OpGate.Proceed -> g
        }
        runBlocking { settings.setDeviceName(name) }
        bumpRevision(type = "device", entityId = "name", opId = gateResult.opId)
        return json(Response.Status.OK, JSONObject().put("ok", true).put("device_name", name))
    }

    // ------------------------------------------------------- calendar tree

    private fun calendarJson(
        node: CalendarNode,
        access: CalendarAccess,
        nodes: List<CalendarNode>,
        showUrl: Boolean,
    ): JSONObject =
        JSONObject()
            .put("id", node.id)
            .put("name", node.name)
            .put("kind", node.kind.name.lowercase())
            .put("state", node.state.name.lowercase())
            .put("parent_id", node.parentId ?: "")
            .put("source_key", node.sourceKey)
            // Feed URLs often carry a private token; only the owner or an
            // admin of this calendar receives it.
            .put("url", if (showUrl) node.url ?: "" else "")
            .put("owner_fp", node.ownerFp ?: "")
            .put("on_wall", node.isOnWall(nodes))
            .put("color_index", node.colorIndex)
            .put("access", access.name.lowercase())
            .put("created_at", node.createdAt)
            .put("updated_at", node.updatedAt)

    /** Only calendars the caller can see are returned, with their access level. */
    private fun listCalendars(): Response {
        val (nodes, grants) = runBlocking {
            settings.ensureCalendarsMigrated()
            settings.calendars() to settings.calendarGrants()
        }
        val actorFp = requestContext.get()?.fingerprint
        val role = currentRole()
        val arr = JSONArray()
        nodes.filterNot { it.deleted }.forEach { node ->
            if (!node.isVisibleTo(actorFp, nodes)) return@forEach
            val access = effectiveCalendarAccess(node, actorFp, role, grants)
                ?: return@forEach
            arr.put(
                calendarJson(
                    node, access, nodes,
                    showUrl = node.ownerFp == actorFp || access.atLeast(CalendarAccess.ADMIN),
                )
            )
        }
        return json(Response.Status.OK, JSONObject().put("ok", true).put("calendars", arr))
    }

    /**
     * Two binding paths only:
     *  - no parent_id: the caller binds a new MAIN calendar they own;
     *  - parent_id: bind a CHILD below a MAIN calendar. A child can never be a
     *    parent. Sources are exclusive per wall until unbound.
     */
    private fun bindCalendar(body: JSONObject): Response {
        val actor = requestContext.get() ?: return forbidden("pair a controller first")
        val gateResult = when (val g = gate(body)) {
            is OpGate.Duplicate -> return okRevision()
            is OpGate.Conflict -> return conflict("revision mismatch", g.revision)
            is OpGate.Proceed -> g
        }
        if (!currentRole().atLeast(ControllerRole.EDITOR)) {
            return forbidden("editor role required to bind a calendar")
        }
        val kind = CalendarKind.parse(body.optString("kind", "ics"))
        val url = body.optString("url").trim().takeIf { it.isNotEmpty() }
        if (kind == CalendarKind.ICS && url == null) return badRequest("url required for an ICS calendar")
        val parentId = body.optString("parent_id").trim().takeIf { it.isNotEmpty() }
        val requestedOwner = body.optString("owner_fp").trim().takeIf { it.isNotEmpty() }
        val owner = if (currentRole().atLeast(ControllerRole.ADMIN)) {
            requestedOwner ?: actor.fingerprint
        } else actor.fingerprint
        if (owner != actor.fingerprint &&
            runBlocking { settings.pairedControllers() }.none { it.fingerprint == owner }
        ) return badRequest("unknown owner")

        val sourceKey = body.optString("source_key").trim().ifEmpty {
            if (kind == CalendarKind.ICS && url != null) FeedSubscription.idFor(url)
            else "cal-" + java.util.UUID.randomUUID().toString().take(12)
        }
        val nodes = runBlocking {
            settings.ensureCalendarsMigrated()
            settings.calendars()
        }
        if (nodes.any { !it.deleted && (it.sourceKey == sourceKey || it.id == sourceKey) }) {
            return conflict("calendar already bound")
        }

        val parent = parentId?.let { id -> nodes.firstOrNull { it.id == id && !it.deleted } }
        if (parentId != null && parent == null) return badRequest("unknown parent calendar")
        if (parent != null && parent.state != CalendarState.MAIN) {
            return badRequest("a child calendar cannot contain other calendars")
        }
        if (parent != null) {
            val grants = runBlocking { settings.calendarGrants() }
            val parentAccess = effectiveCalendarAccess(parent, actor.fingerprint, currentRole(), grants)
            val mayBindOwn = parent.isRoot && actor.fingerprint == owner
            if (!mayBindOwn && (parentAccess == null || !parentAccess.atLeast(CalendarAccess.ADMIN))) {
                return forbidden("admin access to the parent calendar required")
            }
        }

        val name = body.optString("name").trim().take(CalendarNode.MAX_NAME).ifEmpty {
            url?.substringAfterLast('/')?.ifBlank { "Calendar" } ?: "Calendar"
        }
        val ownerColor = runBlocking { settings.memberProfile(owner)?.colorIndex }
            ?: (nodes.size % com.monthbird.app.hub.model.MemberProfile.COLOR_COUNT)
        val now = System.currentTimeMillis() / 1000
        val parentOnWall = parent?.isOnWall(nodes) ?: true
        val node = CalendarNode(
            id = sourceKey,
            name = name,
            kind = kind,
            state = if (parent == null) CalendarState.MAIN else CalendarState.CHILD,
            parentId = parent?.id,
            sourceKey = sourceKey,
            url = url,
            ownerFp = owner,
            // A phone's own calendar starts private; binding it under the
            // family calendar (a CHILD) makes it family-wide, as the spec says:
            // binding is sharing, and the child follows its parent.
            onWall = if (parent == null) {
                body.optBoolean("on_wall", false)
            } else {
                parentOnWall
            },
            colorIndex = ownerColor,
            createdAt = now,
            updatedAt = now,
        )
        runBlocking { settings.upsertCalendar(node) }
        val grantsNow = runBlocking { settings.calendarGrants() }
        val accessNow = effectiveCalendarAccess(
            node, actor.fingerprint, currentRole(), grantsNow
        ) ?: CalendarAccess.OWNER
        bumpRevision(
            type = "calendar", entityId = node.id, action = "bind", opId = gateResult.opId,
        )
        // A newly bound child inherits its parent's visibility, so the set of
        // calendars that may ring on the wall just changed.
        appScope.launch { com.monthbird.app.data.ReminderScheduler.reschedule(context) }
        return json(
            Response.Status.OK,
            JSONObject().put(
                "ok", true,
            ).put(
                "calendar",
                calendarJson(node, accessNow, nodes + node, showUrl = true),
            ),
        )
    }

    private fun unbindCalendar(body: JSONObject): Response {
        val actor = requestContext.get() ?: return forbidden("pair a controller first")
        val gateResult = when (val g = gate(body)) {
            is OpGate.Duplicate -> return okRevision()
            is OpGate.Conflict -> return conflict("revision mismatch", g.revision)
            is OpGate.Proceed -> g
        }
        val id = body.optString("id").trim()
        if (id.isEmpty()) return badRequest("id required")
        val (nodes, grants) = runBlocking {
            settings.ensureCalendarsMigrated()
            settings.calendars() to settings.calendarGrants()
        }
        val node = nodes.firstOrNull { it.id == id && !it.deleted }
            ?: return json(Response.Status.NOT_FOUND, JSONObject().put("error", "unknown calendar"))
        if (node.isRoot) return forbidden("the family calendar cannot be unbound")
        val access = effectiveCalendarAccess(node, actor.fingerprint, currentRole(), grants)
        val ownsIt = node.ownerFp == actor.fingerprint && currentRole().atLeast(ControllerRole.EDITOR)
        if (!ownsIt && (access == null || !access.atLeast(CalendarAccess.ADMIN))) {
            return forbidden("admin access required")
        }
        runBlocking { settings.deleteCalendar(id) }
        bumpRevision(type = "calendar", entityId = id, action = "delete", opId = gateResult.opId)
        // Deleting a calendar removes a whole subtree of feeds; cancel their alarms.
        appScope.launch { com.monthbird.app.data.ReminderScheduler.reschedule(context) }
        return okRevision()
    }

    private fun shareCalendar(body: JSONObject): Response {
        val actor = requestContext.get() ?: return forbidden("pair a controller first")
        val gateResult = when (val g = gate(body)) {
            is OpGate.Duplicate -> return okRevision()
            is OpGate.Conflict -> return conflict("revision mismatch", g.revision)
            is OpGate.Proceed -> g
        }
        val id = body.optString("id").trim()
        val grantee = body.optString("grantee_fp").trim()
        val raw = body.optString("access").trim()
        if (id.isEmpty() || grantee.isEmpty()) return badRequest("id and grantee_fp required")
        val access = CalendarAccess.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
            ?: return badRequest("access must be read or edit")
        if (access.rank > CalendarAccess.EDIT.rank) return badRequest("access must be read or edit")

        val (nodes, grants) = runBlocking {
            settings.ensureCalendarsMigrated()
            settings.calendars() to settings.calendarGrants()
        }
        val node = nodes.firstOrNull { it.id == id && !it.deleted }
            ?: return json(Response.Status.NOT_FOUND, JSONObject().put("error", "unknown calendar"))
        val mine = effectiveCalendarAccess(node, actor.fingerprint, currentRole(), grants)
        if (mine == null || !mine.atLeast(CalendarAccess.ADMIN)) {
            return forbidden("admin access required to share")
        }
        if (grantee == actor.fingerprint) return badRequest("cannot share with yourself")
        if (runBlocking { settings.pairedControllers() }.none { it.fingerprint == grantee }) {
            return badRequest("unknown member")
        }
        runBlocking {
            settings.upsertCalendarGrant(
                CalendarGrant(
                    calendarId = id,
                    granteeFp = grantee,
                    access = access,
                    grantedBy = actor.fingerprint,
                    createdAt = System.currentTimeMillis() / 1000,
                )
            )
        }
        bumpRevision(
            type = "calendar", entityId = id, action = "share", opId = gateResult.opId,
        )
        return okRevision()
    }

    private fun revokeCalendar(body: JSONObject): Response {
        val actor = requestContext.get() ?: return forbidden("pair a controller first")
        val gateResult = when (val g = gate(body)) {
            is OpGate.Duplicate -> return okRevision()
            is OpGate.Conflict -> return conflict("revision mismatch", g.revision)
            is OpGate.Proceed -> g
        }
        val id = body.optString("id").trim()
        val grantee = body.optString("grantee_fp").trim()
        if (id.isEmpty() || grantee.isEmpty()) return badRequest("id and grantee_fp required")
        val (nodes, grants) = runBlocking {
            settings.ensureCalendarsMigrated()
            settings.calendars() to settings.calendarGrants()
        }
        val node = nodes.firstOrNull { it.id == id && !it.deleted }
            ?: return json(Response.Status.NOT_FOUND, JSONObject().put("error", "unknown calendar"))
        val mine = effectiveCalendarAccess(node, actor.fingerprint, currentRole(), grants)
        if (mine == null || !mine.atLeast(CalendarAccess.ADMIN)) {
            return forbidden("admin access required")
        }
        runBlocking { settings.removeCalendarGrant(id, grantee) }
        bumpRevision(
            type = "calendar", entityId = id, action = "revoke", opId = gateResult.opId,
        )
        return okRevision()
    }

    /**
     * Move a calendar between "shown on the wall" (the whole household sees it)
     * and "just me" (only the owner's phones see it). The family root is always
     * shared, and a child follows its parent, so only a MAIN calendar can be
     * toggled.
     */
    private fun setCalendarVisibility(body: JSONObject): Response {
        val actor = requestContext.get() ?: return forbidden("pair a controller first")
        val gateResult = when (val g = gate(body)) {
            is OpGate.Duplicate -> return okRevision()
            is OpGate.Conflict -> return conflict("revision mismatch", g.revision)
            is OpGate.Proceed -> g
        }
        val id = body.optString("id").trim()
        if (id.isEmpty()) return badRequest("id required")
        val onWall = body.optBoolean("on_wall", true)
        val nodes = runBlocking {
            settings.ensureCalendarsMigrated()
            settings.calendars()
        }
        val node = nodes.firstOrNull { it.id == id && !it.deleted }
            ?: return json(Response.Status.NOT_FOUND, JSONObject().put("error", "unknown calendar"))
        if (node.isRoot) return forbidden("the family calendar is always shown on the wall")
        if (node.state != CalendarState.MAIN) {
            return badRequest("child calendars follow their parent")
        }
        val isOwner = node.ownerFp == actor.fingerprint
        // A private calendar belongs to its owner alone; an admin may only
        // change visibility of a calendar that is already shared with the wall.
        val isAdmin = node.onWall && effectiveCalendarAccess(
            node, actor.fingerprint, currentRole(), runBlocking { settings.calendarGrants() },
        )?.atLeast(CalendarAccess.ADMIN) == true
        if (!isOwner && !isAdmin) {
            return forbidden("only the calendar owner can change visibility")
        }
        runBlocking {
            settings.upsertCalendar(
                node.copy(onWall = onWall, updatedAt = System.currentTimeMillis() / 1000)
            )
        }
        bumpRevision(
            type = "calendar", entityId = id, action = "visibility", opId = gateResult.opId,
        )
        // Hiding a calendar must also cancel its pending alarms, otherwise the
        // next reminder would still ring and show a private title on the wall.
        appScope.launch { com.monthbird.app.data.ReminderScheduler.reschedule(context) }
        val updated = nodes.map { if (it.id == id) it.copy(onWall = onWall) else it }
        val access = effectiveCalendarAccess(
            updated.first { it.id == id }, actor.fingerprint, currentRole(),
            runBlocking { settings.calendarGrants() },
        ) ?: CalendarAccess.OWNER
        return json(
            Response.Status.OK,
            JSONObject().put("ok", true)
                .put("revision", currentRevision())
                .put(
                    "calendar",
                    calendarJson(
                        updated.first { it.id == id }, access, updated, showUrl = true,
                    ),
                ),
        )
    }

    /**
     * Role rules: OWNER may change anyone; ADMIN may only manage VIEWER/EDITOR.
     * Promoting someone else to OWNER transfers ownership and demotes the
     * current owner to ADMIN. Nobody can change their own role.
     */
    private fun setControllerRole(body: JSONObject): Response {
        val gateResult = when (val g = gate(body)) {
            is OpGate.Duplicate -> return okRevision()
            is OpGate.Conflict -> return conflict("revision mismatch", g.revision)
            is OpGate.Proceed -> g
        }
        val fingerprint = body.optString("fingerprint").trim()
        val raw = body.optString("role").trim()
        if (fingerprint.isEmpty() || raw.isEmpty()) return badRequest("fingerprint and role required")
        val role = ControllerRole.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
            ?: return badRequest("unknown role")

        val actor = requestContext.get()
        val actorRole = currentRole()
        val controllers = runBlocking { settings.pairedControllers() }
        val target = controllers.firstOrNull { it.fingerprint == fingerprint }
            ?: return json(Response.Status.NOT_FOUND, JSONObject().put("error", "unknown controller"))
        if (actor?.fingerprint == fingerprint) return forbidden("cannot change your own role")
        if (actorRole == ControllerRole.ADMIN && target.role.atLeast(ControllerRole.ADMIN)) {
            return forbidden("admins cannot manage admins or the owner")
        }

        if (role == ControllerRole.OWNER) {
            if (actorRole != ControllerRole.OWNER || actor == null) {
                return forbidden("only the owner can transfer ownership")
            }
            runBlocking {
                settings.setControllerRole(actor.fingerprint, ControllerRole.ADMIN)
                settings.setControllerRole(fingerprint, ControllerRole.OWNER)
            }
        } else {
            if (actorRole != ControllerRole.OWNER &&
                target.role == ControllerRole.OWNER
            ) return forbidden("only the owner can change the owner's role")
            runBlocking { settings.setControllerRole(fingerprint, role) }
        }
        bumpRevision(
            type = "controller", entityId = fingerprint, action = "role", opId = gateResult.opId,
        )
        return okRevision()
    }

    private fun removeController(body: JSONObject): Response {
        val gateResult = when (val g = gate(body)) {
            is OpGate.Duplicate -> return okRevision()
            is OpGate.Conflict -> return conflict("revision mismatch", g.revision)
            is OpGate.Proceed -> g
        }
        val fingerprint = body.optString("fingerprint").trim()
        if (fingerprint.isEmpty()) return badRequest("fingerprint required")
        val actor = requestContext.get()
        val actorRole = currentRole()
        val target = runBlocking { settings.pairedControllers() }
            .firstOrNull { it.fingerprint == fingerprint }
            ?: return json(Response.Status.NOT_FOUND, JSONObject().put("error", "unknown controller"))
        if (actor?.fingerprint == fingerprint) return forbidden("cannot remove this device")
        if (actorRole == ControllerRole.ADMIN && target.role.atLeast(ControllerRole.ADMIN)) {
            return forbidden("admins cannot remove admins or the owner")
        }
        runBlocking { settings.removePairedController(fingerprint) }
        bumpRevision(
            type = "controller", entityId = fingerprint, action = "remove", opId = gateResult.opId,
        )
        return okRevision()
    }

    /** Delta since a revision; ids + actions only, entity data comes from /status. */
    private fun sync(session: IHTTPSession): Response {
        val since = session.parameters["since"]?.firstOrNull()?.toLongOrNull() ?: 0L
        val result = journal.since(since)
        val changes = JSONArray().apply { result.changes.forEach { put(it.toJson()) } }
        return json(
            Response.Status.OK,
            JSONObject()
                .put("ok", true)
                .put("revision", result.revision)
                .put("snapshot_required", result.snapshotRequired)
                .put("changes", changes),
        )
    }

    /**
     * Long-poll: hold the request open until the revision moves past `since`
     * or `wait` seconds elapse. The controller then refreshes its snapshot.
     */
    private fun live(session: IHTTPSession): Response {
        val since = session.parameters["since"]?.firstOrNull()?.toLongOrNull() ?: 0L
        val waitSeconds = (session.parameters["wait"]?.firstOrNull()?.toLongOrNull() ?: 20L)
            .coerceIn(1L, 25L)
        val changedRev = journal.waitUntil(since, waitSeconds * 1000)
        return json(
            Response.Status.OK,
            JSONObject()
                .put("ok", true)
                .put("revision", changedRev ?: currentRevision())
                .put("changed", changedRev != null),
        )
    }

    private fun status(): Response {
        val (feeds, keepScreenOn, lastSync, brightness, viewMode, skin, reminders) = runBlocking {
            runCatching {
                SuspendedState(
                    repo.feedsFlow.first(),
                    settings.keepScreenOnFlow.first(),
                    settings.lastSyncFlow.first(),
                    settings.brightnessFlow.first(),
                    settings.viewModeFlow.first(),
                    settings.skinFlow.first(),
                    settings.remindersFlow.first(),
                )
            }.getOrDefault(SuspendedState())
        }
        val display = runBlocking {
            runCatching {
                DisplaySettingsState(
                    fontScale = settings.fontScaleFlow.first(),
                    uiScale = settings.uiScaleFlow.first(),
                    language = settings.languageFlow.first(),
                    timezone = settings.timezoneFlow.first(),
                    clock24 = settings.clock24Flow.first(),
                    weekStart = settings.weekStartFlow.first(),
                    tempUnit = settings.tempUnitFlow.first(),
                )
            }.getOrDefault(DisplaySettingsState())
        }
        val subscriptions = runBlocking {
            settings.ensureCalendarsMigrated()
            settings.subscriptionsFlow.first()
        }
        val calendarNodes = runBlocking { settings.calendars() }
        val calendarGrants = runBlocking { settings.calendarGrants() }
        val actor = requestContext.get()
        val role = currentRole()
        val accessById = calendarNodes.filterNot { it.deleted }
            .filter { it.isVisibleTo(actor?.fingerprint, calendarNodes) }
            .associateWith { effectiveCalendarAccess(it, actor?.fingerprint, role, calendarGrants) }
            .filterValues { it != null }
        val readableIds = accessById.keys.map { it.id }.toSet()
        val readableUrls = accessById.keys.mapNotNull { it.url }.toSet()
        val manageableUrls = accessById
            .filterKeys { node -> canSeeFeedUrl(node, actor?.fingerprint, accessById[node]) }
            .keys.mapNotNull { it.url }.toSet()
        val calendarArr = JSONArray().apply {
            accessById.forEach { (node, access) ->
                put(
                    calendarJson(
                        node, access!!, calendarNodes,
                        showUrl = canSeeFeedUrl(node, actor?.fingerprint, access),
                    )
                )
            }
        }
        val controllers = runBlocking { settings.pairedControllers() }
        val profiles = runBlocking {
            settings.ensureMemberProfilesMigrated()
            settings.memberProfiles()
        }.associateBy { it.fingerprint }
        val members = JSONArray().apply {
            controllers.forEach { c ->
                put(memberJson(profiles[c.fingerprint] ?: fallbackProfile(c), c.role))
            }
        }
        val me = requestContext.get()?.let { actor ->
            controllers.firstOrNull { it.fingerprint == actor.fingerprint }?.let { c ->
                memberJson(profiles[c.fingerprint] ?: fallbackProfile(c), c.role)
            }
        }
        val subscriptionArray = JSONArray().apply {
            subscriptions.forEach { sub ->
                if (sub.id !in readableIds && sub.url !in readableUrls) return@forEach
                val owner = sub.ownerFingerprint?.let { profiles[it] }
                val node = calendarNodes.firstOrNull { it.id == sub.id && !it.deleted }
                val access = node?.let {
                    effectiveCalendarAccess(it, actor?.fingerprint, role, calendarGrants)
                }
                val showUrl = node != null && canSeeFeedUrl(node, actor?.fingerprint, access)
                put(
                    JSONObject()
                        .put("id", sub.id)
                        .put("url", if (showUrl) sub.url else "")
                        .put("name", sub.name)
                        .put("owner_fp", sub.ownerFingerprint ?: "")
                        .put("owner_name", owner?.displayName ?: "")
                        .put("color_index", sub.colorIndex)
                )
            }
        }
        val body = JSONObject()
            .put("protocol_version", 1)
            // Bodies are sealed when the caller sends X-MB-SEALED.
            .put("sealed", true)
            .put("unit_id", runBlocking { settings.unitId() })
            .put("revision", currentRevision())
            .put("role", currentRole().name.lowercase())
            .put("device_name", runBlocking { settings.deviceName() }.ifBlank { android.os.Build.MODEL })
            .put("members", members)
            .put("me", me ?: JSONObject.NULL)
            .put("subscriptions", subscriptionArray)
            .put("calendars", calendarArr)
            .put("reported", JSONObject()
                .put("keep_screen_on", keepScreenOn)
                .put("brightness", brightness)
                .put("view_mode", viewMode.name.lowercase())
                .put("skin", skin)
                .put("reminders_enabled", reminders)
                .put("screensaver", runBlocking { settings.screensaverFlow.first() })
                .put("screensaver_interval_s", runBlocking { settings.ssIntervalFlow.first() })
                .put("screensaver_idle_min", runBlocking { settings.ssIdleMinFlow.first() })
                .put("screensaver_mode", runBlocking { settings.ssModeFlow.first() })
                .put("screensaver_photos", photoCount())
                .put("display", JSONObject()
                    .put("font_scale", display.fontScale)
                    .put("ui_scale", display.uiScale)
                    // Native logical panel size: lets the controller build the
                    // same ratio-locked resolution list the wall offers.
                    .put("panel_w", context.resources.configuration.screenWidthDp)
                    .put("panel_h", context.resources.configuration.screenHeightDp)
                    .put("language", display.language)
                    .put("timezone", display.timezone)
                    .put("clock_24", display.clock24)
                    .put("week_start", display.weekStart)
                    .put("temp_unit", display.tempUnit)
                    // "" = derive from the panel's hardware tier.
                    .put("motion", runBlocking { settings.motionModeFlow.first() }))
                .put("feeds", JSONArray(feeds.filter { it in manageableUrls }))
                .put(
                    "local_events",
                    eventsArray(
                        settings.localEventsSnapshot()
                            .filter { it.calendarId in readableIds }
                    ),
                )
                .put("last_sync", lastSync)
                .put("uptime_ms", System.currentTimeMillis() - bootTime))
        return json(Response.Status.OK, body)
    }

    private data class SuspendedState(
        val feeds: List<String> = emptyList(),
        val keepScreenOn: Boolean = true,
        val lastSync: Long = 0L,
        val brightness: Int = SettingsStore.DEFAULT_BRIGHTNESS,
        val viewMode: ViewMode = ViewMode.MONTH,
        val skin: String = "classic",
        val reminders: Boolean = true,
    )

    private data class DisplaySettingsState(
        val fontScale: String = "1.0",
        val uiScale: String = "1.0",
        val language: String = "",
        val timezone: String = "",
        val clock24: Boolean = true,
        val weekStart: String = "",
        val tempUnit: String = "C",
    )

    private fun applySettings(body: JSONObject): Response {
        val desired = body.optJSONObject("desired") ?: return badRequest("missing desired")
        val gateResult = when (val g = gate(body)) {
            is OpGate.Duplicate -> return okRevision()
            is OpGate.Conflict -> return conflict("revision mismatch", g.revision)
            is OpGate.Proceed -> g
        }
        if (desired.has("keep_screen_on")) {
            val value = desired.getBoolean("keep_screen_on")
            runBlocking { settings.setKeepScreenOn(value) }
        }
        if (desired.has("brightness")) {
            val value = desired.optInt("brightness", -1)
            if (value !in 1..100) return badRequest("brightness must be 1..100")
            runBlocking { settings.setBrightness(value) }
        }
        if (desired.has("view_mode")) {
            val mode = ViewMode.from(desired.optString("view_mode"))
            runBlocking { settings.setViewMode(mode) }
        }
        if (desired.has("skin")) {
            val raw = desired.optString("skin", "classic").uppercase()
            val skin = com.monthbird.app.ui.theme.Skin.entries
                .firstOrNull { it.name == raw } ?: return badRequest("unknown skin")
            runBlocking { settings.setSkin(skin.name.lowercase()) }
        }
        if (desired.has("reminders_enabled")) {
            val value = desired.getBoolean("reminders_enabled")
            runBlocking { settings.setReminders(value) }
            appScope.launch { com.monthbird.app.data.ReminderScheduler.reschedule(context) }
        }
        if (desired.has("screensaver")) {
            runBlocking { settings.setScreensaver(desired.getBoolean("screensaver")) }
        }
        if (desired.has("screensaver_interval_s")) {
            val secs = desired.optInt("screensaver_interval_s", -1)
            if (secs !in 15..3600) return badRequest("screensaver_interval_s must be 15..3600")
            runBlocking { settings.setSsInterval(secs) }
        }
        if (desired.has("screensaver_idle_min")) {
            val mins = desired.optInt("screensaver_idle_min", -1)
            if (mins !in 1..60) return badRequest("screensaver_idle_min must be 1..60")
            runBlocking { settings.setSsIdleMin(mins) }
        }
        if (desired.has("screensaver_mode")) {
            val mode = desired.optString("screensaver_mode")
            if (mode !in setOf("sequence", "shuffle")) {
                return badRequest("screensaver_mode must be \"sequence\" or \"shuffle\"")
            }
            runBlocking { settings.setSsMode(mode) }
        }
        desired.optJSONObject("display")?.let { d -> applyDisplaySettings(d)?.let { return it } }
        bumpRevision(type = "settings", action = "update", opId = gateResult.opId)
        return okRevision()
    }

    /**
     * Display/localization settings (same shape as /status reported.display).
     * Returns a non-null error response when a value is invalid.
     */
    private fun applyDisplaySettings(d: JSONObject): Response? {
        if (d.has("font_scale")) {
            val raw = d.optString("font_scale")
            if (com.monthbird.app.ui.theme.AppType.SCALES.none { it.toString() == raw }) {
                return badRequest("font_scale must be one of 0.85/1.0/1.15/1.3")
            }
            runBlocking { settings.setFontScale(raw) }
        }
        if (d.has("motion")) {
            val raw = d.optString("motion")
            if (raw !in setOf("", "speed", "balanced", "comfort")) {
                return badRequest("motion must be speed/balanced/comfort")
            }
            runBlocking { settings.setMotionMode(raw) }
        }
        if (d.has("ui_scale")) {
            val parsed = d.optString("ui_scale").toFloatOrNull()
            if (parsed == null || parsed !in 1.0f..4.0f) {
                return badRequest("ui_scale must be a number in 1.0..4.0")
            }
            runBlocking {
                settings.setUiScale(
                    com.monthbird.app.data.DisplayScale.formatScale(parsed)
                )
            }
        }
        if (d.has("language")) {
            val raw = d.optString("language")
            if (raw.isNotEmpty() && raw !in setOf("en", "zh-CN")) {
                return badRequest("language must be \"\", \"en\" or \"zh-CN\"")
            }
            runBlocking { settings.setLanguage(raw) }
        }
        if (d.has("timezone")) {
            val raw = d.optString("timezone").trim()
            if (raw.isNotEmpty() && runCatching { java.time.ZoneId.of(raw) }.isFailure) {
                return badRequest("unknown timezone id")
            }
            runBlocking { settings.setTimezone(raw) }
        }
        if (d.has("clock_24")) {
            runBlocking { settings.setClock24(d.getBoolean("clock_24")) }
        }
        if (d.has("week_start")) {
            val raw = d.optString("week_start")
            if (raw !in setOf("", "monday", "sunday")) {
                return badRequest("week_start must be \"\", \"monday\" or \"sunday\"")
            }
            runBlocking { settings.setWeekStart(raw) }
        }
        if (d.has("temp_unit")) {
            runBlocking { settings.setTempUnit(d.optString("temp_unit")) }
        }
        return null
    }

    private fun applyFeeds(body: JSONObject): Response {
        val add = body.optString("add", body.optString("url", "")).trim()
        val owner = body.optString("owner_fp", "").trim().takeIf { it.isNotEmpty() }
        val name = body.optString("name", "").trim()
        val remove = body.optString("remove", "").trim()
        if (add.isEmpty() && remove.isEmpty()) return badRequest("nothing to do")
        val gateResult = when (val g = gate(body)) {
            is OpGate.Duplicate -> return okRevision()
            is OpGate.Conflict -> return conflict("revision mismatch", g.revision)
            is OpGate.Proceed -> g
        }
        if (owner != null) {
            val known = runBlocking { settings.pairedControllers() }.any { it.fingerprint == owner }
            if (!known) return badRequest("unknown subscription owner")
        }
        runBlocking {
            if (add.isNotEmpty()) repo.addFeed(add, owner, name)
            if (remove.isNotEmpty()) repo.removeFeed(remove)
            repo.refreshAll(force = true)
        }
        bumpRevision(
            type = "subscription",
            entityId = if (add.isNotEmpty()) FeedSubscription.idFor(add) else remove,
            action = if (add.isNotEmpty()) "upsert" else "delete",
            opId = gateResult.opId,
        )
        return okRevision()
    }

    /** Local events: the phone is the primary editor, the wall displays them. */
    private fun eventsList(): Response {
        val actor = requestContext.get()
        val nodes = runBlocking {
            settings.ensureCalendarsMigrated()
            settings.calendars()
        }
        val readable = readableCalendarIds(actor, nodes)
        val events = settings.localEventsSnapshot().filter { it.calendarId in readable }
        return json(Response.Status.OK, JSONObject()
            .put("ok", true)
            .put("revision", currentRevision())
            .put("events", eventsArray(events)))
    }

    /**
     * Pre-expanded page for a date range. Expansion is a pure function of
     * (events, zone, window, [OccurrenceExpander.VERSION]), so a paired device
     * or a peer cache can serve the same page; the revision ties it to the
     * wall's current state. Access is filtered per calendar, not per feed.
     */
    private fun occurrences(session: IHTTPSession): Response {
        val params = session.parameters
        val from = parseDay(params["from"]?.firstOrNull())
            ?: return badRequest("from required (YYYY-MM-DD)")
        val to = parseDay(params["to"]?.firstOrNull())
            ?: return badRequest("to required (YYYY-MM-DD)")
        if (!to.isAfter(from)) return badRequest("to must be after from")
        // A page is a screen, not a year: bounding the range bounds the
        // transient list and JSON on a 1 GB wall.
        if (ChronoUnit.DAYS.between(from, to) > 62) return badRequest("range too large")
        val zoneRaw = params["zone"]?.firstOrNull().orEmpty().ifBlank { ZoneId.systemDefault().id }
        val zone = runCatching { ZoneId.of(zoneRaw) }.getOrNull()
            ?: return badRequest("unknown zone")

        val actor = requestContext.get()
        val role = currentRole()
        val (nodes, grants) = runBlocking {
            settings.ensureCalendarsMigrated()
            settings.calendars() to settings.calendarGrants()
        }
        fun mayRead(node: CalendarNode?): Boolean {
            if (node == null || node.deleted) return false
            if (!node.isVisibleTo(actor?.fingerprint, nodes)) return false
            if (actor == null) return true // bootstrap mode
            val access = effectiveCalendarAccess(node, actor.fingerprint, role, grants)
            return access != null && access.atLeast(CalendarAccess.READ)
        }

        val array = JSONArray()
        for (feed in runBlocking { repo.feedsWithEvents() }) {
            val node = nodes.firstOrNull { it.url == feed.subscription.url && !it.deleted }
                ?: continue
            if (!mayRead(node)) continue
            OccurrenceExpander.expand(feed.events, from, to, zone).forEach { occ ->
                array.put(occurrenceJson(occ.copy(feedIndex = feed.subscription.colorIndex)))
            }
        }
        val readableLocal = settings.localEventsSnapshot().filter { event ->
            mayRead(nodes.firstOrNull { it.id == event.calendarId })
        }
        LocalEvents.occurrencesBetween(readableLocal, from, to, zone).forEach { occ ->
            array.put(occurrenceJson(occ))
        }

        return json(
            Response.Status.OK,
            JSONObject()
                .put("ok", true)
                .put("revision", currentRevision())
                .put("algo", OccurrenceExpander.VERSION)
                .put("zone", zone.id)
                .put("from", from.toString())
                .put("to", to.toString())
                .put("occurrences", array),
        )
    }

    private fun parseDay(raw: String?): LocalDate? =
        runCatching { raw?.let(LocalDate::parse) }.getOrNull()

    private fun occurrenceJson(o: Occurrence): JSONObject = JSONObject()
        .put("uid", o.uid)
        .put("title", o.title)
        .put("day", o.day.toString())
        .put("all_day", o.allDay)
        .put("start", o.startInstant?.toString() ?: "")
        .put("end", o.endInstant?.toString() ?: "")
        .put("zone", o.zone?.id ?: "")
        .put("feed", o.feedIndex)
        .put("local_id", o.localId ?: "")
        .put("local_kind", o.localKind ?: "")
        .put("desc", o.description)
        .put("loc", o.location)

    private fun applyEvents(body: JSONObject): Response {
        val update = body.optJSONObject("update")
        val add = body.optJSONObject("add") ?: update
        val remove = body.optString("remove", "").trim()
        if (add == null && remove.isEmpty()) return badRequest("nothing to do")
        val gateResult = when (val g = gate(body)) {
            is OpGate.Duplicate -> return okRevision()
            is OpGate.Conflict -> return conflict("revision mismatch", g.revision)
            is OpGate.Proceed -> g
        }
        val opId = gateResult.opId
        PerfTrace.mark("lan-event-received")
        val actor = requestContext.get()
        val (nodes, grants) = runBlocking {
            settings.ensureCalendarsMigrated()
            settings.calendars() to settings.calendarGrants()
        }
        fun mayEdit(calendarId: String): Boolean {
            if (actor == null) return true // open bootstrap mode
            val node = nodes.firstOrNull { it.id == calendarId && !it.deleted } ?: return false
            if (!node.isVisibleTo(actor.fingerprint, nodes)) return false
            if (node.kind != CalendarKind.LOCAL) return false
            val access = effectiveCalendarAccess(node, actor.fingerprint, currentRole(), grants)
            return access != null && access.atLeast(CalendarAccess.EDIT)
        }
        if (add != null) {
            var event = LocalEvent.fromJson(add) ?: return badRequest("invalid event")
            if (!mayEdit(event.calendarId)) return forbidden("cannot write to this calendar")
            actor?.let { ctx ->
                val color = runBlocking { settings.memberProfile(ctx.fingerprint)?.colorIndex }
                event = event.copy(
                    actorFp = ctx.fingerprint,
                    colorIndex = color ?: event.colorIndex,
                )
            }
            runBlocking { settings.addLocalEvent(event) }
            PerfTrace.mark("lan-event-persisted")
        }
        if (remove.isNotEmpty()) {
            val stored = settings.localEventsSnapshot()
                .firstOrNull { it.id == remove }
            if (stored != null && !mayEdit(stored.calendarId)) {
                return forbidden("cannot delete from this calendar")
            }
            runBlocking { settings.removeLocalEvent(remove) }
        }
        bumpRevision(
            type = "event",
            entityId = add?.optString("id")?.takeIf { it.isNotBlank() } ?: remove,
            action = when {
                update != null -> "update"
                add != null -> "upsert"
                else -> "delete"
            },
            opId = opId,
        )
        PerfTrace.mark("lan-event-revision")
        return json(Response.Status.OK, JSONObject().put("ok", true).put("revision", currentRevision()))
    }

    /**
     * Phone pushes one photo as a raw body with an image content type. Bytes
     * are appended to the screensaver directory; existing photos are kept.
     */
    private fun uploadPhoto(): Response {
        val bytes = requestBody.get() ?: ByteArray(0)
        if (bytes.isEmpty()) return badRequest("missing photo body")
        if (bytes.size > MAX_PHOTO_BYTES) return badRequest("photo too large (max 12 MB)")
        val ext = imageExtension(bytes) ?: return badRequest("unsupported image format")
        val dir = java.io.File(context.filesDir, "screensaver")
        dir.mkdirs()
        java.io.File(dir, "upload_%d.%s".format(System.currentTimeMillis(), ext)).writeBytes(bytes)
        bumpRevision()
        return json(Response.Status.OK, JSONObject()
            .put("ok", true)
            .put("photos", photoCount())
            .put("revision", currentRevision()))
    }

    private fun imageExtension(bytes: ByteArray): String? {
        if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
        ) return "jpg"
        if (bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        ) return "png"
        if (bytes.size >= 12 &&
            bytes.copyOfRange(0, 4).toString(Charsets.US_ASCII) == "RIFF" &&
            bytes.copyOfRange(8, 12).toString(Charsets.US_ASCII) == "WEBP"
        ) return "webp"
        if (bytes.size >= 6 &&
            bytes.copyOfRange(0, 3).toString(Charsets.US_ASCII) == "GIF"
        ) return "gif"
        return null
    }

    private fun eventsArray(events: List<LocalEvent>): JSONArray =
        JSONArray().apply { events.forEach { put(it.toJson()) } }

    /** Message board: phone posts a note shown on the wall's screensaver. */
    private fun postMessage(body: JSONObject): Response {
        val text = body.optString("text", "").trim()
        if (text.isEmpty()) return badRequest("empty text")
        val gateResult = when (val g = gate(body)) {
            is OpGate.Duplicate -> return okRevision()
            is OpGate.Conflict -> return conflict("revision mismatch", g.revision)
            is OpGate.Proceed -> g
        }
        runBlocking { settings.addMessage(text, System.currentTimeMillis()) }
        bumpRevision(type = "message", action = "upsert", opId = gateResult.opId)
        return okRevision()
    }

    private fun triggerRefresh(): Response {
        appScope.launch { repo.refreshAll(force = true) }
        bumpRevision()
        return json(Response.Status.OK, JSONObject().put("ok", true))
    }

    // ------------------------------------------------------------ helpers

    /** Number of photos stored for the screensaver (the wall reuses them). */
    private fun photoCount(): Int =
        java.io.File(context.filesDir, "screensaver").listFiles()?.size ?: 0

    private fun badRequest(message: String): Response =
        json(Response.Status.BAD_REQUEST, JSONObject().put("error", message))

    private fun unauthorized(message: String): Response =
        json(Response.Status.UNAUTHORIZED, JSONObject().put("error", message))

    private fun forbidden(message: String): Response =
        json(Response.Status.FORBIDDEN, JSONObject().put("error", message))

    private fun conflict(message: String, revision: Long = currentRevision()): Response =
        json(
            Response.Status.CONFLICT,
            JSONObject().put("error", message).put("revision", revision),
        )

    private fun json(status: Response.Status, body: JSONObject): Response {
        val text = body.toString()
        val ctx = requestContext.get()
        val recipient = ctx?.publicIdentity
        if (ctx != null && ctx.sealed && recipient != null) {
            val cipher = runBlocking { settings.identity() }.seal(
                recipient,
                text.toByteArray(Charsets.UTF_8),
                SealedEnvelope.responseContext(ctx.method, ctx.path, ctx.fingerprint),
            )
            val resp = newFixedLengthResponse(
                status, "application/json", SealedEnvelope.wrap(cipher),
            )
            resp.addHeader("Access-Control-Allow-Origin", "*")
            resp.addHeader(SealedEnvelope.HEADER, "1")
            // The signature covers the plaintext, so the phone verifies the
            // content it actually parses.
            addResponseSignature(resp, text, ctx.nonce)
            return resp
        }
        // The response signer hashes exactly these bytes.
        responseBody.set(text)
        val resp = newFixedLengthResponse(status, "application/json", text)
        resp.addHeader("Access-Control-Allow-Origin", "*")
        return resp
    }

    /**
     * Reads exactly Content-Length bytes: readBytes() waits for EOF, which
     * never arrives on a keep-alive connection.
     */
    private fun readRequestBytes(session: IHTTPSession): ByteArray {
        val declared = session.headers["content-length"]?.toLongOrNull() ?: 0L
        if (declared <= 0L) return ByteArray(0)
        if (declared > MAX_PHOTO_BYTES) throw IOException("body too large")
        val bytes = ByteArray(declared.toInt())
        var read = 0
        while (read < bytes.size) {
            val n = session.inputStream.read(bytes, read, bytes.size - read)
            if (n < 0) break
            read += n
        }
        if (read != bytes.size) throw IOException("incomplete body")
        return bytes
    }

    private fun readBody(): JSONObject {
        val raw = requestBody.get() ?: ByteArray(0)
        if (raw.isEmpty()) return JSONObject()
        return JSONObject(String(raw, Charsets.UTF_8))
    }

    private fun currentRevision(): Long = journal.current()

    /**
     * Write-path gate shared by every mutation handler.
     *
     * - `op_id` makes a retried request idempotent: a repeat must not apply the
     *   mutation twice, and must return the revision it already produced.
     * - `base_rev` is optimistic concurrency for management operations. The
     *   caller states the revision it based its decision on; a mismatch means
     *   somebody else changed the wall first, so the write is refused with the
     *   current revision instead of silently overwriting. Data-plane writes
     *   (events, settings) omit it and stay last-write-wins.
     */
    private sealed interface OpGate {
        data class Proceed(val opId: String?) : OpGate
        data class Duplicate(val revision: Long) : OpGate
        data class Conflict(val revision: Long) : OpGate
    }

    private fun gate(body: JSONObject): OpGate {
        val opId = body.optString("op_id").takeIf { it.isNotBlank() }
        if (opId != null && journal.seen(opId)) return OpGate.Duplicate(currentRevision())
        val baseRev = body.optLong("base_rev", 0L)
        if (baseRev > 0 && baseRev != currentRevision()) {
            return OpGate.Conflict(currentRevision())
        }
        return OpGate.Proceed(opId)
    }

    private fun okRevision(): Response = json(
        Response.Status.OK,
        JSONObject().put("ok", true).put("revision", currentRevision()),
    )

    private fun bumpRevision(
        type: String = "state",
        entityId: String = "",
        action: String = "update",
        opId: String? = null,
    ) {
        journal.record(type, entityId, action, requestContext.get()?.fingerprint, opId)
    }
}
