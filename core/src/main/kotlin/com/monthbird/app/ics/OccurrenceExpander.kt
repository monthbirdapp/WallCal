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
    /** "event" | "birthday" | "anniversary" for local entries; null for ICS. */
    val localKind: String? = null,
)

object OccurrenceExpander {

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
    ): List<Occurrence> {
        val out = mutableListOf<Occurrence>()
        for (event in events) {
            if (event.isOverride) continue // v1: overrides are not merged; masters only
            runCatching { expandEvent(event, windowStart, windowEndExclusive, displayZone, out) }
        }
        return out
    }

    private fun expandEvent(
        event: IcsEvent,
        windowStart: LocalDate,
        windowEndExclusive: LocalDate,
        displayZone: ZoneId,
        out: MutableList<Occurrence>,
    ) {
        if (event.start is DtValue.AllDay) {
            expandAllDay(event, windowStart, windowEndExclusive, out)
        } else {
            expandTimed(event, windowStart, windowEndExclusive, displayZone, out)
        }
    }

    // ---------------------------------------------------------------- all-day

    private fun expandAllDay(
        event: IcsEvent,
        windowStart: LocalDate,
        windowEndExclusive: LocalDate,
        out: MutableList<Occurrence>,
    ) {
        val startDate = (event.start as DtValue.AllDay).date
        val spanDays = allDaySpanDays(event, startDate)
        val seriesDates = if (event.rrule == null) {
            listOf(startDate)
        } else {
            dateSeries(startDate, event.rrule, event.exDates, windowEndExclusive)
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
        hardStop: LocalDate,
    ): List<LocalDate> {
        if (rrule.freq == RruleFreq.UNSUPPORTED) return listOf(startDate)
        val exSet = exDates.filterIsInstance<DtValue.AllDay>().map { it.date }.toSet()
        val out = mutableListOf<LocalDate>()
        var generated = 0
        val cap = rrule.count ?: Int.MAX_VALUE
        val maxScan = hardStop.plusYears(1)

        when (rrule.freq) {
            RruleFreq.DAILY -> {
                var d = startDate
                while (d < maxScan && generated < cap) {
                    if (!excluded(d, exSet, rrule)) {
                        out.add(d); generated++
                    }
                    d = d.plusDays(rrule.interval.toLong())
                }
            }
            RruleFreq.WEEKLY -> {
                val wanted = rrule.byDay.ifEmpty { listOf(Weekday.fromJava(startDate.dayOfWeek)) }
                var d = startDate
                val anchorWeek = startOfWeek(startDate)
                while (d < maxScan && generated < cap) {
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
                var ym = YearMonth.from(startDate)
                val maxMonths = maxScan.year * 12 + maxScan.monthValue
                while (ym.year * 12 + ym.monthValue <= maxMonths && generated < cap) {
                    val len = ym.lengthOfMonth()
                    if (startDate.dayOfMonth <= len) {
                        val d = ym.atDay(startDate.dayOfMonth)
                        if (d >= startDate && !excluded(d, exSet, rrule)) {
                            out.add(d); generated++
                        }
                    }
                    ym = ym.plusMonths(rrule.interval.toLong())
                }
            }
            RruleFreq.YEARLY -> {
                var year = startDate.year
                while (year <= maxScan.year && generated < cap) {
                    val d = runCatching { LocalDate.of(year, startDate.month, startDate.dayOfMonth) }.getOrNull()
                    if (d != null && d >= startDate && !excluded(d, exSet, rrule)) {
                        out.add(d); generated++
                    }
                    year += rrule.interval
                }
            }
            RruleFreq.UNSUPPORTED -> return listOf(startDate)
        }
        if (out.isEmpty()) out.add(startDate)
        return out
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

        val instants: List<Instant> = if (event.rrule == null) {
            listOf(baseStart)
        } else {
            timedSeries(anchorLocal, zone, event.rrule, event.exDates, windowEndExclusive)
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
        hardStop: LocalDate,
    ): List<Instant> {
        if (rrule.freq == RruleFreq.UNSUPPORTED) return listOf(TimeResolver.toInstant(zone, anchorLocal) ?: return emptyList())
        val exInstants = exDates.filterIsInstance<DtValue.Utc>().map { it.instant }.toSet()
        val exLocalDates = exDates.filterIsInstance<DtValue.AllDay>().map { it.date }.toSet()
        val out = mutableListOf<Instant>()
        var generated = 0
        val cap = rrule.count ?: Int.MAX_VALUE
        val maxScan = hardStop.plusYears(1)

        fun emit(local: LocalDateTime): Boolean {
            if (local.toLocalDate() > maxScan) return false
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
                var i = 0L
                while (generated < cap) {
                    if (!emit(anchorLocal.plusDays(i * rrule.interval))) break
                    i++
                }
            }
            RruleFreq.WEEKLY -> {
                val wanted = rrule.byDay.ifEmpty { listOf(Weekday.fromJava(anchorLocal.dayOfWeek)) }
                val anchorWeek = startOfWeek(anchorLocal.toLocalDate())
                var d = anchorLocal.toLocalDate()
                while (generated < cap && d < maxScan) {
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
                var i = 0L
                while (generated < cap) {
                    val ym = YearMonth.from(anchorLocal).plusMonths(i * rrule.interval)
                    if (anchorLocal.dayOfMonth <= ym.lengthOfMonth()) {
                        val local = ym.atDay(anchorLocal.dayOfMonth).atTime(anchorLocal.toLocalTime())
                        if (local.toLocalDate() > maxScan) break
                        if (!emit(local)) break
                    }
                    i++
                }
            }
            RruleFreq.YEARLY -> {
                var i = 0L
                while (generated < cap) {
                    val local = runCatching {
                        anchorLocal.plusYears(i * rrule.interval)
                    }.getOrNull() ?: break
                    if (local.toLocalDate() > maxScan) break
                    if (!emit(local)) break
                }
                i++
            }
            RruleFreq.UNSUPPORTED -> {}
        }
        if (out.isEmpty()) {
            TimeResolver.toInstant(zone, anchorLocal)?.let { out.add(it) }
        }
        return out
    }
}
