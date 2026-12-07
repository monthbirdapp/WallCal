package com.monthbird.app.hub.render

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The month grid's geometry, without a Canvas.
 *
 * These assertions are the reason this class exists. Before the extraction the
 * only way to know whether a panel laid out correctly was to look at it, and
 * the only way to compare two renderers was to eyeball two screenshots. Now a
 * wrong cell width is a failing number.
 *
 * The expected values are written as expressions over the documented constants
 * rather than as magic numbers: if a constant changes on purpose, the test
 * should follow it, and if a constant changes by accident the test still reads
 * as "seven columns of equal width" rather than a number nobody can check.
 */
class MonthGridLayoutTest {

    /** A 1280x800 panel at density 2 — the reference frame. */
    private fun frame(
        widthPx: Int = 1280,
        heightPx: Int = 800,
        leadingBlanks: Int = 2,
        daysInMonth: Int = 31,
        densityPx: Float = 2f,
        uiScale: Float = 1f,
        fontScale: Float = 1f,
        designScale: Float = DesignBaseline.designScale(widthPx, heightPx),
    ) = MonthGridLayout.measure(
        widthPx = widthPx,
        heightPx = heightPx,
        leadingBlanks = leadingBlanks,
        daysInMonth = daysInMonth,
        densityPx = densityPx,
        uiScale = uiScale,
        fontScale = fontScale,
        designScale = designScale,
    )

    @Test
    fun `seven equal columns span the width`() {
        val m = frame()!!
        assertEquals(1280f / 7f, m.cellW, 0.001f)
        // Last column ends exactly at the edge: no accumulated rounding gap.
        assertEquals(1280f, m.cellW * MonthGridLayout.COLS, 0.001f)
    }

    @Test
    fun `a six-row month fills the height`() {
        // 31 days with 5 leading blanks spans (5+31)/7 = 6 rows exactly.
        val m = frame(leadingBlanks = 5, daysInMonth = 31)!!
        assertEquals(6, m.usedRows)
        assertEquals(0f, m.gridTop)
        // Six rows at the plain pitch: no growth, so cells are height/6.
        assertEquals(800f / 6f, m.cellH, 0.001f)
    }

    @Test
    fun `a five-row month fills the height in the five-row form`() {
        // DESIGN §2: exactly two forms. A five-row month takes height/5.
        val m = frame(leadingBlanks = 0, daysInMonth = 30)!!
        assertEquals(5, m.usedRows)
        assertEquals(800f / 5f, m.cellH, 0.001f)
        assertEquals(0f, m.gridTop)
    }

    @Test
    fun `a four-row month renders in the five-row form centred`() {
        // February 2026 starts on a Sunday: exactly four rows. DESIGN §3
        // allows no third form, so it renders as five-row cells, centred.
        val m = frame(leadingBlanks = 0, daysInMonth = 28)!!
        assertEquals(4, m.usedRows)
        assertEquals(800f / MonthGridLayout.MIN_SIZED_ROWS, m.cellH, 0.001f)
        val contentH = m.usedRows * m.cellH
        assertEquals((800f - contentH) / 2f, m.gridTop, 0.001f)
    }

    @Test
    fun `the 1080p reference frame hits the design values`() {
        // MONTH_VIEW_DESIGN §2–3: grid 784 px tall → 156.8 / 130.7 rows and
        // chip capacities 3 / 2. 1:1 on the design canvas (scale = 1).
        // The grid pane is 784 tall but its scale comes from the SCREEN
        // (DESIGN_BASELINE §4) — here the simulated screen is the 1920x1080
        // baseline itself, so scale 1.
        val five = MonthGridLayout.measure(
            widthPx = 1920, heightPx = 784, leadingBlanks = 0, daysInMonth = 30,
            densityPx = 2f, uiScale = 1f, fontScale = 1f, designScale = 1f,
        )!!
        assertEquals(156.8f, five.cellH, 0.01f)
        assertEquals(0f, five.gridTop)
        assertEquals(3, five.chipCapacity())
        assertEquals(30f, five.dayTextPx, 0.01f)
        assertEquals(33f, five.dayBaselineOffset, 0.01f)
        assertEquals(21.5f, five.selectedRadius, 0.01f)
        assertEquals(26f, five.chipH, 0.01f)

        val six = MonthGridLayout.measure(
            widthPx = 1920, heightPx = 784, leadingBlanks = 5, daysInMonth = 31,
            densityPx = 2f, uiScale = 1f, fontScale = 1f, designScale = 1f,
        )!!
        assertEquals(784f / 6f, six.cellH, 0.01f)
        assertEquals(2, six.chipCapacity())
    }

