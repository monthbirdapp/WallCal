package com.monthbird.app.ui

import com.monthbird.app.data.DisplayPrefs
import com.monthbird.app.ics.Occurrence
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters

/**
 * Builds the month grid's display snapshot from raw occurrences.
 *
 * This used to live inline in `CalendarScreen`'s composable, which meant the
 * only way to obtain a `MonthGridView.Model` was to be a Compose function —
 * fine while the wall was the only consumer, wrong as soon as `/render` needs
 * to produce the same frame offscreen. Two callers, one derivation: a preview
 * that grouped events differently from the wall would show a different grid
 * from the same data.
 *
 * Pure: no Android type, no coroutine, no I/O. Everything it needs is an
 * argument, so it is unit-testable without a device.
 */
object MonthModelBuilder {

    /**
     * @param month       the month to display
     * @param occurrences every occurrence the caller may see; occurrences from
     *                    other months are ignored here rather than filtered by
     *                    the caller, so both hosts agree on what a "month" means
     * @param selected    selected date, possibly in another month
     * @param today       today, in the display zone
     * @param firstDay    first column of the week (user setting)
     * @param showTitles  draw event titles (two-pane) or dot rows (single column)
     */
    fun build(
        month: YearMonth,
        occurrences: List<Occurrence>,
        selected: LocalDate,
        today: LocalDate,
        prefs: DisplayPrefs,
        fontScale: Float = 1f,
        uiScale: Float = 1f,
        showTitles: Boolean = true,
        /** "提醒"/"remind", prefixed to a reminder-only task's time. */
        remindMark: String = "",
    ): MonthGridView.Model {
        return assembleWithMarks(month, occurrences, selected, today, prefs, fontScale, uiScale, showTitles, remindMark, prefs.firstDayOfWeek)
    }

    /** localKind values that carry the §15.3 important-day mark. */
    val IMPORTANT_KINDS = setOf("birthday", "anniversary", "countdown")

    private fun assembleWithMarks(
        month: YearMonth,
        occurrences: List<Occurrence>,
        selected: LocalDate,
        today: LocalDate,
        prefs: DisplayPrefs,
        fontScale: Float,
        uiScale: Float,
        showTitles: Boolean,
        remindMark: String,
        firstDay: java.time.DayOfWeek,
    ): MonthGridView.Model {
        val firstOfMonth = month.atDay(1)
        val leading = (firstOfMonth.dayOfWeek.value - firstDay.value + 7) % 7

        // Group once per month. The grid draws at most three titles per day, so
        // formatting every occurrence in a 7000-occurrence month would allocate
        // thousands of strings that are never drawn.
        val dayIndex: Map<Int, List<Occurrence>> = occurrences
            .filter { YearMonth.from(it.day) == month }
            .groupBy { it.day.dayOfMonth }

        // §15.3 (v1.9): important days = birthday/anniversary (they recur,
        // so every year's date marks) + countdown (one-off; its occurrence
        // simply stops existing after the date, which IS the archive).
        val importantDays = dayIndex
            .filterValues { occs ->
                occs.any { it.localKind in IMPORTANT_KINDS }
            }.keys
        val counts: Map<Int, Int> = dayIndex.mapValues { (_, occs) -> occs.size }
        val dots: Map<Int, List<Int>> = dayIndex.mapValues { (_, occs) ->
            occs.take(3).map { it.feedIndex }
        }
        val events: Map<Int, List<MonthGridView.DayEvent>> = dayIndex.mapValues { (_, occs) ->
            occs.take(3).map {
                // The chip draws the time prefix in its own colour (DESIGN
                // §5), so the label is split at the prefix boundary: `time`
                // keeps the reminder mark ("09:00 提醒") so the distinction
                // survives the split.
                val prefix = OccurrenceText.prefix(it, prefs, remindMark)
                val label = OccurrenceText.label(it, prefs, remindMark)
                val time = prefix.trim()
                MonthGridView.DayEvent(
                    title = if (time.isEmpty()) label else label.drop(prefix.length),
                    feedIndex = it.feedIndex,
                    task = it.isTask,
                    time = time,
                    occKey = it.uid ?: it.localId ?: it.title,
                )
            }
        }
        return assemble(
            month = month,
            leading = leading,
            selected = selected,
            today = today,
            counts = counts,
            dots = dots,
            events = events,
            fontScale = fontScale,
            uiScale = uiScale,
            showTitles = showTitles,
            weekendCols = weekendCols(firstDay),
            importantDays = importantDays,
        )
    }

