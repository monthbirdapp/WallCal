package com.monthbird.app.hub.render

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The year board's geometry, without a Canvas — same rationale as
 * [MonthGridLayoutTest]: a wrong card height is a failing number, not a
 * squint at a screenshot. The 1920x1080 reference frame is the case the
 * design and the on-device fixes (反馈 2026-12-06) were made against.
 */
class YearGridLayoutTest {

    /** The 1920x1080 reference frame, no scaling. */
    private fun frame(
        widthPx: Int = 1920,
        heightPx: Int = 1080,
        uiScale: Float = 1f,
        fontScale: Float = 1f,
        designScale: Float = DesignBaseline.designScale(widthPx, heightPx),
    ) = YearGridLayout.measure(widthPx, heightPx, uiScale, fontScale, designScale)

    @Test
    fun `four equal columns span the width`() {
        val m = frame()!!
        assertEquals(480f, m.cellW, 0.001f)
        assertEquals(1920f, m.cellW * YearGridLayout.COLS, 0.001f)
    }

    @Test
    fun `card height is label plus weekday strip plus six week rows plus air`() {
        val m = frame()!!
        val expected = 40f + 20f + 6 * 36f + 8f
        assertEquals(expected, m.cardH, 0.001f)
        // Content is exactly ROWS cards; the viewport scrolls the excess.
        assertEquals(3 * expected, m.contentH, 0.001f)
        // The 1080 reference viewport fits the board whole (852 < 1080): no
        // scroll there. Scrolling exists for shorter frames: scale falls to
        // min(1280/1920, 400/1080) = 0.37, contentH ~ 316 — still no scroll,
        // and that is correct: the board itself shrank with the screen. A
        // real scroll case is a zoomed (uiScale) board on a mid screen.
        val zoomed = YearGridLayout.measure(1200, 500, uiScale = 1.4f)!!
        assertTrue(zoomed.contentH > 500f, "zoomed board must scroll (contentH=${zoomed.contentH})")
    }

    @Test
    fun `glyphs scale with font and ui multipliers`() {
        val m = frame(fontScale = 1.2f, uiScale = 1.1f)!!
        assertEquals(16f * 1.2f * 1.1f, m.dayText, 0.001f)
        assertEquals(26f * 1.2f * 1.1f, m.labelSize, 0.001f)
        assertEquals(12f * 1.2f * 1.1f, m.headerText, 0.001f)
        assertEquals(2.5f * 1.2f * 1.1f, m.dotR, 0.001f)
    }

    @Test
    fun `dot row stays inside its week pitch`() {
        // The on-device bug: dots bleeding onto the next week's numerals.
        // Dot bottom (centre + radius) from the numeral row centre must stay
        // under half the row pitch.
        val m = frame()!!
        val dotBottom = m.dayText * YearGridLayout.TODAY_DISC_OF_DAY + m.dotR
        assertTrue(dotBottom < m.miniRowH / 2f,
            "dotBottom=$dotBottom vs halfPitch=${m.miniRowH / 2f}")
    }

    @Test
    fun `seven numeral columns fit inside the inset card`() {
        val m = frame()!!
        assertEquals(7f * m.numColW() + 2f * m.gridInset(), m.cellW, 0.01f)
    }

    @Test
    fun `degenerate canvases are rejected`() {
        assertNull(frame(widthPx = 0))
        assertNull(frame(heightPx = 0))
    }
}
