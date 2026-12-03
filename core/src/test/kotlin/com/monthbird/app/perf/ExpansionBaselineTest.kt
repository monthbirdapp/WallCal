package com.monthbird.app.perf

import com.monthbird.app.ics.DtValue
import com.monthbird.app.ics.IcsEvent
import com.monthbird.app.ics.OccurrenceExpander
import com.monthbird.app.ics.Rrule
import com.monthbird.app.ics.RruleFreq
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Guards the performance floor in `docs/WallCal/PERF_BASELINE.md`.
 *
 * The data set matches the product baseline: 5000 unique events across
 * 11 months, ~1000 of them in the centre month, a mix of non-recurring,
 * all-day and daily/weekly/monthly/yearly series whose DTSTART is years in
 * the past. The point of the test is to catch a return to "scan from DTSTART
 * to the window" behaviour, which turns the low-end reference device into a
 * multi-second freeze.
 */
class ExpansionBaselineTest {

    private val zone: ZoneId = ZoneId.of("UTC")
    private val centreMonth = LocalDate.of(2026, 6, 1)
    private val windowStart = centreMonth.minusDays(10)
    private val windowEnd = centreMonth.plusMonths(1).plusDays(10)

    @Test
    fun expandsFiveThousandEventsIntoTheVisibleWindowWithinBudget() {
        val events = baselineEvents()

        // Warm up the JVM before timing.
        repeat(2) { OccurrenceExpander.expand(events, windowStart, windowEnd, zone) }

        var best = Long.MAX_VALUE
        var total = 0L
        var occurrences = 0
        repeat(8) {
            val started = System.nanoTime()
            val result = OccurrenceExpander.expand(events, windowStart, windowEnd, zone)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            best = minOf(best, elapsedMs)
            total += elapsedMs
            occurrences = result.size
            assertTrue(
                result.all { it.day >= windowStart && it.day < windowEnd },
                "expansion leaked occurrences outside the visible window",
            )
        }
        val avg = total / 8
        println(
            "baseline: ${events.size} events -> $occurrences occurrences, " +
                "avg=${avg}ms best=${best}ms",
        )
        assertTrue(occurrences > 1_000, "expected a dense window, got $occurrences")
        // Generous JVM ceiling; the reference device is checked separately.
        assertTrue(avg < 1_000, "expansion too slow: avg=${avg}ms for ${events.size} events")
    }

    @Test
    fun allocationPerWindowExpansionIsBounded() {
        val events = baselineEvents()
        val bean = java.lang.management.ManagementFactory.getThreadMXBean()
            as? com.sun.management.ThreadMXBean ?: return
        repeat(2) { OccurrenceExpander.expand(events, windowStart, windowEnd, zone) }
        val before = bean.currentThreadAllocatedBytes
        val result = OccurrenceExpander.expand(events, windowStart, windowEnd, zone)
        val allocated = bean.currentThreadAllocatedBytes - before
        println(
            "allocation: ${result.size} occurrences -> ${allocated / 1024} KB " +
                "(${allocated / result.size} B/occurrence)",
        )
        // A month flip may allocate the occurrence list once; it must stay in
        // the low-megabyte range, not tens of megabytes.
        assertTrue(allocated < 12L * 1024 * 1024, "expansion allocated ${allocated / 1024} KB")
    }

    @Test
    fun longRunningSeriesDoesNotScanFromItsStart() {
        // A daily series that began 50 years before the window. An unbounded
        // start-to-window scan would walk ~18k dates per event.
        val series = IcsEvent(
            uid = "ancient-daily",
            summary = "Daily",
            start = DtValue.AllDay(LocalDate.of(1976, 1, 1)),
            end = null,
            duration = null,
            rrule = Rrule(RruleFreq.DAILY, 1, null, null, null, emptyList()),
            exDates = emptyList(),
            isOverride = false,
        )
        val started = System.nanoTime()
        val result = OccurrenceExpander.expand(listOf(series), windowStart, windowEnd, zone)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        println("ancient daily series: ${result.size} occurrences in ${elapsedMs}ms")
        assertTrue(result.size >= 45, "expected one occurrence per day, got ${result.size}")
        assertTrue(elapsedMs < 100, "window clamp regressed: ${elapsedMs}ms")
    }

