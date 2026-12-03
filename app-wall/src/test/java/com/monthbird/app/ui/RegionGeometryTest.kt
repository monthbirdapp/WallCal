package com.monthbird.app.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The self-drawn view geometry, in isolation.
 *
 * `RegionSource` exists because the month grid, the agenda and the settings
 * index each had their own answer to "which piece is under this point"; the
 * month grid's answer was also wired into accessibility, so a change there
 * moved what TalkBack reported. These tests pin the two rules that keep the
 * shared geometry honest: padding grows the hit area without moving the
 * centre, and overlaps resolve by distance rather than by order.
 *
 * Plain floats, not `RectF`: in local JVM tests the framework class is a stub
 * whose methods throw, so a RectF-based test would only prove that "not
 * mocked" is still not mocked.
 */
class RegionGeometryTest {

    @Test
    fun `padding grows a small rect to the minimum around its centre`() {
        // A 16 dp icon at density 1.
        val padded = padRect(100f, 100f, 116f, 116f, minPx = 48f)
        assertEquals(48f, padded[2] - padded[0])
        assertEquals(48f, padded[3] - padded[1])
        // The centre must not move, or the icon stops being where it looks.
        assertEquals(108f, (padded[0] + padded[2]) / 2f)
        assertEquals(108f, (padded[1] + padded[3]) / 2f)
    }

    @Test
    fun `padding leaves an already-large rect alone`() {
        // A month-grid cell is ~182x130 dp on a 1280 panel — no padding.
        val padded = padRect(0f, 0f, 182f, 130f, minPx = 48f)
        assertArrayEquals(floatArrayOf(0f, 0f, 182f, 130f), padded, 0f)
    }

    @Test
    fun `padding a tall but narrow rect only grows the narrow axis`() {
        // A status-bar icon column: tall enough, too narrow.
        val padded = padRect(0f, 0f, 16f, 80f, minPx = 48f)
        assertEquals(-16f, padded[0])
        assertEquals(32f, padded[2])
        // Height already passed; it must not change.
        assertEquals(0f, padded[1])
        assertEquals(80f, padded[3])
    }

    @Test
    fun `overlapping padded rects resolve to the nearest centre`() {
        // Two 16 dp icons 20 dp apart: their padded areas overlap.
        val left = padRect(0f, 0f, 16f, 16f, 48f).toList()
        val right = padRect(36f, 0f, 52f, 16f, 48f).toList()
        val candidates = listOf(left.toFloatArray(), right.toFloatArray())

        assertEquals(0, nearestCentreByCentre(10f, 8f, candidates))
        assertEquals(1, nearestCentreByCentre(42f, 8f, candidates))
        // In the gap the closer icon wins, and it stays the same *rect* when
        // the list order changes — that is the whole point of resolving by
        // distance instead of by first match.
        val winner = nearestCentreByCentre(30f, 8f, candidates)
        val winnerReversed = nearestCentreByCentre(30f, 8f, candidates.reversed())
        assertArrayEquals(
            candidates[winner],
            candidates.reversed()[winnerReversed],
            0f,
        )
        // At x=30 the right icon (centre 44) is nearer than the left (centre 8).
        assertEquals(1, winner)
    }

    @Test
    fun `an empty candidate list reports no region`() {
        assertEquals(RegionSource.NO_REGION, nearestCentreByCentre(5f, 5f, emptyList()))
    }

    @Test
    fun `no region cannot collide with a real index`() {
        // Rows are 0-based and days are 1-based, so the sentinel must be
        // negative; a 0 would silently mean "first row" in the agenda.
        assertTrue(RegionSource.NO_REGION < 0)
    }
}