    @Test
    fun `day text is the design glyph scaled by panel width`() {
        val m = frame()!!
        // 1280/1920 x 30 = 20 px; the dp floor is a preference now, capped
        // inside the cell ceilings as before.
        assertEquals(
            MonthGridLayout.DAY_TEXT_DESIGN_PX * DesignBaseline.designScale(1280, 800),
            m.dayTextPx, 0.01f,
        )
        assertTrue(m.dayTextPx <= m.cellW * MonthGridLayout.DAY_TEXT_MAX_OF_WIDTH)
    }

    @Test
    fun `day text shrinks with the panel but never overlaps its row`() {
        // A 320x240 panel: the design-scaled glyph is tiny, but the cell
        // ceilings still bound it.
        val m = frame(widthPx = 320, heightPx = 240, densityPx = 1f)!!
        assertTrue(
            m.dayTextPx <= m.cellH * MonthGridLayout.DAY_TEXT_MAX_OF_CELL + 0.01f,
            "dayTextPx=${m.dayTextPx} must fit cellH=${m.cellH}",
        )
        assertTrue(m.dayTextPx > 0f)
    }

    @Test
    fun `font scale raises text but never the cell`() {
        val base = frame(fontScale = 1f)!!
        val large = frame(fontScale = 1.3f)!!
        // Geometry is identical: the user's type preference must not reflow
        // the grid, only its labels.
        assertEquals(base.cellW, large.cellW, 0f)
        assertEquals(base.cellH, large.cellH, 0f)
        assertTrue(large.dayTextPx > base.dayTextPx)
        // But the ceiling still wins on a narrow cell.
        assertTrue(large.dayTextPx <= large.cellW * MonthGridLayout.DAY_TEXT_MAX_OF_WIDTH)
    }

    @Test
    fun `ui scale enlarges text with the dp floor`() {
        val base = frame(uiScale = 1f)!!
        val scaled = frame(uiScale = 1.5f)!!
        // The display-size picker is a density change, so the floor moves with
        // it — unlike the font multiplier, which also moves but is capped.
        assertTrue(
            scaled.dayTextPx > base.dayTextPx,
            "1.5x UI scale should enlarge the day number",
        )
    }

    @Test
    fun `lines per cell shrink with the cell and cap at three`() {
        val tall = frame(heightPx = 1600)!!
        assertEquals(
            MonthGridLayout.MAX_LINES,
            MonthGridLayout.linesThatFit(tall, row = 0),
            "a tall cell should still stop at three lines",
        )

        // A short panel: the same month has less room per row.
        val short = frame(heightPx = 480)!!
        val shortLines = MonthGridLayout.linesThatFit(short, row = 0)
        assertTrue(shortLines in 0..MonthGridLayout.MAX_LINES)
        assertTrue(
            shortLines <= MonthGridLayout.linesThatFit(tall, row = 0),
            "a shorter panel must never fit more lines than a taller one",
        )
    }

    @Test
    fun `every row reports a non-negative line count`() {
        // Zero is valid (the caller draws dots instead) but negative is a bug.
        listOf(480, 800, 1200, 1600).forEach { h ->
            val m = frame(heightPx = h)!!
            for (row in 0 until m.usedRows) {
                val n = MonthGridLayout.linesThatFit(m, row)
                assertTrue(n >= 0, "row $row on ${h}px gave $n lines")
                assertTrue(n <= MonthGridLayout.MAX_LINES)
            }
        }
    }

