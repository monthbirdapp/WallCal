package com.monthbird.app.control

import org.json.JSONObject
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
        val json = JSONObject()
            .put("ok", true)
            .put("revision", 42)
            .put("algo", 1)
            .put("zone", "Asia/Shanghai")
            .put("from", from.toString())
            .put("to", to.toString())
            .put(
                "occurrences",
                org.json.JSONArray().put(
                    JSONObject()
                        .put("uid", "local:abc")
                        .put("title", "Dinner")
                        .put("day", "2026-12-10")
                        .put("all_day", false)
                        .put("start", "2026-12-10T10:00:00Z")
                        .put("end", "2026-12-10T11:00:00Z")
                        .put("zone", "Asia/Shanghai")
                        .put("feed", 103)
                        .put("local_id", "abc")
                        .put("local_kind", "event"),
                ),
            )
            .toString()

        val page = OccurrencePage.parse(json)
        assertNotNull(page)
        val parsed = page!!
        assertEquals(42L, parsed.revision)
        assertEquals(1, parsed.algo)
        assertEquals("Asia/Shanghai", parsed.zone)
        assertEquals(from, parsed.from)
        assertEquals(to, parsed.to)
        assertEquals(1, parsed.occurrences.size)
        val occ = parsed.occurrences.first()
        assertEquals("Dinner", occ.title)
        assertEquals("2026-12-10", occ.day.toString())
        assertEquals(103, occ.feedIndex)
        assertEquals("abc", occ.localId)
        assertNotNull(occ.startInstant)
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
}
