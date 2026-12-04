package com.monthbird.app.hub.lan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * Frame insets cross three boundaries: a controller writes them, the hub
 * validates and stores them, a display reads them to lay out. Each hop has
 * its own failure mode, so the codec gets tested directly rather than only
 * through a route test that would hide a bad stored value.
 */
class EdgeInsetCodecTest {

    @Test
    fun `round trips four insets`() {
        val insets = listOf(24, 12, 30, 0)
        assertEquals(insets, EdgeInsetCodec.decode(EdgeInsetCodec.encode(insets)))
    }

    @Test
    fun `empty means unset, not zero`() {
        // An unconfigured wall must fall back to the default, so "no value"
        // and "all edges zero" must be distinguishable on disk.
        assertNull(EdgeInsetCodec.encode(emptyList()))
        assertEquals(emptyList(), EdgeInsetCodec.decode(null))
        assertEquals(emptyList(), EdgeInsetCodec.decode(""))
        assertEquals(listOf(0, 0, 0, 0), EdgeInsetCodec.decode("0,0,0,0"))
    }

    @Test
    fun `garbage decodes to unset rather than crashing`() {
        // A hand-edited state file must not stop the hub from starting.
        assertEquals(emptyList(), EdgeInsetCodec.decode("nonsense"))
        assertEquals(emptyList(), EdgeInsetCodec.decode("1,2,3"))
        assertEquals(emptyList(), EdgeInsetCodec.decode("1,2,3,4,5"))
        assertEquals(emptyList(), EdgeInsetCodec.decode("1,2,3,-4"))
        assertEquals(emptyList(), EdgeInsetCodec.decode("1,2,3,${HubProtocol.MAX_EDGE_DP + 1}"))
    }

    @Test
    fun `tolerates whitespace from a hand edit`() {
        assertEquals(listOf(24, 24, 24, 24), EdgeInsetCodec.decode(" 24, 24 ,24,24 "))
    }

    @Test
    fun `refuses to encode a value the protocol would reject`() {
        assertFailsWith<IllegalArgumentException> {
            EdgeInsetCodec.encode(listOf(0, 0, 0, HubProtocol.MAX_EDGE_DP + 1))
        }
        assertFailsWith<IllegalArgumentException> { EdgeInsetCodec.encode(listOf(1, 2, 3)) }
    }

    @Test
    fun `partial write keeps the edges it did not mention`() {
        // A controller that only moves the left edge must not reset the rest.
        val stored = listOf(24, 12, 30, 8)
        assertEquals(listOf(40, 12, 30, 8), EdgeInsetCodec.overlay(stored, mapOf(0 to 40)))
        assertEquals(listOf(24, 0, 0, 8), EdgeInsetCodec.overlay(stored, mapOf(1 to 0, 2 to 0)))
    }

    @Test
    fun `partial write starts from the default when nothing is stored`() {
        // The default is "no occlusion" — a frame that covers part of the panel
        // sets its own values once. Asserted against the constant rather than
        // the literal so changing the default does not require editing a test
        // that is really about the overlay rule.
        val d = HubProtocol.DEFAULT_EDGE_INSETS
        assertEquals(
            listOf(40, d[1], d[2], d[3]),
            EdgeInsetCodec.overlay(emptyList(), mapOf(0 to 40)),
        )
    }

    @Test
    fun `default matches the wall's design token`() {
        // The hub cannot import Compose, so this constant is duplicated on
        // purpose. A mismatch would mean a wall reports one inset and draws
        // with another, which is exactly the bug this feature exists to fix.
        // The corresponding assertion lives in TouchTargetTest on the app side.
        assertEquals(listOf(0, 0, 0, 0), HubProtocol.DEFAULT_EDGE_INSETS)
    }
}
