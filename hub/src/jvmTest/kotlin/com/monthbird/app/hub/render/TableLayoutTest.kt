package com.monthbird.app.hub.render

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Table geometry, without a Canvas.
 *
 * The properties worth asserting are the ones a table gets wrong that a month
 * grid cannot: the label column has to take its space out of the width (not
 * overhang it), a table with more rows than fit has to keep its data rows
 * readable rather than shrinking past the floor, and every cell rect has to
 * agree with the hit test — a tap that resolves to the neighbouring column is
 * the exact failure this class exists to make impossible.
 */
class TableLayoutTest {

    private fun frame(
        widthPx: Int = 1280,
        heightPx: Int = 800,
        rows: Int = 8,
        cols: Int = 7,
        densityPx: Float = 2f,
        uiScale: Float = 1f,
        fontScale: Float = 1f,
    ) = TableLayout.measure(widthPx, heightPx, rows, cols, densityPx, uiScale, fontScale)

    @Test
    fun `label column and data columns together span the width`() {
        val m = frame()!!
        assertEquals(1280f, m.totalW, 0.001f)
    }

    @Test
    fun `header plus rows span the height`() {
        val m = frame()!!
        assertEquals(800f, m.totalH, 0.01f)
    }

    @Test
    fun `data columns are equal`() {
        val m = frame(cols = 7)!!
        val r0 = m.cellRect(0, 0)!!
        val r6 = m.cellRect(0, 6)!!
        assertEquals(r0.width, r6.width, 0.001f)
        // Last column ends at the right edge: no accumulated rounding gap.
        assertEquals(1280f, r6.left + r6.width, 0.001f)
    }

    @Test
    fun `the label column is capped on a very wide panel`() {
        // The dp ceiling wins here: 140 dp is far less than 16% of a 4K panel,
        // and "第1节" does not need 600 px to say itself.
        val m = frame(widthPx = 3840, densityPx = 1f)!!
        assertEquals(TableLayout.LABEL_COL_MAX_DP, m.labelW, 0.01f)
    }

    @Test
    fun `the label column never exceeds 28 percent of a narrow panel`() {
        // A huge font scale on a small panel would push the dp floor past 28%;
        // the proportional limit wins so the data columns keep their room.
        val m = frame(widthPx = 320, densityPx = 2f, fontScale = 2f)!!
        assertTrue(m.labelW <= 320f * 0.28f + 0.5f, "labelW=${m.labelW}")
    }

    @Test
    fun `a narrow panel keeps the label column usable`() {
        val m = frame(widthPx = 480, densityPx = 2f, fontScale = 1f)!!
        // 56dp at density 2 = 112px floor.
        assertEquals(112f, m.labelW, 0.5f)
    }

    @Test
    fun `eight rows on a short panel keep a readable row instead of squeezing`() {
        // 320 px, 8 rows: dividing the height would give ~34 px per row before
        // the header, which is fine; at 14 rows it gave 19 px and the row
        // labels stacked into unreadable half-glyphs.
        val m = frame(heightPx = 200, rows = 14, cols = 7, densityPx = 1f)!!
        assertTrue(m.cellH >= TableLayout.ROW_MIN_DP, "cellH=${m.cellH}")
        // And the table is taller than its canvas, which is what tells the
        // View to scroll rather than the layout to squash.
        assertTrue(m.totalH > 200f, "totalH=${m.totalH}")
    }

    @Test
    fun `a table that fits is never inflated past the canvas`() {
        val m = frame(heightPx = 800, rows = 8, densityPx = 1f)!!
        assertTrue(m.totalH <= 800.01f, "totalH=${m.totalH}")
    }

    @Test
    fun `many rows keep the data readable instead of shrinking the header`() {
        // Fourteen rows on a short panel: the header gives way to the data.
        val m = frame(heightPx = 320, rows = 14, densityPx = 1f)!!
        assertEquals(TableLayout.HEADER_ROW_MIN_DP, m.headerH, 0.01f)
        assertEquals(TableLayout.TEXT_MIN_DP, m.textPx, 0.01f)
    }

    @Test
    fun `a hit inside a cell returns that cell`() {
        val m = frame(rows = 8, cols = 7)!!
        val target = m.cellRect(3, 4)!!
        val cx = target.left + target.width / 2f
        val cy = target.top + target.height / 2f
        val hit = assertNotNull(m.cellAt(cx, cy))
        assertEquals(3, hit.row)
        assertEquals(4, hit.col)
    }

    @Test
    fun `a hit in the label column is not a data cell`() {
        val m = frame()!!
        assertNull(m.cellAt(m.labelW / 2f, m.gridTop + 10f))
    }

    @Test
    fun `a hit in the header row is not a data cell`() {
        val m = frame()!!
        assertNull(m.cellAt(m.gridLeft + 10f, m.headerH / 2f))
    }

    @Test
    fun `cell rects outside the table are null`() {
        val m = frame(rows = 4, cols = 3)!!
        assertNull(m.cellRect(4, 0))
        assertNull(m.cellRect(0, 3))
        assertNull(m.cellRect(-1, 0))
        assertNull(m.colHeaderRect(3))
        assertNull(m.rowHeaderRect(4))
    }

    @Test
    fun `an empty table has no geometry`() {
        assertNull(frame(rows = 0, cols = 7))
        assertNull(frame(rows = 8, cols = 0))
        assertNull(frame(widthPx = 0))
    }

    @Test
    fun `a short table is centred rather than pinned to the top`() {
        val m = frame(heightPx = 800, rows = 2)!!
        val offset = TableLayout.verticalOffset(m, 800)
        // The table is much shorter than the canvas, so it gets a real margin
        // above and below rather than hanging off the top edge.
        assertEquals((800f - m.totalH) / 2f, offset, 0.01f)
    }

    @Test
    fun `a full-height table gets no vertical offset`() {
        val m = frame(heightPx = 800, rows = 8)!!
        assertEquals(0f, TableLayout.verticalOffset(m, 800), 0.01f)
    }

    @Test
    fun `header rects sit above and left of the data`() {
        val m = frame()!!
        val h = m.colHeaderRect(2)!!
        assertEquals(m.gridLeft + 2 * m.cellW, h.left, 0.001f)
        assertEquals(m.gridTop - m.headerH, h.top, 0.001f)

        val r = m.rowHeaderRect(3)!!
        assertEquals(0f, r.left)
        assertEquals(m.gridTop + 3 * m.cellH, r.top, 0.001f)
    }
}
