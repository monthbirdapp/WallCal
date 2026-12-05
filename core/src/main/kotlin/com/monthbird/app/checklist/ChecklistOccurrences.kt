package com.monthbird.app.checklist

import com.monthbird.app.ics.Occurrence
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId

/**
 * Tasks on the calendar.
 *
 * A checklist with a [Checklist.due] day *is* a task, and a task belongs on the
 * day it is due. Everything else about it is a drawing question, which is why
 * this file only produces [Occurrence]s and adds no new render path:
 *
 *  - **due, no time** — all-day. It claims the day.
 *  - **due + [Checklist.remindMinute]** — still all-day, with the reminder shown
 *    in the title prefix ("09:00 提醒"). Nothing is being held for that hour, so
 *    drawing a block would lie about the day's shape.
 *  - **due + [Checklist.startMinute]** — a timed occurrence, so it gets a block
 *    in the timeline and a time prefix in the agenda. It is marked
 *    [LOCAL_KIND_TASK] so a renderer that wants to distinguish "task" from
 *    "event" can, without a second list.
 *
 * A finished task is left out. A wall listing what is left of the week should not
 * show what was already done — including the case where a task was closed with
 * lines still unticked, because closing it *was* the decision.
 *
 * Items do not produce occurrences, ever. A sub-line has no time of its own by
 * design; if it did, it would be its own list (see [Checklist]).
 */
object ChecklistOccurrences {

    /** [Occurrence.localKind] for a checklisted task; the wall uses it for style. */
    const val LOCAL_KIND_TASK = com.monthbird.app.ics.OccurrenceTask.KIND

    /**
     * Tasks due in the month [anchor] covers.
     *
     * The window is padded by ten days on each side, matching the local-event
     * expansion: the month grid draws a few leading/trailing days from the
     * neighbouring months, and a task there must appear in them rather than pop
     * in when the user pages.
     */
    fun occurrencesFor(
        lists: List<Checklist>,
        anchor: YearMonth,
        displayZone: ZoneId,
    ): List<Occurrence> = occurrencesBetween(
        lists,
        anchor.atDay(1).minusDays(10),
        anchor.plusMonths(1).atDay(1).plusDays(10),
        displayZone,
    )

    fun occurrencesBetween(
        lists: List<Checklist>,
        windowStart: LocalDate,
        windowEndExclusive: LocalDate,
        displayZone: ZoneId,
    ): List<Occurrence> = lists.mapNotNull { list ->
        val due = list.due ?: return@mapNotNull null
        // Only an explicit close hides a task. Ticking the last box is not a
        // decision to clear the calendar — someone may still check the wall on
        // the way out and want to see that it was Saturday's job.
        if (list.done) return@mapNotNull null
        if (due < windowStart || due >= windowEndExclusive) return@mapNotNull null
        list.toOccurrence(due, displayZone)
    }

    private fun Checklist.toOccurrence(day: LocalDate, zone: ZoneId): Occurrence {
        val start = startMinute?.let { m ->
            day.atTime(LocalTime.of(m / 60, m % 60)).atZone(zone).toInstant()
        }
        val end = start?.let { s -> s.plusSeconds(durationMinutes * 60L) }

        // The title stays the user's text. "When to be told" travels as a field
        // rather than baked into the title, because a prefix in core would be a
        // hard-coded language: the wall is bilingual and a controller may be
        // neither. Renderers format [remindMinute] from their own strings.
        return Occurrence(
            uid = "checklist:$id",
            title = title,
            day = day,
            allDay = startMinute == null,
            startInstant = start,
            endInstant = end,
            zone = if (start == null) null else zone,
            description = buildString {
                // Progress only. The assignee is a fingerprint here — a wall has
                // no way to turn it into a name, and putting the raw value in
                // `description` made the detail sheet read "Notes: 7f3a9c…".
                // The host resolves it to a display name and sets
                // `taskAssigneeName`, which is display-only by design.
                if (items.isNotEmpty()) append(progress)
            },
            feedIndex = TASK_COLOR_BASE + (if (kind == Kind.CUSTOM) 0 else kind.ordinal),
            localId = id,
            localKind = LOCAL_KIND_TASK,
            taskRemindMinute = remindMinute?.takeIf { startMinute == null },
            taskDoneCount = doneCount,
            taskTotal = items.size,
        )
    }

    /**
     * Feed index base for a task's colour.
     *
     * Far above any feed or member index so a task never takes a member's colour
     * by accident; the palette maps assigned indices and falls back for the rest.
     */
    const val TASK_COLOR_BASE = 200
}
