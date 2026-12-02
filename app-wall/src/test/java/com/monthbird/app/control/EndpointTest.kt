package com.monthbird.app.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EndpointTest {

    private val lan = WallEndpoint("192.168.1.20", 8734, EndpointKind.LAN)

    @Test
    fun lanComesFirstThenTunnel() {
        val tunnel = WallEndpoint("127.0.0.1", 18734, EndpointKind.TUNNEL)
        assertEquals(listOf(lan, tunnel), EndpointPolicy.candidates(lan, tunnel))
    }

    @Test
    fun tunnelIsOptional() {
        assertEquals(listOf(lan), EndpointPolicy.candidates(lan, null))
    }

    @Test
    fun duplicateTunnelIsDropped() {
        val same = WallEndpoint("192.168.1.20", 8734, EndpointKind.TUNNEL)
        assertEquals(listOf(lan), EndpointPolicy.candidates(lan, same))
    }

    @Test
    fun parsesTunnelEndpoint() {
        assertEquals(
            WallEndpoint("127.0.0.1", 18734, EndpointKind.TUNNEL),
            EndpointPolicy.tunnelEndpoint("127.0.0.1:18734"),
        )
        assertEquals(
            WallEndpoint("10.0.0.5", 8734, EndpointKind.TUNNEL),
            EndpointPolicy.tunnelEndpoint("10.0.0.5"),
        )
    }

    @Test
    fun blankOrMalformedTunnelMeansNoEndpoint() {
        assertNull(EndpointPolicy.tunnelEndpoint(null))
        assertNull(EndpointPolicy.tunnelEndpoint(""))
        assertNull(EndpointPolicy.tunnelEndpoint("   "))
        assertNull(EndpointPolicy.tunnelEndpoint(":1234"))
    }
}