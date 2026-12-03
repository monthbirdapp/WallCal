package com.monthbird.app.lan

import com.monthbird.app.data.ReminderScheduler
import com.monthbird.app.hub.model.CalendarAccess
import com.monthbird.app.hub.model.CalendarGrant
import com.monthbird.app.hub.model.CalendarKind
import com.monthbird.app.hub.model.CalendarNode
import com.monthbird.app.hub.model.CalendarState
import com.monthbird.app.hub.model.FeedSubscription
import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.hub.model.effectiveCalendarAccess
import com.monthbird.app.hub.model.isOnWall
import com.monthbird.app.hub.model.isVisibleTo
import com.monthbird.app.hub.policy.AccessPolicy
import com.monthbird.app.pairing.ControllerRole
import fi.iki.elonen.NanoHTTPD.Response
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * The calendar tree: list, bind, unbind, share, revoke and visibility.
 *
 * Binding rules, all enforced here because they are one decision:
 *
 * - A calendar with no parent becomes MAIN and is owned by the caller.
 * - A calendar with a parent becomes CHILD and follows that parent's
 *   visibility; a child can never be a parent.
 * - A source key is exclusive per hub until the calendar is unbound.
 */
class CalendarRoutes(ctx: LanContext) : Routes(ctx) {

    fun list(): Response {
        val (nodes, grants) = runBlocking {
            ctx.settings.ensureCalendarsMigrated()
            ctx.settings.calendars() to ctx.settings.calendarGrants()
        }
        val actorFp = caller()?.fingerprint
        val role = currentRole()
        val arr = JSONArray()
        AccessPolicy.visibleCalendars(nodes, grants, actorFp, role).forEach { visible ->
            arr.put(
                LanJson.calendar(
                    visible.node,
                    visible.access,
                    nodes,
                    showUrl = AccessPolicy.canSeeFeedUrl(
                        visible.node, actorFp, visible.access,
                    ),
                )
            )
        }
        return json(Response.Status.OK, JSONObject().put("ok", true).put("calendars", arr))
    }

    fun bind(body: JSONObject): Response {
        val actor = caller() ?: return forbidden("pair a controller first")
        if (!currentRole().atLeast(ControllerRole.EDITOR)) {
            return forbidden("editor role required to bind a calendar")
        }
        return withGate(body) { opId ->
            bindGated(body, actor.fingerprint, opId)
        }
    }