    @Test
    fun parsesABaselineSizedFeedOffTheUiPath() {
        val text = buildString {
            append("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//Monthbird//Perf//EN\r\n")
            for (i in 0 until 5_000) {
                append("BEGIN:VEVENT\r\n")
                append("UID:perf-$i\r\nSUMMARY:Event $i\r\n")
                when (i % 4) {
                    0 -> append("DTSTART;VALUE=DATE:20260601\r\n")
                    1 -> append("DTSTART:20260601T090000Z\r\nDTEND:20260601T100000Z\r\n")
                    2 -> append("DTSTART:20260601T090000Z\r\nRRULE:FREQ=WEEKLY;BYDAY=MO,WE\r\n")
                    else -> append("DTSTART:20200101T090000Z\r\nRRULE:FREQ=DAILY\r\n")
                }
                append("END:VEVENT\r\n")
            }
            append("END:VCALENDAR\r\n")
        }
        println("parse baseline: ${text.length / 1024} KB")
        repeat(2) { com.monthbird.app.ics.IcsParser.parse(text) }
        var best = Long.MAX_VALUE
        var parsed = 0
        repeat(5) {
            val started = System.nanoTime()
            val events = com.monthbird.app.ics.IcsParser.parse(text)
            best = minOf(best, (System.nanoTime() - started) / 1_000_000)
            parsed = events.size
        }
        println("parse baseline: $parsed events, best=${best}ms")
        assertTrue(parsed == 5_000, "expected 5000 events, got $parsed")
        // Off the UI path; the reference device gets a separate check.
        assertTrue(best < 3_000, "parse too slow: ${best}ms")
    }

    /**
     * 4800 one-off events spread over 11 months plus 200 recurring series,
     * matching the 1000-per-month / 5000-total baseline.
     */
    private fun baselineEvents(): List<IcsEvent> {
        val out = ArrayList<IcsEvent>(5000)
        val spanStart = centreMonth.minusMonths(5)

        // One-off events: all-day and timed, deterministic spread.
        for (i in 0 until 4_800) {
            val day = spanStart.plusDays((i * 37L) % 330)
            val allDay = i % 3 == 0
            out += if (allDay) {
                event("one-$i", day, null)
            } else {
                val start = day.atTime(9 + (i % 8), (i * 7) % 60)
                event("one-$i", null, start)
            }
        }

        // Recurring series starting years before the window.
        val recurringStart = LocalDate.of(2015, 1, 1)
        fun series(prefix: String, count: Int, freq: RruleFreq, allDay: Boolean) {
            repeat(count) { i ->
                val startDate = recurringStart.plusDays(i.toLong())
                val rrule = Rrule(freq, 1, null, null, null, emptyList())
                out += if (allDay) {
                    IcsEvent(
                        uid = "$prefix-$i",
                        summary = prefix,
                        start = DtValue.AllDay(startDate),
                        end = null,
                        duration = null,
                        rrule = rrule,
                        exDates = emptyList(),
                        isOverride = false,
                    )
                } else {
                    IcsEvent(
                        uid = "$prefix-$i",
                        summary = prefix,
                        start = DtValue.Zoned(startDate.atTime(18, 0).atZone(zone).toInstant(), zone),
                        end = null,
                        duration = null,
                        rrule = rrule,
                        exDates = emptyList(),
                        isOverride = false,
                    )
                }
            }
        }
        series("daily", 40, RruleFreq.DAILY, allDay = false)
        series("weekly", 50, RruleFreq.WEEKLY, allDay = true)
        series("monthly", 50, RruleFreq.MONTHLY, allDay = true)
        series("yearly", 60, RruleFreq.YEARLY, allDay = false)
        return out
    }

    private fun event(uid: String, allDayDate: LocalDate?, timedStart: LocalDateTime?): IcsEvent {
        val start: DtValue = if (allDayDate != null) {
            DtValue.AllDay(allDayDate)
        } else {
            DtValue.Zoned(timedStart!!.atZone(zone).toInstant(), zone)
        }
        return IcsEvent(
            uid = uid,
            summary = uid,
            start = start,
            end = null,
            duration = null,
            rrule = null,
            exDates = emptyList(),
            isOverride = false,
        )
    }
}