    @Test
    fun `cellFor maps days to the grid and rejects blanks`() {
        val m = frame(leadingBlanks = 2, daysInMonth = 31)!!
        // Day 1 is the third cell (index 2): column 2, row 0.
        val first = m.cellFor(1, leadingBlanks = 2, daysInMonth = 31)!!
        assertEquals(2, first.col)
        assertEquals(0, first.row)
        assertEquals(2 * m.cellW, first.left, 0.001f)
        assertEquals(m.gridTop, first.top, 0.001f)

        // With two leading blanks, day 5 is the last of the first row
        // (index 2+5-1 = 6, column 6) and day 6 starts the second.
        assertEquals(6, m.cellFor(5, 2, 31)!!.col)
        assertEquals(0, m.cellFor(5, 2, 31)!!.row)
        val sixth = m.cellFor(6, 2, 31)!!
        assertEquals(0, sixth.col)
        assertEquals(1, sixth.row)

        // Out-of-range days are blanks, not clamped into the grid.
        assertNull(m.cellFor(0, 2, 31))
        assertNull(m.cellFor(32, 2, 31))
    }

    @Test
    fun `every day of every month lands inside the canvas`() {
        // The general invariant: no day is ever drawn off-screen, for any
        // month length and any lead offset, on any of the panel sizes in the
        // device matrix.
        val panels = listOf(
            1280 to 800,   // reference frame
            1920 to 1080,  // TV
            800 to 1280,   // portrait tablet
            1024 to 600,   // small frame
            360 to 640,    // phone-as-wall
        )
        for ((w, h) in panels) {
            for (lead in 0..6) {
                for (days in listOf(28, 29, 30, 31)) {
                    val m = MonthGridLayout.measure(
                        widthPx = w,
                        heightPx = h,
                        leadingBlanks = lead,
                        daysInMonth = days,
                        densityPx = 2f,
                        uiScale = 1f,
                        fontScale = 1f,
                    ) ?: continue
                    for (day in 1..days) {
                        val c = m.cellFor(day, lead, days)
                            ?: error("day $day missing on ${w}x$h lead=$lead days=$days")
                        assertTrue(c.left >= -0.5f, "day $day left ${c.left}")
                        assertTrue(c.top >= -0.5f, "day $day top ${c.top}")
                        assertTrue(
                            c.left + c.width <= w + 0.5f,
                            "day $day right ${c.left + c.width} > $w",
                        )
                        assertTrue(
                            c.top + c.height <= h + 0.5f,
                            "day $day bottom ${c.top + c.height} > $h",
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `degenerate input returns null instead of dividing by zero`() {
        assertNull(frame(widthPx = 0))
        assertNull(frame(heightPx = 0))
        assertNull(frame(daysInMonth = 0))
        assertNull(frame(leadingBlanks = 0, daysInMonth = 99))
    }

    @Test
    fun `a small landscape panel never draws a numeral taller than its row`() {
        // The LX04 (XiaoAi speaker): 800x480 px at density 240 -> 533x320 dp.
        // Six rows in roughly 79 px of grid height left ~13 px per row, while
        // the 18 dp floor asked for 27 px. The numerals overlapped each other
        // and the grid was unreadable. A floor is a preference; the cell is the
        // limit.
        val m = frame(widthPx = 800, heightPx = 79, leadingBlanks = 2, daysInMonth = 31,
                      densityPx = 1.5f,
                      // Pane frame: scale comes from its 800x480 screen
                      // (DESIGN_BASELINE §4), not from the 79 px pane height.
                      designScale = DesignBaseline.designScale(800, 480))!!
        assertTrue(
            m.dayTextPx <= m.cellH * MonthGridLayout.DAY_TEXT_MAX_OF_CELL + 0.01f,
            "dayTextPx=${m.dayTextPx} must fit cellH=${m.cellH}",
        )
        assertTrue(
            m.selectedRadius <= m.cellH * 0.42f + 0.01f,
            "the highlight must not paint over the neighbouring row",
        )
        // Still legible: not collapsed to nothing either.
        assertTrue(m.dayTextPx >= 5f, "dayTextPx=${m.dayTextPx}")
    }

    @Test
    fun `a normal panel still gets a legible glyph`() {
        // The clamp must not collapse a panel that has room: the design glyph
        // scales with width, so a 1280x600 frame reads 20 px, not 13 sp.
        val m = frame(widthPx = 1280, heightPx = 600, densityPx = 2f)!!
        assertTrue(
            m.dayTextPx >= MonthGridLayout.DAY_TEXT_DESIGN_PX * DesignBaseline.designScale(1280, 600) - 0.01f,
            "dayTextPx=${m.dayTextPx} should be at least the design-scaled glyph",
        )
    }
}