    private fun bindGated(body: JSONObject, actorFp: String, opId: String?): Response {
        val kind = CalendarKind.parse(body.optString("kind", "ics"))
        val url = body.optString("url").trim().takeIf { it.isNotEmpty() }
        if (kind == CalendarKind.ICS && url == null) {
            return badRequest("url required for an ICS calendar")
        }
        val role = currentRole()
        val parentId = body.optString("parent_id").trim().takeIf { it.isNotEmpty() }
        val requestedOwner = body.optString("owner_fp").trim().takeIf { it.isNotEmpty() }
        val owner = if (role.atLeast(ControllerRole.ADMIN)) requestedOwner ?: actorFp else actorFp
        if (owner != actorFp &&
            runBlocking { ctx.settings.pairedControllers() }.none { it.fingerprint == owner }
        ) return badRequest("unknown owner")

        val sourceKey = body.optString("source_key").trim().ifEmpty {
            if (kind == CalendarKind.ICS && url != null) FeedSubscription.idFor(url)
            else "cal-" + java.util.UUID.randomUUID().toString().take(12)
        }
        val nodes = runBlocking {
            ctx.settings.ensureCalendarsMigrated()
            ctx.settings.calendars()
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
            val grants = runBlocking { ctx.settings.calendarGrants() }
            val parentAccess = effectiveCalendarAccess(parent, actorFp, role, grants)
            val mayBindOwn = parent.isRoot && actorFp == owner
            if (!mayBindOwn && (parentAccess == null || !parentAccess.atLeast(CalendarAccess.ADMIN))) {
                return forbidden("admin access to the parent calendar required")
            }
        }

        val name = body.optString("name").trim().take(CalendarNode.MAX_NAME).ifEmpty {
            url?.substringAfterLast('/')?.ifBlank { "Calendar" } ?: "Calendar"
        }
        val ownerColor = runBlocking { ctx.settings.memberProfile(owner)?.colorIndex }
            ?: (nodes.size % MemberProfile.COLOR_COUNT)
        val now = System.currentTimeMillis() / 1000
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
            // family calendar (a CHILD) makes it family-wide, because binding
            // is sharing and a child follows its parent.
            onWall = if (parent == null) false else parent.isOnWall(nodes),
            colorIndex = ownerColor,
            createdAt = now,
            updatedAt = now,
        )
        runBlocking { ctx.settings.upsertCalendar(node) }
        val grantsNow = runBlocking { ctx.settings.calendarGrants() }
        val accessNow = effectiveCalendarAccess(node, actorFp, role, grantsNow)
            ?: CalendarAccess.OWNER
        ctx.bump(type = "calendar", entityId = node.id, action = "bind", opId = opId)
        // A newly bound child inherits its parent's visibility, so the set of
        // calendars that may ring on the wall just changed.
        ctx.appScope.launch { ReminderScheduler.reschedule(ctx.appContext) }
        return json(
            Response.Status.OK,
            JSONObject().put("ok", true)
                .put("calendar", LanJson.calendar(node, accessNow, nodes + node, showUrl = true)),
        )
    }

    fun unbind(body: JSONObject): Response {
        val actor = caller() ?: return forbidden("pair a controller first")
        return withGate(body) { opId ->
            val id = body.optString("id").trim()
            if (id.isEmpty()) return@withGate badRequest("id required")
            val (nodes, grants) = runBlocking {
                ctx.settings.ensureCalendarsMigrated()
                ctx.settings.calendars() to ctx.settings.calendarGrants()
            }
            val node = nodes.firstOrNull { it.id == id && !it.deleted }
                ?: return@withGate notFound("unknown calendar")
            if (node.isRoot) return@withGate forbidden("the family calendar cannot be unbound")
            val access = effectiveCalendarAccess(node, actor.fingerprint, currentRole(), grants)
            val ownsIt = node.ownerFp == actor.fingerprint &&
                currentRole().atLeast(ControllerRole.EDITOR)
            if (!ownsIt && (access == null || !access.atLeast(CalendarAccess.ADMIN))) {
                return@withGate forbidden("admin access required")
            }
            runBlocking { ctx.settings.deleteCalendar(id) }
            ctx.bump(type = "calendar", entityId = id, action = "delete", opId = opId)
            // Deleting a calendar removes a whole subtree of feeds; cancel alarms.
            ctx.appScope.launch { ReminderScheduler.reschedule(ctx.appContext) }
            okRevision()
        }
    }

    fun share(body: JSONObject): Response {
        val actor = caller() ?: return forbidden("pair a controller first")
        return withGate(body) { opId ->
            val id = body.optString("id").trim()
            val grantee = body.optString("grantee_fp").trim()
            if (id.isEmpty() || grantee.isEmpty()) return@withGate badRequest("id and grantee_fp required")
            val access = CalendarAccess.entries
                .firstOrNull { it.name.equals(body.optString("access").trim(), ignoreCase = true) }
                ?: return@withGate badRequest("access must be read or edit")
            if (access.rank > CalendarAccess.EDIT.rank) {
                return@withGate badRequest("access must be read or edit")
            }
            val (nodes, grants) = runBlocking {
                ctx.settings.ensureCalendarsMigrated()
                ctx.settings.calendars() to ctx.settings.calendarGrants()
            }
            val node = nodes.firstOrNull { it.id == id && !it.deleted }
                ?: return@withGate notFound("unknown calendar")
            val mine = effectiveCalendarAccess(node, actor.fingerprint, currentRole(), grants)
            if (mine == null || !mine.atLeast(CalendarAccess.ADMIN)) {
                return@withGate forbidden("admin access required to share")
            }
            if (grantee == actor.fingerprint) return@withGate badRequest("cannot share with yourself")
            if (runBlocking { ctx.settings.pairedControllers() }.none { it.fingerprint == grantee }) {
                return@withGate badRequest("unknown member")
            }
            runBlocking {
                ctx.settings.upsertCalendarGrant(
                    CalendarGrant(
                        calendarId = id,
                        granteeFp = grantee,
                        access = access,
                        grantedBy = actor.fingerprint,
                        createdAt = System.currentTimeMillis() / 1000,
                    )
                )
            }
            ctx.bump(type = "calendar", entityId = id, action = "share", opId = opId)
            okRevision()
        }
    }

    fun revoke(body: JSONObject): Response {
        val actor = caller() ?: return forbidden("pair a controller first")
        return withGate(body) { opId ->
            val id = body.optString("id").trim()
            val grantee = body.optString("grantee_fp").trim()
            if (id.isEmpty() || grantee.isEmpty()) return@withGate badRequest("id and grantee_fp required")
            val (nodes, grants) = runBlocking {
                ctx.settings.ensureCalendarsMigrated()
                ctx.settings.calendars() to ctx.settings.calendarGrants()
            }
            val node = nodes.firstOrNull { it.id == id && !it.deleted }
                ?: return@withGate notFound("unknown calendar")
            val mine = effectiveCalendarAccess(node, actor.fingerprint, currentRole(), grants)
            if (mine == null || !mine.atLeast(CalendarAccess.ADMIN)) {
                return@withGate forbidden("admin access required")
            }
            runBlocking { ctx.settings.removeCalendarGrant(id, grantee) }
            ctx.bump(type = "calendar", entityId = id, action = "revoke", opId = opId)
            okRevision()
        }
    }

    /**
     * Move a calendar between "shown on the wall" (the household sees it) and
     * "just me" (only the owner's phones see it).
     *
     * The family root is always shared and a child follows its parent, so only
     * a MAIN calendar can be toggled. The permission question itself lives in
     * [AccessPolicy.mayToggleVisibility]; this method owns the wording and the
     * side effects.
     */
    fun visibility(body: JSONObject): Response {
        val actor = caller() ?: return forbidden("pair a controller first")
        return withGate(body) { opId ->
            val id = body.optString("id").trim()
            if (id.isEmpty()) return@withGate badRequest("id required")
            val onWall = body.optBoolean("on_wall", true)
            val nodes = runBlocking {
                ctx.settings.ensureCalendarsMigrated()
                ctx.settings.calendars()
            }
            val node = nodes.firstOrNull { it.id == id && !it.deleted }
                ?: return@withGate notFound("unknown calendar")
            if (node.isRoot) {
                return@withGate forbidden("the family calendar is always shown on the wall")
            }
            if (node.state != CalendarState.MAIN) {
                return@withGate badRequest("child calendars follow their parent")
            }
            val grants = runBlocking { ctx.settings.calendarGrants() }
            if (!AccessPolicy.mayToggleVisibility(node, grants, actor.fingerprint, currentRole())) {
                return@withGate forbidden("only the calendar owner can change visibility")
            }
            runBlocking {
                ctx.settings.upsertCalendar(
                    node.copy(onWall = onWall, updatedAt = System.currentTimeMillis() / 1000)
                )
            }
            ctx.bump(type = "calendar", entityId = id, action = "visibility", opId = opId)
            // Hiding a calendar must also cancel its pending alarms, otherwise
            // the next reminder still rings and leaks a private title.
            ctx.appScope.launch { ReminderScheduler.reschedule(ctx.appContext) }

            val updated = nodes.map { if (it.id == id) it.copy(onWall = onWall) else it }
            val access = effectiveCalendarAccess(
                updated.first { it.id == id }, actor.fingerprint, currentRole(), grants,
            ) ?: CalendarAccess.OWNER
            return@withGate json(
                Response.Status.OK,
                JSONObject().put("ok", true)
                    .put("revision", currentRevision())
                    .put(
                        "calendar",
                        LanJson.calendar(updated.first { it.id == id }, access, updated, showUrl = true),
                    ),
            )
        }
    }
}
