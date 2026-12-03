package com.monthbird.app.hub.lan

import com.monthbird.app.hub.model.CalendarAccess
import com.monthbird.app.hub.model.CalendarGrant
import com.monthbird.app.hub.model.CalendarKind
import com.monthbird.app.hub.model.CalendarNode
import com.monthbird.app.hub.model.CalendarState
import com.monthbird.app.hub.model.FeedSubscription
import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.hub.model.effectiveCalendarAccess
import com.monthbird.app.hub.model.isOnWall
import com.monthbird.app.hub.policy.AccessPolicy
import com.monthbird.app.pairing.ControllerRole
import dcc.v0.HubApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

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

    fun list(): LanResponse {
        val (nodes, grants) = runBlocking {
            ctx.store.ensureCalendarsMigrated()
            ctx.store.calendars() to ctx.store.calendarGrants()
        }
        val actorFp = caller()?.fingerprint
        val role = currentRole()
        val response = HubApi.CalendarListResponse.newBuilder().setOk(true)
        AccessPolicy.visibleCalendars(nodes, grants, actorFp, role).forEach { visible ->
            response.addCalendars(
                WireMap.calendar(
                    visible.node,
                    visible.access,
                    nodes,
                    showUrl = AccessPolicy.canSeeFeedUrl(
                        visible.node, actorFp, visible.access,
                    ),
                )
            )
        }
        return respond(response.build())
    }

    fun bind(request: HubApi.CalendarBindRequest): LanResponse {
        val actor = caller() ?: return forbidden("pair a controller first")
        if (!currentRole().atLeast(ControllerRole.EDITOR)) {
            return forbidden("editor role required to bind a calendar")
        }
        return withGate(request.context) { opId ->
            bindGated(request, actor.fingerprint, opId)
        }
    }

    private fun bindGated(
        request: HubApi.CalendarBindRequest,
        actorFp: String,
        opId: String?,
    ): LanResponse {
        val kind = WireMap.kindOf(request.kind)
        val url = request.url.trim().takeIf { it.isNotEmpty() }
        if (kind == CalendarKind.ICS && url == null) {
            return badRequest("url required for an ICS calendar")
        }
        val role = currentRole()
        val parentId = request.parentId.trim().takeIf { it.isNotEmpty() }
        val requestedOwner = request.ownerFp.trim().takeIf { it.isNotEmpty() }
        val owner = if (role.atLeast(ControllerRole.ADMIN)) requestedOwner ?: actorFp else actorFp
        if (owner != actorFp &&
            runBlocking { ctx.store.pairedControllers() }.none { it.fingerprint == owner }
        ) return badRequest("unknown owner")

        val sourceKey = request.sourceKey.trim().ifEmpty {
            if (kind == CalendarKind.ICS && url != null) FeedSubscription.idFor(url)
            else "cal-" + java.util.UUID.randomUUID().toString().take(12)
        }
        val nodes = runBlocking {
            ctx.store.ensureCalendarsMigrated()
            ctx.store.calendars()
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
            val grants = runBlocking { ctx.store.calendarGrants() }
            val parentAccess = effectiveCalendarAccess(parent, actorFp, role, grants)
            val mayBindOwn = parent.isRoot && actorFp == owner
            if (!mayBindOwn && (parentAccess == null || !parentAccess.atLeast(CalendarAccess.ADMIN))) {
                return forbidden("admin access to the parent calendar required")
            }
        }

        val name = request.name.trim().take(CalendarNode.MAX_NAME).ifEmpty {
            url?.substringAfterLast('/')?.ifBlank { "Calendar" } ?: "Calendar"
        }
        val ownerColor = runBlocking { ctx.store.memberProfile(owner)?.colorIndex }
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
        runBlocking { ctx.store.upsertCalendar(node) }
        val grantsNow = runBlocking { ctx.store.calendarGrants() }
        val accessNow = effectiveCalendarAccess(node, actorFp, role, grantsNow)
            ?: CalendarAccess.OWNER
        ctx.bump(type = "calendar", entityId = node.id, action = "bind", opId = opId)
        // A newly bound child inherits its parent's visibility, so the set of
        // calendars that may ring on the wall just changed.
        ctx.appScope.launch { ctx.onRemindersChanged?.invoke() }
        return respond(
            HubApi.CalendarResponse.newBuilder()
                .setOk(true)
                .setCalendar(
                    WireMap.calendar(node, accessNow, nodes + node, showUrl = true)
                )
                .build(),
        )
    }

    fun unbind(request: HubApi.CalendarIdRequest): LanResponse {
        val actor = caller() ?: return forbidden("pair a controller first")
        return withGate(request.context) { opId ->
            val id = request.id.trim()
            if (id.isEmpty()) return@withGate badRequest("id required")
            val (nodes, grants) = runBlocking {
                ctx.store.ensureCalendarsMigrated()
                ctx.store.calendars() to ctx.store.calendarGrants()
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
            runBlocking { ctx.store.deleteCalendar(id) }
            ctx.bump(type = "calendar", entityId = id, action = "delete", opId = opId)
            // Deleting a calendar removes a whole subtree of feeds; cancel alarms.
            ctx.appScope.launch { ctx.onRemindersChanged?.invoke() }
            ack()
        }
    }

    fun share(request: HubApi.CalendarGrantRequest): LanResponse {
        val actor = caller() ?: return forbidden("pair a controller first")
        return withGate(request.context) { opId ->
            val id = request.id.trim()
            val grantee = request.granteeFp.trim()
            if (id.isEmpty() || grantee.isEmpty()) {
                return@withGate badRequest("id and grantee_fp required")
            }
            val access = WireMap.accessOf(request.access)
            if (access.rank > CalendarAccess.EDIT.rank) {
                return@withGate badRequest("access must be read or edit")
            }
            val (nodes, grants) = runBlocking {
                ctx.store.ensureCalendarsMigrated()
                ctx.store.calendars() to ctx.store.calendarGrants()
            }
            val node = nodes.firstOrNull { it.id == id && !it.deleted }
                ?: return@withGate notFound("unknown calendar")
            val mine = effectiveCalendarAccess(node, actor.fingerprint, currentRole(), grants)
            if (mine == null || !mine.atLeast(CalendarAccess.ADMIN)) {
                return@withGate forbidden("admin access required to share")
            }
            if (grantee == actor.fingerprint) {
                return@withGate badRequest("cannot share with yourself")
            }
            if (runBlocking { ctx.store.pairedControllers() }.none { it.fingerprint == grantee }) {
                return@withGate badRequest("unknown member")
            }
            runBlocking {
                ctx.store.upsertCalendarGrant(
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
            ack()
        }
    }

    fun revoke(request: HubApi.CalendarGrantRequest): LanResponse {
        val actor = caller() ?: return forbidden("pair a controller first")
        return withGate(request.context) { opId ->
            val id = request.id.trim()
            val grantee = request.granteeFp.trim()
            if (id.isEmpty() || grantee.isEmpty()) {
                return@withGate badRequest("id and grantee_fp required")
            }
            val (nodes, grants) = runBlocking {
                ctx.store.ensureCalendarsMigrated()
                ctx.store.calendars() to ctx.store.calendarGrants()
            }
            val node = nodes.firstOrNull { it.id == id && !it.deleted }
                ?: return@withGate notFound("unknown calendar")
            val mine = effectiveCalendarAccess(node, actor.fingerprint, currentRole(), grants)
            if (mine == null || !mine.atLeast(CalendarAccess.ADMIN)) {
                return@withGate forbidden("admin access required")
            }
            runBlocking { ctx.store.removeCalendarGrant(id, grantee) }
            ctx.bump(type = "calendar", entityId = id, action = "revoke", opId = opId)
            ack()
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
    fun visibility(request: HubApi.CalendarVisibilityWrite): LanResponse {
        val actor = caller() ?: return forbidden("pair a controller first")
        return withGate(request.context) { opId ->
            val id = request.id.trim()
            if (id.isEmpty()) return@withGate badRequest("id required")
            // Absent means "show it": the only writes that omit this field are
            // ones that predate it, and those meant to publish.
            val onWall = if (request.hasOnWall()) request.onWall else true
            val nodes = runBlocking {
                ctx.store.ensureCalendarsMigrated()
                ctx.store.calendars()
            }
            val node = nodes.firstOrNull { it.id == id && !it.deleted }
                ?: return@withGate notFound("unknown calendar")
            if (node.isRoot) {
                return@withGate forbidden("the family calendar is always shown on the wall")
            }
            if (node.state != CalendarState.MAIN) {
                return@withGate badRequest("child calendars follow their parent")
            }
            val grants = runBlocking { ctx.store.calendarGrants() }
            if (!AccessPolicy.mayToggleVisibility(node, grants, actor.fingerprint, currentRole())) {
                return@withGate forbidden("only the calendar owner can change visibility")
            }
            runBlocking {
                ctx.store.upsertCalendar(
                    node.copy(onWall = onWall, updatedAt = System.currentTimeMillis() / 1000)
                )
            }
            ctx.bump(type = "calendar", entityId = id, action = "visibility", opId = opId)
            // Hiding a calendar must also cancel its pending alarms, otherwise
            // the next reminder still rings and leaks a private title.
            ctx.appScope.launch { ctx.onRemindersChanged?.invoke() }

            val updated = nodes.map { if (it.id == id) it.copy(onWall = onWall) else it }
            val access = effectiveCalendarAccess(
                updated.first { it.id == id }, actor.fingerprint, currentRole(), grants,
            ) ?: CalendarAccess.OWNER
            return@withGate respond(
                HubApi.CalendarResponse.newBuilder()
                    .setOk(true)
                    .setRevision(currentRevision())
                    .setCalendar(
                        WireMap.calendar(
                            updated.first { it.id == id }, access, updated, showUrl = true,
                        )
                    )
                    .build(),
            )
        }
    }
}
