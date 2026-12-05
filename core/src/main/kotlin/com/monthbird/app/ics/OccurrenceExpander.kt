package com.monthbird.app.ics

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * A single occurrence projected onto a display day. Timed events spanning
 * midnight produce one occurrence per occupied day (display belongs to the
 * start day, occupancy covers every day it touches — spec chapter 02).
 */
data class Occurrence(
    val uid: String,
    val title: String,
    val day: LocalDate,
    val allDay: Boolean,
    val startInstant: Instant?,
    val endInstant: Instant?,
    /** Event zone for timed events (null for all-day / floating). */
    val zone: ZoneId?,
    val description: String = "",
    val location: String = "",
    /** Reminder lead times in minutes before startInstant (multiple VALARMs); empty = none. */
    val reminderMinutes: List<Int> = emptyList(),
    /** Subscription source index (dot color); set by the repository, not the parser. */
    val feedIndex: Int = 0,
    /** Set when this occurrence comes from the local store rather than ICS. */
    val localId: String? = null,
    /**
     * "event" | "birthday" | "anniversary" for local entries; "task" for a
     * scheduled checklist; null for ICS.
     */
    val localKind: String? = null,
    /**
     * For a task with a reminder but no slot: minutes since midnight to ping.
     *
     * Carried as data rather than baked into the title so each surface can say
     * it in its own language and its own length — a month cell has room for
     * "09:00", an agenda row has room for "09:00 提醒", and neither has to parse
     * a string to find out whether the time means "start" or "remind".
     */
    val taskRemindMinute: Int? = null,
    /** Ticked lines of a task, for a "3/5" badge; -1 when not a task. */
    val taskDoneCount: Int = -1,
    /** Total lines of a task, for the badge; -1 when not a task. */
    val taskTotal: Int = -1,
    /**
     * Who the task belongs to, resolved to a display name by the host.
     *
     * Empty unless a host filled it in. Deliberately not derived here: `:core`
     * holds the fingerprint and has no directory to look it up in, and inventing
     * a name in the shared layer would put a display format where every host
     * would have to agree on it. Purely for display — nothing branches on it.
     */
    val taskAssigneeName: String = "",
) {
    /** True for a scheduled checklist drawn on the calendar. */
    val isTask: Boolean get() = localKind == OccurrenceTask.KIND

    /** "3/5" for a task badge; empty for anything else. */
    val taskProgress: String
        get() = if (isTask && taskTotal > 0) "$taskDoneCount/$taskTotal" else ""
}

/**
 * The `localKind` marker for a scheduled checklist.
 *
 * Defined here, next to the field it belongs to, rather than in the checklist
 * package: `:core`'s occurrence type is what consumers switch on, and importing
 * the checklist package to ask "is this a task?" would pull the whole model into
 * a renderer that only wanted to draw a block.
 */
object OccurrenceTask {
    const val KIND = "task"
}

object OccurrenceExpander {

    /**
     * Bump when expansion semantics change. Expanded pages are cached by
     * (revision, zone, algorithm version), so a version change invalidates
     * every network cache.
     */
    const val VERSION = 1

    /**
     * Expands [events] into occurrences shown on days in [windowStart, windowEndExclusive),
     * projected into [displayZone]. Recurring series are expanded in their own zone,
     * then projected (spec chapter 02). Unsupported RRULE parts degrade to a single
     * occurrence rather than dropping the event.
     */
    fun expand(
        events: List<IcsEvent>,
        windowStart: LocalDate,
        windowEndExclusive: LocalDate,
        displayZone: ZoneId,
        feedIndex: Int = 0,
    ): List<Occurrence> {
        val out = mutableListOf<Occurrence>()
        for (event in events) {
            if (event.isOverride) continue // v1: overrides are not merged; masters only
            runCatching {
                expandEvent(event, windowStart, windowEndExclusive, displayZone, feedIndex, out)
            }
        }
        return out
    }

    private fun expandEvent(
        event: IcsEvent,
        windowStart: LocalDate,
        windowEndExclusive: LocalDate,
        displayZone: ZoneId,
        feedIndex: Int,
        out: MutableList<Occurrence>,
    ) {
        if (event.start is DtValue.AllDay) {
            expandAllDay(event, windowStart, windowEndExclusive, feedIndex, out)
        } else {
            expandTimed(event, windowStart, windowEndExclusive, displayZone, feedIndex, out)
        }
    }

    // ---------------------------------------------------------------- all-day

