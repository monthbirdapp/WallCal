package io.github.monthbirdapp.monthbird

import io.github.monthbirdapp.monthbird.ics.DtValue
import io.github.monthbirdapp.monthbird.ics.IcsEvent
import io.github.monthbirdapp.monthbird.ics.IcsParser
import io.github.monthbirdapp.monthbird.ics.Occurrence
import io.github.monthbirdapp.monthbird.ics.OccurrenceExpander
import io.github.monthbirdapp.monthbird.ics.RruleFreq
import io.github.monthbirdapp.monthbird.ics.parseIcsDuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId

class IcsParserTest {

    @Test
    fun parsesSimpleZonedEvent() {
        val ics = """
            BEGIN:VCALENDAR
            BEGIN:VEVENT
            UID:a@x
            DTSTART;TZID=America/New_York:20260615T090000
            DTEND;TZID=America/New_York:20260615T100000
            SUMMARY:Standup
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()
        val events = IcsParser.parse(ics)
        assertEquals(1, events.size)
        val e = events[0]
        assertEquals("Standup", e.summary)
        val start = e.start as DtValue.Zoned
        assertEquals("2026-06-15T13:00:00Z", start.instant.toString())
        assertEquals(ZoneId.of("America/New_York"), start.zone)
    }

    @Test
    fun unfoldsFoldedLines() {
        val ics = listOf(
            "BEGIN:VEVENT",
            "UID:b@x",
            "DTSTART:20260701T000000Z",
            "SUMMARY:Very long summary that\r\n  was folded across two lines",
            "END:VEVENT",
        ).joinToString("\r\n")
        val events = IcsParser.parse(ics)
        assertEquals(1, events.size)
        assertEquals("Very long summary that was folded across two lines", events[0].summary)
    }

    @Test
    fun malformedEventsAreSkippedNotFatal() {
        val ics = """
            BEGIN:VEVENT
            UID:broken@x
            SUMMARY:no start time
            END:VEVENT
            BEGIN:VEVENT
            UID:good@x
            DTSTART:20260701T000000Z
            SUMMARY:Good
            END:VEVENT
            BEGIN:GARBAGE
            not:a property
            END:GARBAGE
            this line has no colon
        """.trimIndent()
        val events = IcsParser.parse(ics)
        assertEquals(1, events.size)
        assertEquals("Good", events[0].summary)
    }

    @Test
    fun cancelledEventsAreDropped() {
        val ics = """
            BEGIN:VEVENT
            UID:c@x
            DTSTART:20260701T000000Z
            STATUS:CANCELLED
            SUMMARY:Gone
            END:VEVENT
        """.trimIndent()
        assertTrue(IcsParser.parse(ics).isEmpty())
    }

    @Test
    fun parsesAllDayAndUtcForms() {
        val ics = """
            BEGIN:VEVENT
            UID:d@x
            DTSTART;VALUE=DATE:20261230
            DTEND;VALUE=DATE:20270102
            SUMMARY:Holiday trip
            END:VEVENT
        """.trimIndent()
        val e = IcsParser.parse(ics)[0]
        assertEquals(LocalDate.of(2026, 12, 30), (e.start as DtValue.AllDay).date)
        assertEquals(LocalDate.of(2027, 1, 2), (e.end as DtValue.AllDay).date)
    }

    @Test
    fun badTimestampsYieldNullNotCrash() {
        assertNull(IcsParser.parseDt(IcsParser.Prop("DTSTART", emptyMap(), "not-a-date")))
        assertNull(IcsParser.parseDt(IcsParser.Prop("DTSTART", mapOf("TZID" to "Bogus/Zone"), "20260101T000000")))
        assertNull(parseIcsDuration("P1M")) // months unsupported by design
        assertEquals(Duration.ofHours(1).plusMinutes(30), parseIcsDuration("PT1H30M"))
        assertEquals(Duration.ofDays(7), parseIcsDuration("P1W"))
    }

    @Test
    fun rruleUnsupportedFreqDegrades() {
        val r = IcsParser.parseRrule("FREQ=MONTHLY;BYDAY=2TU;INTERVAL=2")
        assertEquals(RruleFreq.UNSUPPORTED, r.freq) // prefixed ordinal BYDAY unsupported
        assertEquals(2, r.interval)
    }

    @Test
    fun multiDayAllDayCoversEachOccupiedDay() {
        val e = IcsParser.parse(
            """
            BEGIN:VEVENT
            UID:e@x
            DTSTART;VALUE=DATE:20261230
            DTEND;VALUE=DATE:20270102
            SUMMARY:Holiday trip
            END:VEVENT
        """.trimIndent()
        )[0]
        val occ = OccurrenceExpander.expand(
            e.let(::listOf),
            LocalDate.of(2026, 12, 1), LocalDate.of(2027, 2, 1),
            ZoneId.of("Asia/Shanghai"),
        )
        assertEquals(listOf("2026-12-30", "2026-12-31", "2027-01-01"), occ.map { it.day.toString() })
        assertTrue(occ.all { it.allDay })
    }

    @Test
    fun recurringTimedEventSurvivesDstGapViaShiftForward() {
        // Daily 02:30 in New York around the 2026 spring gap: 03-08 02:30 does not
        // exist; SHIFT_FORWARD keeps one occurrence at 07:30Z (03:30 local).
        val e = IcsParser.parse(
            """
            BEGIN:VEVENT
            UID:f@x
            DTSTART;TZID=America/New_York:20260307T023000
            DURATION:PT30M
            RRULE:FREQ=DAILY;COUNT=3
            SUMMARY:Early alarm
            END:VEVENT
        """.trimIndent()
        )[0]
        val occ = OccurrenceExpander.expand(
            listOf<IcsEvent>(e),
            LocalDate.of(2026, 3, 1), LocalDate.of(2026, 4, 1),
            ZoneId.of("America/New_York"),
        )
        assertEquals(3, occ.size)
        assertEquals("2026-03-08T07:30:00Z", occ[1].startInstant.toString())
    }

    @Test
    fun exDateRemovesASeriesMember() {
        val e = IcsParser.parse(
            """
            BEGIN:VEVENT
            UID:g@x
            DTSTART;VALUE=DATE:20260303
            RRULE:FREQ=WEEKLY;COUNT=4;BYDAY=TU
            EXDATE;VALUE=DATE:20260310
            SUMMARY:Class
            END:VEVENT
        """.trimIndent()
        )[0]
        val occ = OccurrenceExpander.expand(
            listOf(e),
            LocalDate.of(2026, 3, 1), LocalDate.of(2026, 4, 30),
            ZoneId.of("UTC"),
        )
        // EXDATE drops 03-10; COUNT keeps bounding emitted occurrences at 4.
        assertEquals(listOf("2026-03-03", "2026-03-17", "2026-03-24", "2026-03-31"), occ.map { it.day.toString() })
    }

    @Test
    fun overrideInstancesAreSkippedInV1() {
        val e = IcsParser.parse(
            """
            BEGIN:VEVENT
            UID:h@x
            DTSTART:20260701T000000Z
            RECURRENCE-ID:20260701T000000Z
            SUMMARY:Moved instance
            END:VEVENT
        """.trimIndent()
        )[0]
        assertTrue(e.isOverride)
        val occ: List<Occurrence> = OccurrenceExpander.expand(
            listOf(e), LocalDate.of(2026, 7, 1), LocalDate.of(2026, 7, 31), ZoneId.of("UTC"),
        )
        assertTrue(occ.isEmpty())
    }
}