    /**
     * Columns (0..6) that hold Saturday and Sunday under [firstDay].
     *
     * The weekend tint is per-column (DESIGN §4), and which columns those are
     * depends on the user's first-day-of-week: Monday-start puts them at 5/6,
     * Sunday-start at 0/6. Derived here so every host agrees.
     */
    fun weekendCols(firstDay: java.time.DayOfWeek): Set<Int> = setOf(
        java.time.DayOfWeek.SATURDAY,
        java.time.DayOfWeek.SUNDAY,
    ).map { (it.value - firstDay.value + 7) % 7 }.toSet()

    /**
     * The cheap half: assembles a snapshot from per-day maps that are already
     * grouped.
     *
     * Exists so the Compose screen can keep its `remember` chain — grouping a
     * month is the expensive part, and a day tap must not redo it — while
     * still going through one definition of the snapshot. [build] is this plus
     * the grouping, for callers with no composition.
     */
    fun assemble(
        month: YearMonth,
        leading: Int,
        selected: LocalDate,
        today: LocalDate,
        counts: Map<Int, Int>,
        dots: Map<Int, List<Int>>,
        events: Map<Int, List<MonthGridView.DayEvent>>,
        fontScale: Float = 1f,
        uiScale: Float = 1f,
        showTitles: Boolean = true,
        weekendCols: Set<Int> = setOf(5, 6),
        importantDays: Set<Int> = emptySet(),
    ): MonthGridView.Model = MonthGridView.Model(
        month = month,
        leadingBlanks = leading,
        selectedDay = if (YearMonth.from(selected) == month) selected.dayOfMonth else -1,
        today = if (YearMonth.from(today) == month) today.dayOfMonth else null,
        dots = dots,
        events = events,
        counts = counts,
        fontScale = fontScale,
        uiScale = uiScale,
        showTitles = showTitles,
        weekendCols = weekendCols,
        importantDays = importantDays,
    )

    /**
     * Identity of everything a frame depends on that is *not* the panel size.
     *
     * The render route caches on this: two requests with the same key and the
     * same size must produce identical bytes. Built from the model's own
     * content rather than from a revision counter, so a selection change, a
     * month swipe or a settings change all invalidate the frame even when the
     * hub's data revision has not moved — which is the case for every purely
     * local interaction.
     *
     * **ASCII only.** This string travels as the `X-MB-Scene` response header,
     * and an HTTP header is a byte string that many stacks restrict to Latin-1 —
     * a Chinese event title went through this and came back as `??`. So event
     * titles are folded in by a stable hash rather than verbatim: the identity
     * still changes when a title changes, which is all a cache needs, and the
     * header stays portable.
     */
    fun contentKey(model: MonthGridView.Model): String = buildString {
        append(model.month).append('|')
        append(model.leadingBlanks).append('|')
        append(model.selectedDay).append('|')
        append(model.today).append('|')
        append(model.fontScale).append('|')
        append(model.uiScale).append('|')
        append(model.showTitles).append('|')
        // Titles are hashed, not appended: see the ASCII note above.
        append(titleDigest(model.events)).append('|')
        model.counts.toSortedMap().forEach { (day, n) ->
            append(day).append(':').append(n).append(',')
        }
        // Per-day feed indices only; the titles themselves are in the digest.
        model.events.toSortedMap().forEach { (day, list) ->
            append(day).append(':')
            list.forEach { append(it.feedIndex).append(';') }
        }
        model.dots.toSortedMap().forEach { (day, list) ->
            append(day).append(':').append(list.joinToString(".")).append(',')
        }
    }

    /**
     * Stable hex digest of every visible title, in draw order.
     *
     * A digest rather than the text: the result must be ASCII for the response
     * header, and it only needs to *differ* when the text differs. Uses the
     * platform digest, which is present on Android and on every JVM host.
     */
    private fun titleDigest(events: Map<Int, List<MonthGridView.DayEvent>>): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        events.toSortedMap().forEach { (day, list) ->
            md.update(day.toString().toByteArray(Charsets.UTF_8))
            list.forEach {
                md.update(it.title.toByteArray(Charsets.UTF_8))
                md.update(it.time.toByteArray(Charsets.UTF_8))
                md.update(it.feedIndex.toByte())
            }
        }
        return md.digest().take(8).joinToString("") { "%02x".format(it) }
    }

    /** First day of the week comes from [DisplayPrefs]; it is not a separate knob. */
    fun firstDay(prefs: DisplayPrefs): java.time.DayOfWeek = prefs.firstDayOfWeek

    /** Start of the displayed month, for callers that only hold a date. */
    fun monthOf(date: LocalDate): YearMonth = YearMonth.from(date)

}