    private fun expandAllDay(
        event: IcsEvent,
        windowStart: LocalDate,
        windowEndExclusive: LocalDate,
        feedIndex: Int,
        out: MutableList<Occurrence>,
    ) {
        val startDate = (event.start as DtValue.AllDay).date
        val spanDays = allDaySpanDays(event, startDate)
        // A spanning event that starts before the window can still occupy its
        // first days, so the scan may begin up to spanDays-1 earlier.
        val scanStart = windowStart.minusDays((spanDays - 1).toLong())
        val seriesDates = if (event.rrule == null) {
            listOf(startDate)
        } else {
            dateSeries(startDate, event.rrule, event.exDates, scanStart, windowEndExclusive)
        }
        for (d in seriesDates) {
            var day = d
            repeat(spanDays) {
                if (day >= windowStart && day < windowEndExclusive) {
                    out.add(
                        Occurrence(
                            uid = event.uid, title = event.summary, day = day,
                            allDay = true, startInstant = null, endInstant = null, zone = null,
                            description = event.description, location = event.location,
                            reminderMinutes = emptyList(), // all-day v1: no timed anchor to remind on
                            feedIndex = feedIndex,
                        )
                    )
                }
                day = day.plusDays(1)
            }
        }
    }

    /** Exclusive end as a day count (1 for a single day, 3 for Dec 30..Jan 2). */
    private fun allDaySpanDays(event: IcsEvent, startDate: LocalDate): Int {
        val end = event.end
        val endDate: LocalDate = when {
            end is DtValue.AllDay -> end.date
            end != null -> startDate.plusDays(1) // mixed forms are ill-formed; keep 1 day
            event.duration != null -> startDate.plusDays(
                (event.duration.toHours() / 24).coerceAtLeast(1)
            )
            else -> startDate.plusDays(1)
        }
        val n = ChronoUnit.DAYS.between(startDate, endDate)
        return if (n < 1) 1 else n.toInt()
    }

    private fun dateSeries(
        startDate: LocalDate,
        rrule: Rrule,
        exDates: List<DtValue>,
        scanStart: LocalDate,
        windowEndExclusive: LocalDate,
    ): List<LocalDate> {
        if (rrule.freq == RruleFreq.UNSUPPORTED) return listOf(startDate)
        val exSet = exDates.filterIsInstance<DtValue.AllDay>().map { it.date }.toSet()
        val out = mutableListOf<LocalDate>()
        var generated = 0
        val cap = rrule.count ?: Int.MAX_VALUE
        // COUNT is defined from DTSTART, so a COUNT-limited series must still
        // be walked from its start. Unbounded series jump straight to the
        // window: this is the difference between 5000 events in milliseconds
        // and a multi-second freeze on the reference device.
        val countLimited = rrule.count != null

        when (rrule.freq) {
            RruleFreq.DAILY -> {
                var d = if (countLimited) startDate else firstDailyAtOrAfter(startDate, rrule.interval, scanStart)
                while (d < windowEndExclusive && generated < cap) {
                    if (!excluded(d, exSet, rrule)) {
                        out.add(d); generated++
                    }
                    d = d.plusDays(rrule.interval.toLong())
                }
            }
            RruleFreq.WEEKLY -> {
                val wanted = rrule.byDay.ifEmpty { listOf(Weekday.fromJava(startDate.dayOfWeek)) }
                val anchorWeek = startOfWeek(startDate)
                var d = if (countLimited) {
                    startDate
                } else {
                    maxOf(startDate, scanStart)
                }
                while (d < windowEndExclusive && generated < cap) {
                    val weekIndex = ChronoUnit.WEEKS.between(anchorWeek, startOfWeek(d))
                    if (wanted.contains(Weekday.fromJava(d.dayOfWeek)) &&
                        weekIndex % rrule.interval == 0L
                    ) {
                        if (!excluded(d, exSet, rrule)) {
                            out.add(d); generated++
                        }
                    }
                    d = d.plusDays(1)
                }
            }
            RruleFreq.MONTHLY -> {
                var i = if (countLimited) 0L else ceilSteps(
                    monthsBetween(YearMonth.from(startDate), YearMonth.from(scanStart)),
                    rrule.interval,
                )
                while (generated < cap) {
                    val ym = YearMonth.from(startDate).plusMonths(i * rrule.interval)
                    if (ym.atDay(1) >= windowEndExclusive) break
                    val len = ym.lengthOfMonth()
                    if (startDate.dayOfMonth <= len) {
                        val d = ym.atDay(startDate.dayOfMonth)
                        if (d >= startDate && !excluded(d, exSet, rrule)) {
                            out.add(d); generated++
                        }
                    }
                    i++
                }
            }
            RruleFreq.YEARLY -> {
                var i = if (countLimited) 0L else ceilSteps(
                    (scanStart.year - startDate.year).toLong(),
                    rrule.interval,
                )
                while (generated < cap) {
                    val year = startDate.year + (i * rrule.interval).toInt()
                    if (year >= windowEndExclusive.year + 1) break
                    val d = runCatching { LocalDate.of(year, startDate.month, startDate.dayOfMonth) }.getOrNull()
                    if (d != null && d >= startDate && !excluded(d, exSet, rrule)) {
                        out.add(d); generated++
                    }
                    i++
                }
            }
            RruleFreq.UNSUPPORTED -> return listOf(startDate)
        }
        if (out.isEmpty() && startDate >= scanStart && startDate < windowEndExclusive) out.add(startDate)
        return out
    }

