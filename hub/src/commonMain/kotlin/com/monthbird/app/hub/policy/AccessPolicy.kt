package com.monthbird.app.hub.policy

import com.monthbird.app.hub.model.CalendarAccess
import com.monthbird.app.hub.model.CalendarGrant
import com.monthbird.app.hub.model.CalendarKind
import com.monthbird.app.hub.model.CalendarNode
import com.monthbird.app.hub.model.effectiveCalendarAccess
import com.monthbird.app.hub.model.isOnWall
import com.monthbird.app.hub.model.isVisibleTo
import com.monthbird.app.pairing.ControllerRole

/** A calendar with the access the caller actually has to it. */
data class VisibleCalendar(val node: CalendarNode, val access: CalendarAccess)

/**
 * The single place that answers "may this principal see / change this
 * calendar".
 *
 * Two questions, deliberately kept apart:
 *
 * - **Visibility** comes from [CalendarNode.isVisibleTo]: the on-wall set plus
 *   the caller's own private calendars. It gates existence, not permission —
 *   another member's private calendar is not returned at all.
 * - **Access** comes from [effectiveCalendarAccess]: grants capped by the wall
 *   role. It gates what the caller may do with a calendar they can see.
 *
 * Keeping both here is what stops `/status`, `/events`, `/occurrences` and
 * `/calendars` from drifting into four slightly different rule sets.
 */
object AccessPolicy {

    /**
     * Calendars this principal may see, each with its effective access.
     *
     * A null actor means bootstrap mode — no controller is paired yet, so
     * local UI traffic is the owner. Callers pass null for that case rather
     * than inventing a fake fingerprint.
     */
    fun visibleCalendars(
        nodes: List<CalendarNode>,
        grants: List<CalendarGrant>,
        actorFp: String?,
        role: ControllerRole,
    ): List<VisibleCalendar> = nodes
        .filterNot { it.deleted }
        .filter { it.isVisibleTo(actorFp, nodes) }
        .mapNotNull { node ->
            effectiveCalendarAccess(node, actorFp, role, grants)
                ?.let { VisibleCalendar(node, it) }
        }

    /** Ids the caller may read. Bootstrap sees the whole tree. */
    fun readableIds(
        nodes: List<CalendarNode>,
        grants: List<CalendarGrant>,
        actorFp: String?,
        role: ControllerRole,
    ): Set<String> {
        val live = nodes.filterNot { it.deleted }
        if (actorFp == null) return live.map { it.id }.toSet()
        return visibleCalendars(nodes, grants, actorFp, role).map { it.node.id }.toSet()
    }

    /**
     * Feed URLs are bearer secrets: knowing one lets anyone subscribe. Only the
     * calendar's owner or an admin of it receives the URL; everyone else sees
     * an empty string, which is distinguishable from "this calendar has none".
     */
    fun canSeeFeedUrl(node: CalendarNode, actorFp: String?, access: CalendarAccess?): Boolean =
        access != null && (node.ownerFp == actorFp || access.atLeast(CalendarAccess.ADMIN))

    /** May the caller read this calendar's content? */
    fun mayRead(
        node: CalendarNode?,
        nodes: List<CalendarNode>,
        grants: List<CalendarGrant>,
        actorFp: String?,
        role: ControllerRole,
    ): Boolean {
        if (node == null || node.deleted) return false
        if (actorFp == null) return true // bootstrap mode
        if (!node.isVisibleTo(actorFp, nodes)) return false
        val access = effectiveCalendarAccess(node, actorFp, role, grants)
        return access != null && access.atLeast(CalendarAccess.READ)
    }

    /**
     * May the caller create or delete events on this calendar? Only LOCAL
     * calendars are writable: an ICS feed is a remote subscription, so a write
     * would have nowhere to go.
     */
    fun mayWriteEvents(
        node: CalendarNode?,
        nodes: List<CalendarNode>,
        grants: List<CalendarGrant>,
        actorFp: String?,
        role: ControllerRole,
    ): Boolean {
        if (actorFp == null) return true // bootstrap mode
        if (node == null || node.deleted) return false
        if (node.kind != CalendarKind.LOCAL) return false
        if (!node.isVisibleTo(actorFp, nodes)) return false
        val access = effectiveCalendarAccess(node, actorFp, role, grants)
        return access != null && access.atLeast(CalendarAccess.EDIT)
    }

    /**
     * May the caller flip this calendar between on-wall and owner-only?
     *
     * A private calendar belongs to its owner alone, so an admin only gets a
     * say once it is already shared with the wall. The family root is always on
     * the wall and rejects the toggle entirely (checked by the caller, which
     * owns the wording of that error).
     */
    fun mayToggleVisibility(
        node: CalendarNode,
        grants: List<CalendarGrant>,
        actorFp: String?,
        role: ControllerRole,
    ): Boolean {
        if (node.deleted || node.isRoot) return false
        if (actorFp == null) return true // bootstrap: local UI is the owner
        if (node.ownerFp == actorFp) return true
        if (!node.onWall) return false
        val access = effectiveCalendarAccess(node, actorFp, role, grants)
        return access != null && access.atLeast(CalendarAccess.ADMIN)
    }

    /** Every ICS-backed child calendar currently published to displays. */
    fun onWallUrls(nodes: List<CalendarNode>): Set<String> =
        nodes.filterNot { it.deleted }
            .filter { it.isOnWall(nodes) }
            .mapNotNull { it.url }
            .toSet()
}
