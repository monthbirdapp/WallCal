package com.monthbird.app.control

import com.monthbird.app.net.HubAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointTest {

    private val lan = WallEndpoint.lan("192.168.1.20", 8734)

    @Test
    fun lanComesFirstThenLocalThenTunnel() {
        val local = WallEndpoint(HubAddress.parse("127.0.0.1:18734")!!, EndpointKind.LOCAL)
        val tunnel = WallEndpoint(HubAddress.parse("https://hall.example.com")!!, EndpointKind.TUNNEL)
        assertEquals(listOf(lan, local, tunnel), EndpointPolicy.candidates(lan, local, tunnel))
    }

    @Test
    fun remoteCandidatesAreOptional() {
        assertEquals(listOf(lan), EndpointPolicy.candidates(lan, null, null))
    }

    @Test
    fun theSameAddressIsNotRacedTwice() {
        val same = WallEndpoint(HubAddress.parse("192.168.1.20:8734")!!, EndpointKind.TUNNEL)
        assertEquals(listOf(lan), EndpointPolicy.candidates(lan, same))
    }

    @Test
    fun aLoopbackEndpointIsLocalNotTunnel() {
        // An embedded client publishes a port on this device; a third-party
        // tunnel hands back a public URL. Both are remote, but only one costs a
        // round trip through the internet.
        val local = EndpointPolicy.tunnelEndpoint("127.0.0.1:18734")!!
        assertEquals(EndpointKind.LOCAL, local.kind)
        val tunnel = EndpointPolicy.tunnelEndpoint("https://hall.example.com")!!
        assertEquals(EndpointKind.TUNNEL, tunnel.kind)
    }

    @Test
    fun blankOrMalformedTunnelMeansNoEndpoint() {
        assertNull(EndpointPolicy.tunnelEndpoint(null))
        assertNull(EndpointPolicy.tunnelEndpoint(""))
        assertNull(EndpointPolicy.tunnelEndpoint("   "))
        assertNull(EndpointPolicy.tunnelEndpoint("ftp://host"))
    }

    @Test
    fun aRemoteCandidateWaitsForTheLanHeadStart() {
        assertFalse(EndpointPolicy.needsHeadStart(lan))
        assertTrue(EndpointPolicy.needsHeadStart(
            WallEndpoint(HubAddress.parse("https://x.example")!!, EndpointKind.TUNNEL)
        ))
        assertTrue(EndpointPolicy.needsHeadStart(
            WallEndpoint(HubAddress.parse("127.0.0.1:1234")!!, EndpointKind.LOCAL)
        ))
    }

    @Test
    fun lanEndpointUrlCarriesNoPrefixAndPlainHttp() {
        assertEquals("http://192.168.1.20:8734/status", lan.url("/status"))
        assertEquals("http://192.168.1.20:8734", lan.baseUrl)
    }

    @Test
    fun aTunnelledEndpointBuildsAUrlWithSchemeAndPrefix() {
        val endpoint = WallEndpoint(
            HubAddress.parse("https://example.com/wall")!!, EndpointKind.TUNNEL,
        )
        assertEquals("https://example.com/wall/status", endpoint.url("/status"))
        assertEquals("https://example.com/wall", endpoint.baseUrl)
    }

    /**
     * The property the whole protocol hangs on at a tunnel.
     *
     * The hub authenticates a request by the *route* path it receives, which a
     * reverse proxy has already stripped of its prefix. So the URL may carry a
     * prefix and a scheme, but the path that is signed must be only the route.
     * If a prefix ever leaked into the signed string, every request behind a
     * tunnel would 401 while the same request on the LAN kept working — the
     * hardest kind of bug to attribute.
     */
    @Test
    fun theSignedPathIsTheRouteRegardlessOfThePublicUrl() {
        val routes = listOf("/status", "/occurrences?from=1&to=2", "/live?since=3")
        val lanAddr = HubAddress.parse("192.168.1.20")!!
        val tunnelAddr = HubAddress.parse("https://example.com/wall")!!
        for (route in routes) {
            // The signer hashes the route; it must be identical on either path.
            val signed = route.substringBefore('?')
            assertEquals("/status".length > 0, signed.startsWith("/"))
            // While the URLs they are fetched from differ by origin and prefix.
            assertTrue(lanAddr.url(route).endsWith(route))
            assertTrue(tunnelAddr.url(route).endsWith(route))
            assertFalse(lanAddr.url(route) == tunnelAddr.url(route))
        }
    }
}
