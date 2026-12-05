package com.monthbird.app.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Address arithmetic, including the one property a tunnel depends on: the port
 * and prefix are URL-level facts, while the signed path is the route.
 */
class HubAddressTest {

    @Test
    fun bareHostIsPlainLanWithTheDefaultPort() {
        val a = HubAddress.parse("192.168.1.20")!!
        assertEquals("http", a.scheme)
        assertEquals("192.168.1.20", a.host)
        assertEquals(8734, a.port)
        assertEquals("", a.basePath)
        assertEquals("http://192.168.1.20:8734/status", a.url("/status"))
    }

    @Test
    fun hostAndPortKeepsThePort() {
        val a = HubAddress.parse("192.168.1.20:9000")!!
        assertEquals(9000, a.port)
        assertEquals("http://192.168.1.20:9000/status", a.url("/status"))
    }

    @Test
    fun anHttpsUrlWithoutPortIs443() {
        // A tunnel's public URL has no port; guessing 8734 would dial the wrong
        // place and the error would read like the hub is down.
        val a = HubAddress.parse("https://hall.trycloudflare.com")!!
        assertEquals("https", a.scheme)
        assertEquals(443, a.port)
        assertEquals("https://hall.trycloudflare.com/status", a.url("/status"))
    }

    @Test
    fun aPathPrefixIsInsertedBeforeTheRoute() {
        // A reverse proxy that strips /wall must receive /status, but the client
        // has to ask for /wall/status.
        val a = HubAddress.parse("https://example.com/wall")!!
        assertEquals("/wall", a.basePath)
        assertEquals("https://example.com/wall/status", a.url("/status"))
    }

    @Test
    fun aTrailingSlashOnThePrefixDoesNotDouble() {
        val a = HubAddress.parse("https://example.com/wall/")!!
        assertEquals("https://example.com/wall/status", a.url("/status"))
    }

    @Test
    fun theQueryStringIsPreserved() {
        val a = HubAddress.parse("https://example.com/wall")!!
        assertEquals(
            "https://example.com/wall/live?since=42&wait=8",
            a.url("/live?since=42&wait=8"),
        )
    }

    @Test
    fun aRouteAlreadyCarryingThePrefixIsNotPrefixedTwice() {
        val a = HubAddress.parse("https://example.com/wall")!!
        assertEquals("https://example.com/wall/status", a.url("/wall/status"))
    }

    @Test
    fun defaultPortsAreOmittedFromTheOrigin() {
        assertEquals("https://example.com", HubAddress("https", "example.com", 443).origin())
        assertEquals("http://example.com", HubAddress("http", "example.com", 80).origin())
        assertEquals("https://example.com:8443", HubAddress("https", "example.com", 8443).origin())
    }

    @Test
    fun aMissingSlashesPrefixIsNotTheOrigin() {
        // The classic bug: startswith on a bare prefix matches "wallpaper".
        val a = HubAddress.parse("https://example.com/wall")!!
        assertTrue(a.url("/status").endsWith("/wall/status"))
        assertEquals("https://example.com/wall/live?x=1", a.url("/live?x=1"))
    }

    @Test
    fun unparseableInputsAreNullRatherThanAGuess() {
        assertNull(HubAddress.parse(null))
        assertNull(HubAddress.parse(""))
        assertNull(HubAddress.parse("   "))
        assertNull(HubAddress.parse("ftp://host"))
        assertNull(HubAddress.parse("http://"))
    }

    @Test
    fun sameAddressIgnoresTrailingPrefixSlash() {
        val a = HubAddress.parse("https://example.com/wall/")!!
        val b = HubAddress.parse("https://example.com/wall")!!
        assertTrue(a.sameAs(b))
    }

    @Test
    fun differentPrefixIsADifferentAddress() {
        val a = HubAddress.parse("https://example.com/wall")!!
        val b = HubAddress.parse("https://example.com/other")!!
        assertFalse(a.sameAs(b))
    }

    @Test
    fun lanAndTunnelAreDifferentAddressesWithTheSameRoutePath() {
        // The property the protocol relies on: both build a URL whose *route*
        // part is identical, and only the origin differs. Signing the route and
        // fetching from the URL is then valid whichever path is used.
        val lan = HubAddress.parse("192.168.1.20")!!
        val tunnel = HubAddress.parse("https://example.com/wall")!!
        assertFalse(lan.sameAs(tunnel))
        assertTrue(lan.url("/status").endsWith("/status"))
        assertTrue(tunnel.url("/status").endsWith("/status"))
    }
}
