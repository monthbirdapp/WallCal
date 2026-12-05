package com.monthbird.app.checklist

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Which task reminders are worth arming, and when they fire.
 *
 * Pure, so the rules can be tested without an AlarmManager — and so the hub can
 * reuse them if a headless host ever gains notifications. The rules are small
 * but each one exists because the alternative is a notification nobody wants:
 *
 *  - **No reminder set** — nothing to arm.
 *  - **No date** — a reminder with no day cannot be placed.
 *  - **Closed** — a finished task must not still ping. This is the case that
 *    matters most: the user closed it precisely because they were done.
 *  - **Already fired** — arming an alarm for a past instant either never fires
 *    or fires immediately; neither is "remind me at 08:00".
 *  - **Beyond the window** — an alarm for next month would be cancelled and
 *    re-armed by the midnight refresh anyway, so only the near days are armed.
 */
object ChecklistReminders {

    /** One alarm to arm: which list, when, and how much is left. */
    data class Due(
        val listId: String,
        val title: String,
        val fireAt: Instant,
        val remaining: Int,
    ) {
        /** Stable identity for an alarm's request code and cancellation. */
        val key: String get() = "task|$listId|${fireAt.epochSecond}"
    }

    /**
     * The alarms to arm now.
     *
     * @param lists every list the wall holds
     * @param now the moment "already fired" is judged against
     * @param zone the display zone; a reminder is a wall-clock time in it
     * @param horizonDays how far ahead to arm; the midnight refresh covers beyond
     */
    fun due(
        lists: List<Checklist>,
        now: Instant,
        zone: ZoneId,
        horizonDays: Long = 2,
    ): List<Due> {
        val today = LocalDate.ofInstant(now, zone)
        val lastDay = today.plusDays(horizonDays)
        return lists.mapNotNull { list ->
            val minute = list.remindMinute ?: return@mapNotNull null
            val due = list.due ?: return@mapNotNull null
            if (list.done) return@mapNotNull null
            if (due.isBefore(today) || due.isAfter(lastDay)) return@mapNotNull null
            val fireAt = due.atTime(minute / 60, minute % 60).atZone(zone).toInstant()
            if (!fireAt.isAfter(now)) return@mapNotNull null
            Due(
                listId = list.id,
                title = list.title,
                fireAt = fireAt,
                remaining = list.remaining.size,
            )
        }.sortedBy { it.fireAt }
    }
}
