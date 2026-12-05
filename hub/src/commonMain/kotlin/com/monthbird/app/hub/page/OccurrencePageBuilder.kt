package com.monthbird.app.hub.page

import com.monthbird.app.hub.model.CalendarGrant
import com.monthbird.app.hub.model.CalendarNode
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.policy.AccessPolicy
import com.monthbird.app.ics.IcsEvent
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.ics.OccurrenceExpander
import com.monthbird.app.hub.model.LocalEvents
import com.monthbird.app.pairing.ControllerRole
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** One ICS source as the page builder needs it: the parsed events and its colour. */
data class FeedSource(
    val calendarId: String,
    val url: String,
    val colorIndex: Int,
    val events: List<IcsEvent>,
)

/** Everything a page needs, supplied by the host. Keeps this class free of IO. */
interface PageInputs {
    suspend fun nodes(): List<CalendarNode>
    suspend fun grants(): List<CalendarGrant>
    suspend fun feeds(): List<FeedSource>
    suspend fun localEvents(): List<LocalEvent>

    /**
     * Checklists, so a scheduled one appears as a task on its day.
     *
     * A task is a checklist with a date, so it enters the page through the same
     * expansion as an event — there is no `/tasks` list to fetch and no second
     * merge point where a controller could see a different calendar from the
     * wall. Defaulted to empty so a host with no checklist store still compiles
     * and still serves events.
     */
    suspend fun checklists(): List<com.monthbird.app.checklist.Checklist> = emptyList()

    /**
     * Fingerprint → display name, for labelling an assigned task.
     *
     * Defaulted to empty so a host with no member directory still serves pages;
     * an assigned task then travels without a name rather than with a hash.
     */
    suspend fun memberNames(): Map<String, String> = emptyMap()

    fun revision(): Long
}

/** A built page, or the reason it could not be built. */
sealed interface PageResult {
    data class Ok(
        val revision: Long,
        val algo: Int,
        val zone: ZoneId,
        val from: LocalDate,
        val to: LocalDate,
        val occurrences: List<Occurrence>,
    ) : PageResult

    data class Rejected(val reason: String) : PageResult
}

/**
 * Builds the pre-expanded occurrence page served by `/occurrences`, and the
 * event list served by `/events`.
 *
 * Expansion is a pure function of (events, zone, window, algorithm version), so
 * a page is cacheable by revision and two implementations that disagree would
 * draw different days. That is why the rules live here rather than in a
 * handler: a controller, a display and a future peer cache all have to produce
 * byte-identical pages for the same revision.
 *
 * The access filtering happens *before* expansion, so a private calendar's
 * events never enter a list that a screenshot or a log could capture.
 */
class OccurrencePageBuilder(private val inputs: PageInputs) {

    companion object {
        /** A page is one screen, not a year: bounding the range bounds the work. */
        const val MAX_RANGE_DAYS = 62L
    }

    suspend fun build(
        from: LocalDate,
        to: LocalDate,
        zone: ZoneId,
        actorFp: String?,
        role: ControllerRole,
    ): PageResult {
        if (!to.isAfter(from)) return PageResult.Rejected("to must be after from")
        if (ChronoUnit.DAYS.between(from, to) > MAX_RANGE_DAYS) {
            return PageResult.Rejected("range too large")
        }

        val nodes = inputs.nodes()
        val grants = inputs.grants()
        val out = ArrayList<Occurrence>(64)

        val byUrl = nodes.filterNot { it.deleted }.associateBy { it.url }
        for (feed in inputs.feeds()) {
            val node = byUrl[feed.url] ?: continue
            if (!AccessPolicy.mayRead(node, nodes, grants, actorFp, role)) continue
            OccurrenceExpander.expand(feed.events, from, to, zone).forEach { occ ->
                out += occ.copy(feedIndex = feed.colorIndex)
            }
        }

        val byId = nodes.filterNot { it.deleted }.associateBy { it.id }
        val readableLocal = inputs.localEvents().filter { event ->
            AccessPolicy.mayRead(byId[event.calendarId], nodes, grants, actorFp, role)
        }
        out += LocalEvents.occurrencesBetween(readableLocal, from, to, zone)
        // Tasks last, so a task and an event on the same day keep the event's
        // position in a stable order and the task is the addition, not something
        // that shifts every other block.
        val lists = inputs.checklists()
        val taskOccs = com.monthbird.app.checklist.ChecklistOccurrences
            .occurrencesBetween(lists, from, to, zone)
        if (taskOccs.isNotEmpty()) {
            // Resolve the assignee to a name here, where the member directory
            // is reachable. A controller receiving the fingerprint instead
            // would have to fetch `/controllers` just to label a row, and a
            // remote frame would show a hash where the wall shows "Dad".
            val names = inputs.memberNames()
            out += taskOccs.map { occ ->
                val name = lists.firstOrNull { occ.uid == "checklist:${it.id}" }
                    ?.assignee?.let { names[it] }?.takeIf { it.isNotBlank() }
                if (name == null) occ else occ.copy(taskAssigneeName = name)
            }
        }

        return PageResult.Ok(
            revision = inputs.revision(),
            algo = OccurrenceExpander.VERSION,
            zone = zone,
            from = from,
            to = to,
            occurrences = out,
        )
    }

    /** Local events this principal may see, for `GET /events`. */
    suspend fun readableEvents(actorFp: String?, role: ControllerRole): List<LocalEvent> {
        val nodes = inputs.nodes()
        val grants = inputs.grants()
        val byId = nodes.filterNot { it.deleted }.associateBy { it.id }
        return inputs.localEvents().filter { event ->
            actorFp == null || AccessPolicy.mayRead(byId[event.calendarId], nodes, grants, actorFp, role)
        }
    }
}
