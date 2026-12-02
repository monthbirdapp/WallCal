package io.github.monthbirdapp.monthbird.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PairingTest {

    @Test
    fun `round trip encode parse`() {
        val raw = PairInfo("192.168.16.244", 8734).encode()
        assertEquals(PairInfo("192.168.16.244", 8734), PairInfo.parse(raw))
    }

    @Test
    fun `missing port falls back to default`() {
        assertEquals(
            PairInfo("192.168.1.7", ControlViewModel.DEFAULT_PORT),
            PairInfo.parse("monthbird://pair?host=192.168.1.7"),
        )
    }

    @Test
    fun `rejects foreign payloads`() {
        assertNull(PairInfo.parse("https://example.com/pair?host=1.2.3.4"))
        assertNull(PairInfo.parse("monthbird://pair?port=8734"))
        assertNull(PairInfo.parse("monthbird://pair?host="))
        assertNull(PairInfo.parse(""))
    }
}
