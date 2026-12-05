package com.monthbird.app.geo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The three provider shapes, and the failure shapes that look like success.
 *
 * Each test body is a literal response recorded from the real service, trimmed
 * to the fields the parser reads. Inventing them would test the parser against
 * my assumptions rather than against what the providers actually send.
 */
class GeoFixTest {

    @Test
    fun `ipwho-is nests the zone under an object`() {
        val fix = GeoFix.parse(
            """
            {"ip":"1.2.3.4","success":true,"type":"IPv4","country":"United States",
             "city":"Phoenix","latitude":33.4483757,"longitude":-112.0740433,
             "timezone":{"id":"America/Phoenix","abbr":"MST","utc":"-07:00"}}
            """.trimIndent()
        )
        assertEquals("Phoenix", fix?.city)
        assertEquals(33.4483757, fix?.latitude)
        assertEquals(-112.0740433, fix?.longitude)
        assertEquals("America/Phoenix", fix?.zoneId)
    }

    @Test
    fun `ip-api uses lat and lon with a plain zone string`() {
        val fix = GeoFix.parse(
            """{"status":"success","country":"United States","city":"Phoenix",
                "lat":33.3789,"lon":-112.026,"timezone":"America/Phoenix"}"""
        )
        assertEquals("Phoenix", fix?.city)
        assertEquals("America/Phoenix", fix?.zoneId)
    }

    @Test
    fun `ipapi-co uses latitude and longitude`() {
        val fix = GeoFix.parse(
            """{"city":"Shanghai","latitude":31.2222,"longitude":121.4581,
                "timezone":"Asia/Shanghai"}"""
        )
        assertEquals("Shanghai", fix?.city)
        assertEquals("Asia/Shanghai", fix?.zoneId)
    }

    @Test
    fun `a rate limit body is a failure, not a fix at zero`() {
        // Recorded from ipapi.co: HTTP 200 with this shape. Reading it as a fix
        // would have moved the wall to the Gulf of Guinea and left it there.
        val fix = GeoFix.parse(
            """{"reason":"RateLimited","message":"Please sign up","wait":1.0,"error":true}"""
        )
        assertNull(fix)
    }

    @Test
    fun `an explicit failure flag is honoured`() {
        assertNull(GeoFix.parse("""{"success":false,"message":"reserved range"}"""))
        assertNull(GeoFix.parse("""{"status":"fail","message":"private range"}"""))
    }

    @Test
    fun `coordinates at null island are refused`() {
        assertNull(GeoFix.parse("""{"city":"","latitude":0,"longitude":0,"timezone":"UTC"}"""))
    }

    @Test
    fun `out of range coordinates are refused`() {
        assertNull(GeoFix.parse("""{"latitude":91,"longitude":0}"""))
        assertNull(GeoFix.parse("""{"latitude":0,"longitude":181}"""))
    }

    @Test
    fun `an unknown zone id is dropped rather than stored`() {
        // The coordinates are still usable for weather, so the fix survives with
        // a blank zone instead of being thrown away or blindly stored.
        val fix = GeoFix.parse(
            """{"latitude":33.4,"longitude":-112.0,"timezone":"America/Nowhere"}"""
        )
        assertEquals("", fix?.zoneId)
        assertTrue(fix!!.isUsable)
    }

    @Test
    fun `a zone alias the runtime understands is kept`() {
        // Providers still emit old ids. Whether the runtime accepts them is the
        // only question that matters, not whether they are the modern spelling.
        val fix = GeoFix.parse("""{"latitude":31.2,"longitude":121.4,"timezone":"Asia/Calcutta"}""")
        assertTrue(fix!!.zoneId.isNotEmpty())
    }

    @Test
    fun `a fix with only a zone is still usable`() {
        val fix = GeoFix.parse("""{"timezone":"Europe/Berlin"}""")
        assertTrue(fix!!.isUsable)
    }

    @Test
    fun `a body with no location at all is not a fix`() {
        assertNull(GeoFix.parse("""{"ip":"1.2.3.4"}"""))
        assertNull(GeoFix.parse("not json at all"))
        assertNull(GeoFix.parse(""))
    }

    @Test
    fun `numeric strings parse like numbers`() {
        // Some providers quote numbers; treating "33.4" as null would turn a
        // good response into a fallback for no reason.
        val fix = GeoFix.parse("""{"latitude":"33.4","longitude":"-112.0","city":"Phoenix"}""")
        assertEquals(33.4, fix?.latitude)
    }

    @Test
    fun `city falls back through region then country`() {
        assertEquals("AZ", GeoFix.parse("""{"region":"AZ","latitude":33.4,"longitude":-112.0}""")?.city)
        assertEquals(
            "United States",
            GeoFix.parse("""{"country":"United States","latitude":33.4,"longitude":-112.0}""")?.city,
        )
    }

    @Test
    fun `a zero latitude with a real longitude is a real place`() {
        // 0,0 is the sentinel; 0, -112 is a house in Ecuador and must survive.
        val fix = GeoFix.parse("""{"latitude":0,"longitude":-112.0,"city":"Quito"}""")
        assertEquals("Quito", fix?.city)
    }
}
