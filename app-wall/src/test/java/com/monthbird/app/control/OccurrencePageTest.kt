package com.monthbird.app.control

import com.google.protobuf.Timestamp
import dcc.v0.DeviceCalendarCore
import dcc.v0.HubApi
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OccurrencePageTest {

    private val from = LocalDate.of(2026, 12, 1)
    private val to = LocalDate.of(2027, 1, 11)

    @Test
    fun parsesThePageContract() {
        val page = HubApi.OccurrencePage.newBuilder()
            .setRevision(42)
            .setAlgo(1)
            .setZone("Asia/Shanghai")
            .setFrom(day(2026, 12, 1))
            .setTo(day(2027, 1, 11))
            .addOccurrences(
                HubApi.Occurrence.newBuilder()
                    .setUid("local:abc")
                    .setTitle("Dinner")
                    .setDay(day(2026, 12, 10))
                    .setAllDay(false)
                    .setStart(instant(2026, 12, 10, 10))
                    .setEnd(instant(2026, 12, 10, 11))
                    .setZone("Asia/Shanghai")
                    .setFeed(103)
                    .setLocalId("abc")
                    .setLocalKind("event")
            )
            .build()

        val parsed = OccurrencePage.parse(page.toByteArray())
        assertNotNull(parsed)
        val p = parsed!!
        assertEquals(42L, p.revision)
        assertEquals(1, p.algo)
        assertEquals("Asia/Shanghai", p.zone)
        assertEquals(from, p.from)
        assertEquals(to, p.to)
        assertEquals(1, p.occurrences.size)
        val occ = p.occurrences.first()
        assertEquals("Dinner", occ.title)
        assertEquals("2026-12-10", occ.day.toString())
        assertEquals(103, occ.feedIndex)
        assertEquals("abc", occ.localId)
        assertNotNull(occ.startInstant)
    }

    @Test
    fun anAbsentInstantStaysAbsent() {
        // All-day rows carry no instants; parsing must not invent epoch zero.
        val page = HubApi.OccurrencePage.newBuilder()
            .setFrom(day(2026, 12, 1))
            .setTo(day(2026, 12, 31))
            .addOccurrences(
                HubApi.Occurrence.newBuilder()
                    .setTitle("Birthday")
                    .setDay(day(2026, 12, 10))
                    .setAllDay(true)
            )
            .build()

        val occ = OccurrencePage.parse(page.toByteArray())!!.occurrences.first()
        assertNull(occ.startInstant)
        assertNull(occ.endInstant)
    }

    @Test
    fun aTruncatedPageIsRejectedRatherThanGuessedAt() {
        // One schema, one encoding: a reader that fell back to another shape
        // would be the parallel definition this migration removed.
        val full = HubApi.OccurrencePage.newBuilder()
            .setRevision(7)
            .setZone("UTC")
            .addOccurrences(HubApi.Occurrence.newBuilder().setTitle("Dinner").setDay(day(2026, 12, 10)))
            .build()
            .toByteArray()
        assertNull(OccurrencePage.parse(full.copyOf(full.size / 2)))
    }

    @Test
    fun cacheEvictsOldestAndFindsTheNewestRevision() {
        val cache = OccurrencePageCache(maxPages = 2)
        val a = key(1)
        val b = key(2)
        val c = key(3)
        cache.put(a, emptyList())
        cache.put(b, emptyList())
        cache.put(c, emptyList())
        assertNull(cache.get(a))
        assertTrue(cache.get(c) != null)
        assertTrue(cache.getAny("wall", "UTC", from, to) != null)
    }

    private fun key(revision: Long) = OccurrencePageKey(
        wall = "wall",
        revision = revision,
        algo = 1,
        zone = "UTC",
        from = from,
        to = to,
    )

    private fun day(year: Int, month: Int, day: Int): DeviceCalendarCore.CalendarDate =
        DeviceCalendarCore.CalendarDate.newBuilder()
            .setYear(year).setMonth(month).setDay(day)
            .build()

    private fun instant(year: Int, month: Int, day: Int, hour: Int): Timestamp =
        Timestamp.newBuilder()
            .setSeconds(
                java.time.LocalDateTime.of(year, month, day, hour, 0)
                    .toEpochSecond(java.time.ZoneOffset.UTC)
            )
            .build()
}