    /** First multiple of [interval] days from [start] that is >= [target]. */
    private fun firstDailyAtOrAfter(start: LocalDate, interval: Int, target: LocalDate): LocalDate {
        if (start >= target) return start
        val days = ChronoUnit.DAYS.between(start, target)
        val steps = days / interval
        var d = start.plusDays(steps * interval)
        while (d < target) d = d.plusDays(interval.toLong())
        return d
    }

    private fun monthsBetween(from: YearMonth, to: YearMonth): Long =
        (to.year.toLong() * 12 + to.monthValue) - (from.year.toLong() * 12 + from.monthValue)

    /** First multiple of [interval] that is >= [value]; never negative. */
    private fun ceilSteps(value: Long, interval: Int): Long {
        if (value <= 0L) return 0L
        return (value + interval - 1L) / interval
    }

    private fun excluded(date: LocalDate, exSet: Set<LocalDate>, rrule: Rrule): Boolean {
        if (date in exSet) return true
        val untilDate = rrule.untilDate
        if (untilDate != null && date > untilDate) return true
        val untilInstant = rrule.untilInstant
        if (untilInstant != null) {
            // All-day occurrences are compared at local midnight under the system default zone.
            val startOfDay = date.atStartOfDay(ZoneId.systemDefault()).toInstant()
            if (startOfDay > untilInstant) return true
        }
        return false
    }

    private fun startOfWeek(d: LocalDate): LocalDate = d.minusDays((d.dayOfWeek.value - 1).toLong()) // Monday

    // ------------------------------------------------------------------ timed

    private fun expandTimed(
        event: IcsEvent,
        windowStart: LocalDate,
        windowEndExclusive: LocalDate,
        displayZone: ZoneId,
        feedIndex: Int,
        out: MutableList<Occurrence>,
    ) {
        val zone: ZoneId
        val anchorLocal: LocalDateTime
        val baseStart: Instant
        when (val s = event.start) {
            is DtValue.Utc -> {
                zone = ZoneId.of("UTC")
                baseStart = s.instant
                anchorLocal = LocalDateTime.ofInstant(s.instant, zone)
            }
            is DtValue.Zoned -> {
                zone = s.zone
                baseStart = s.instant
                anchorLocal = LocalDateTime.ofInstant(s.instant, zone)
            }
            is DtValue.Floating -> {
                zone = displayZone
                baseStart = TimeResolver.toInstant(displayZone, s.local) ?: return
                anchorLocal = s.local
            }
            is DtValue.AllDay -> return
        }

        val baseEnd: Instant = when {
            event.end is DtValue.Utc -> (event.end as DtValue.Utc).instant
            event.end is DtValue.Zoned -> (event.end as DtValue.Zoned).instant
            event.end is DtValue.Floating ->
                TimeResolver.toInstant(zone, (event.end as DtValue.Floating).local) ?: baseStart
            event.end is DtValue.AllDay ->
                (event.end as DtValue.AllDay).date.atStartOfDay(displayZone).toInstant()
            event.duration != null -> baseStart.plus(event.duration)
            else -> baseStart
        }
        val duration = Duration.between(baseStart, baseEnd).coerceAtLeast(Duration.ZERO)
        // An event that starts before the window can still occupy its first
        // days; scan from far enough back to cover the duration.
        val scanStart = windowStart.minusDays(duration.toDays() + 1)

        val instants: List<Instant> = if (event.rrule == null) {
            listOf(baseStart)
        } else {
            timedSeries(anchorLocal, zone, event.rrule, event.exDates, scanStart, windowEndExclusive)
        }

        for (start in instants) {
            val end = start.plus(duration)
            val startDay = start.atZone(displayZone).toLocalDate()
            val lastDay = if (duration.isZero) startDay else end.minusNanos(1).atZone(displayZone).toLocalDate()
            var day = startDay
            while (!day.isAfter(lastDay)) {
                if (day >= windowStart && day < windowEndExclusive) {
                    out.add(
                        Occurrence(
                            uid = event.uid, title = event.summary, day = day,
                            allDay = false, startInstant = start, endInstant = end, zone = zone,
                            description = event.description, location = event.location,
                            reminderMinutes = event.reminderMinutes,
                            feedIndex = feedIndex,
                        )
                    )
                }
                day = day.plusDays(1)
            }
        }
    }

