package com.monthbird.app.control

import org.junit.Assert.assertEquals
import org.junit.Test

class HostPortTest {

    @Test
    fun plainHostKeepsFallbackPort() {
        assertEquals("192.168.1.5" to 8734, parseHostPort("192.168.1.5", 8734))
    }

    @Test
    fun embeddedPortWins() {
        assertEquals("192.168.1.5" to 9000, parseHostPort("192.168.1.5:9000", 8734))
    }

    @Test
    fun schemeAndTrailingSlashAreStripped() {
        assertEquals("wall.local" to 8734, parseHostPort("http://wall.local/", 8734))
        assertEquals("wall.local" to 5555, parseHostPort("https://wall.local:5555/", 8734))
    }

    @Test
    fun whitespaceIsTrimmed() {
        assertEquals("10.0.0.7" to 8734, parseHostPort("  10.0.0.7  ", 8734))
    }

    @Test
    fun invalidEmbeddedPortFallsBack() {
        assertEquals("10.0.0.7" to 8734, parseHostPort("10.0.0.7:abc", 8734))
        assertEquals("10.0.0.7" to 8734, parseHostPort("10.0.0.7:99999", 8734))
    }

    @Test
    fun emptyInputStaysEmpty() {
        assertEquals("" to 8734, parseHostPort("   ", 8734))
    }

    @Test
    fun invalidFallbackUsesDefault() {
        assertEquals("host" to 8734, parseHostPort("host", 0))
    }
}