package com.monthbird.app.data

import com.monthbird.app.hub.model.LocalEvents

import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.model.LocalEventKind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

class LocalEventTest {

    private val zone = ZoneId.of("Europe/Berlin")

    private fun birthday(date: String = "1990-05-20") = LocalEvent(
        id = "b1",
        title = "Ada",
        kind = LocalEventKind.BIRTHDAY,
        date = LocalDate.parse(date),
        allDay = true,
        yearly = true,
    )

    @Test
    fun yearlyBirthdayAppearsInMatchingMonth() {
        val occurrences = LocalEvents.occurrencesFor(
            listOf(birthday()), YearMonth.of(2026, 5), zone,
        )
        assertEquals(1, occurrences.size)
        assertEquals(LocalDate.of(2026, 5, 20), occurrences[0].day)
        assertEquals("local:b1", occurrences[0].uid)
        assertEquals("birthday", occurrences[0].localKind)
    }

    @Test
    fun yearlyBirthdayDoesNotLeakIntoOtherMonths() {
        val occurrences = LocalEvents.occurrencesFor(
            listOf(birthday()), YearMonth.of(2026, 6), zone,
        )
        assertEquals(0, occurrences.size)
    }

    @Test
    fun leapDayFallsBackToFeb28InNonLeapYears() {
        val occurrences = LocalEvents.occurrencesFor(
            listOf(birthday("2000-02-29")), YearMonth.of(2026, 2), zone,
        )
        assertEquals(1, occurrences.size)
        assertEquals(LocalDate.of(2026, 2, 28), occurrences[0].day)
    }

    @Test
    fun timedEventUsesDisplayZone() {
        val event = LocalEvent(
            id = "e1",
            title = "Dinner",
            kind = LocalEventKind.EVENT,
            date = LocalDate.of(2026, 12, 24),
            allDay = false,
            startMinute = 18 * 60 + 30,
            durationMinutes = 90,
        )
        val occ = LocalEvents.occurrencesFor(
            listOf(event), YearMonth.of(2026, 12), zone,
        ).single()
        assertEquals(zone, occ.zone)
        assertEquals(18 * 60 + 30, occ.startInstant!!.atZone(zone).hour * 60 +
            occ.startInstant!!.atZone(zone).minute)
        assertEquals(90, java.time.Duration.between(occ.startInstant, occ.endInstant).toMinutes())
    }

    @Test
    fun countdownCountsFromToday() {
        val today = LocalDate.of(2026, 5, 15)
        val next = LocalEvents.nextCountdown(listOf(birthday()), today)
        assertEquals(5, next!!.days)
        assertEquals(LocalDate.of(2026, 5, 20), next.date)
    }

    @Test
    fun countdownIncludesTodayAndWrapsToNextYear() {
        assertEquals(0, LocalEvents.nextCountdown(listOf(birthday()), LocalDate.of(2026, 5, 20))!!.days)
        assertEquals(364, LocalEvents.nextCountdown(listOf(birthday()), LocalDate.of(2026, 5, 21))!!.days)
    }

    @Test
    fun invalidJsonIsRejectedNotCrashed() {
        assertNull(LocalEvent.listFromJson("{not json").firstOrNull())
        assertNull(LocalEvent.listFromJson("[]").firstOrNull())
    }

    @Test
    fun jsonRoundTripKeepsFields() {
        val original = birthday()
        val decoded = LocalEvent.listFromJson(LocalEvent.listToJson(listOf(original))).single()
        assertEquals(original.title, decoded.title)
        assertEquals(original.kind, decoded.kind)
        assertEquals(original.date, decoded.date)
        assertEquals(original.yearly, decoded.yearly)
    }
}