    private fun timedSeries(
        anchorLocal: LocalDateTime,
        zone: ZoneId,
        rrule: Rrule,
        exDates: List<DtValue>,
        scanStart: LocalDate,
        windowEndExclusive: LocalDate,
    ): List<Instant> {
        if (rrule.freq == RruleFreq.UNSUPPORTED) return listOf(TimeResolver.toInstant(zone, anchorLocal) ?: return emptyList())
        val exInstants = exDates.filterIsInstance<DtValue.Utc>().map { it.instant }.toSet()
        val exLocalDates = exDates.filterIsInstance<DtValue.AllDay>().map { it.date }.toSet()
        val out = mutableListOf<Instant>()
        var generated = 0
        val cap = rrule.count ?: Int.MAX_VALUE
        val countLimited = rrule.count != null
        val anchorDate = anchorLocal.toLocalDate()

        fun emit(local: LocalDateTime): Boolean {
            if (local.toLocalDate() >= windowEndExclusive) return false
            if (rrule.untilDate != null && local.toLocalDate() > rrule.untilDate) return false
            val instant = TimeResolver.toInstant(zone, local) ?: return true // SKIP policy: no occurrence, still counts
            if (rrule.untilInstant != null && instant > rrule.untilInstant) return false
            if (instant in exInstants || local.toLocalDate() in exLocalDates) return true
            out.add(instant)
            generated++
            return generated < cap
        }

        when (rrule.freq) {
            RruleFreq.DAILY -> {
                var i = if (countLimited) 0L else {
                    val days = ChronoUnit.DAYS.between(anchorDate, scanStart)
                    if (days <= 0) 0L else ceilSteps(days, rrule.interval)
                }
                while (generated < cap) {
                    if (!emit(anchorLocal.plusDays(i * rrule.interval))) break
                    i++
                }
            }
            RruleFreq.WEEKLY -> {
                val wanted = rrule.byDay.ifEmpty { listOf(Weekday.fromJava(anchorLocal.dayOfWeek)) }
                val anchorWeek = startOfWeek(anchorDate)
                var d = if (countLimited) anchorDate else maxOf(anchorDate, scanStart)
                while (generated < cap && d < windowEndExclusive) {
                    val weekIndex = ChronoUnit.WEEKS.between(anchorWeek, startOfWeek(d))
                    if (wanted.contains(Weekday.fromJava(d.dayOfWeek)) &&
                        weekIndex % rrule.interval == 0L
                    ) {
                        if (!emit(d.atTime(anchorLocal.toLocalTime()))) break
                    }
                    d = d.plusDays(1)
                }
            }
            RruleFreq.MONTHLY -> {
                var i = if (countLimited) 0L else ceilSteps(
                    monthsBetween(YearMonth.from(anchorLocal), YearMonth.from(scanStart)),
                    rrule.interval,
                )
                while (generated < cap) {
                    val ym = YearMonth.from(anchorLocal).plusMonths(i * rrule.interval)
                    if (ym.atDay(1) >= windowEndExclusive) break
                    if (anchorLocal.dayOfMonth <= ym.lengthOfMonth()) {
                        val local = ym.atDay(anchorLocal.dayOfMonth).atTime(anchorLocal.toLocalTime())
                        if (!emit(local)) break
                    }
                    i++
                }
            }
            RruleFreq.YEARLY -> {
                var i = if (countLimited) 0L else ceilSteps(
                    (scanStart.year - anchorLocal.year).toLong(),
                    rrule.interval,
                )
                while (generated < cap) {
                    val year = anchorLocal.year + (i * rrule.interval).toInt()
                    if (year >= windowEndExclusive.year + 1) break
                    val local = runCatching { anchorLocal.plusYears(i * rrule.interval) }.getOrNull() ?: break
                    if (!emit(local)) break
                    i++
                }
            }
            RruleFreq.UNSUPPORTED -> {}
        }
        if (out.isEmpty()) {
            TimeResolver.toInstant(zone, anchorLocal)?.let { out.add(it) }
        }
        return out
    }
}
