package com.monthbird.app.ui

import com.monthbird.app.data.DisplayPrefs
import com.monthbird.app.ics.Occurrence
import java.time.LocalDateTime

/**
 * How an occurrence is written on one line, in the three surfaces that show a
 * list rather than a grid.
 *
 * This used to be four copies of the same six lines (month cell, week column,
 * agenda, the classic panel), and the copies were the reason a task's time was
 * about to be added in four places with four chances to disagree. One function.
 *
 * A task is deliberately *not* labelled here. Whether it reads as "09:00 买菜" or
 * "任务 09:00 买菜" is a design decision for each surface, and baking it in would
 * make the month cell, which has room for eight characters, use the agenda's
 * wording. What this function guarantees is only the part that must not vary:
 * *a time is shown when there is a time*, whichever of the two kinds it is.
 */
internal object OccurrenceText {

    /** "09:00 " for a timed event, or for a task that pings at a time. */
    fun prefix(occ: Occurrence, prefs: DisplayPrefs, reminderMark: String = ""): String {
        // A reminder-only task is all-day, so the `allDay` early return below
        // would swallow its time. Checked first for that reason.
        occ.taskRemindMinute?.let {
            // The mark is what separates "starts at 08:00" from "tells me at
            // 08:00". Without it the two read identically on a wall, and the
            // distinction is the whole point of having two controls.
            val time = clock(it)
            return if (reminderMark.isEmpty()) "$time " else "$time $reminderMark "
        }
        if (occ.allDay) return ""
        val start = occ.startInstant ?: return ""
        val zone = occ.zone ?: prefs.zone
        return prefs.timeText(LocalDateTime.ofInstant(start, zone)) + " "
    }

    /** The same time without the trailing space, for a column that needs it bare. */
    fun time(occ: Occurrence, prefs: DisplayPrefs): String = prefix(occ, prefs).trim()

    /**
     * One line for a list row: time, title, and a task's progress.
     *
     * The clock is taken from [prefix] regardless of `allDay`, so a task that
     * only pings at a time reads as "09:00 提醒 倒垃圾". Writing
     * `if (allDay) title` at the call sites — as they all used to — silently
     * dropped that time, because an all-day record with a reminder is exactly
     * that case.
     */
    fun label(occ: Occurrence, prefs: DisplayPrefs, reminderMark: String = ""): String =
        buildString {
            append(prefix(occ, prefs, reminderMark))
            append(occ.title)
            // Progress, then the owner. Both are short and both answer "what is
            // left of whose job" without opening anything, which is the whole
            // value of a wall. The assignee goes last so truncation eats it
            // before the title — a clipped owner is recoverable, a clipped
            // title is not.
            val progress = occ.taskProgress
            if (progress.isNotEmpty()) append(' ').append(progress)
            if (occ.taskAssigneeName.isNotEmpty()) {
                append(" · ").append(occ.taskAssigneeName)
            }
        }

    /** "HH:mm", locale-free: a wall clock, not a date. */
    fun clock(minute: Int): String {
        val h = (minute / 60).coerceIn(0, 23)
        val m = (minute % 60).coerceIn(0, 59)
        return (if (h < 10) "0$h" else "$h") + ":" + (if (m < 10) "0$m" else "$m")
    }
}
