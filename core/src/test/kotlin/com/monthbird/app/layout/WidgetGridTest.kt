package com.monthbird.app.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The widget board, tested as the geometry it is.
 *
 * Three properties matter and each has its own group below: a stored layout
 * always reads back legal (never blank, never overlapping), a dragged widget
 * cannot become smaller than it can be read, and a layout survives the round trip
 * through the settings string.
 */
class WidgetGridTest {

    private val wide = 1280

    // -- default ------------------------------------------------------------

    @Test
    fun aWidePanelStartsWithMonthAndAgenda() {
        val layout = WidgetGrid.default(wide = true)
        assertTrue(WidgetGrid.contains(layout, WidgetGrid.Kind.MONTH))
        assertTrue(WidgetGrid.contains(layout, WidgetGrid.Kind.AGENDA))
        assertEquals("the default must be legal", layout, WidgetGrid.normalize(layout))
    }

    @Test
    fun aNarrowPanelStacksInsteadOfSplitting() {
        val layout = WidgetGrid.default(wide = false)
        // No two widgets share a row: a narrow panel cannot honour a two-widget
        // row at any cell size.
        val rows = layout.map { it.row to it.rowSpan }
        assertEquals(rows.size, rows.toSet().size)
        assertEquals(layout, WidgetGrid.normalize(layout))
    }

    // -- normalization ------------------------------------------------------

    @Test
    fun anOverlapIsResolvedRatherThanRejected() {
        val layout = WidgetGrid.normalize(
            listOf(
                WidgetGrid.Widget(WidgetGrid.Kind.MONTH, 0, 0, 6, 4),
                WidgetGrid.Widget(WidgetGrid.Kind.AGENDA, 0, 0, 4, 4), // directly on it
            ),
        )
        assertEquals(2, layout.size)
        assertNoOverlaps(layout)
    }

    @Test
    fun theFirstWidgetWinsACollision() {
        // The one placed first is the one that was already there; moving it would
        // be the surprising outcome.
        val layout = WidgetGrid.normalize(
            listOf(
                WidgetGrid.Widget(WidgetGrid.Kind.MONTH, 0, 0, 6, 4),
                WidgetGrid.Widget(WidgetGrid.Kind.AGENDA, 0, 0, 6, 4),
            ),
        )
        assertEquals(0, layout[0].col)
        assertEquals(0, layout[0].row)
        assertEquals(6, layout[0].colSpan)
    }

    @Test
    fun aWidgetTooSmallIsGrownToItsMinimum() {
        // A 1x1 month grid is not a small calendar, it is noise.
        val layout = WidgetGrid.normalize(
            listOf(WidgetGrid.Widget(WidgetGrid.Kind.MONTH, 0, 0, 1, 1)),
        )
        val min = WidgetGrid.minFor(WidgetGrid.Kind.MONTH)
        assertEquals(min.cols, layout[0].colSpan)
        assertEquals(min.rows, layout[0].rowSpan)
    }

    @Test
    fun aWidgetOffTheEdgeIsPulledBack() {
        val layout = WidgetGrid.normalize(
            listOf(WidgetGrid.Widget(WidgetGrid.Kind.MONTH, 99, 99, 10, 6)),
        )
        val w = layout[0]
        assertTrue(w.col + w.colSpan <= WidgetGrid.COLS)
        assertTrue(w.row + w.rowSpan <= WidgetGrid.ROWS)
    }

    @Test
    fun aWidgetLargerThanTheGridIsClamped() {
        val layout = WidgetGrid.normalize(
            listOf(WidgetGrid.Widget(WidgetGrid.Kind.MONTH, 0, 0, 500, 500)),
        )
        assertEquals(WidgetGrid.COLS, layout[0].colSpan)
        assertEquals(WidgetGrid.ROWS, layout[0].rowSpan)
    }

    @Test
    fun anEmptyLayoutFallsBackToTheDefault() {
        // A blank home screen is the one thing the wall cannot do.
        assertTrue(WidgetGrid.normalize(emptyList()).isNotEmpty())
    }

    // -- fullscreen ---------------------------------------------------------

    @Test
    fun fullscreenIsAWidgetThatCoversThePanel() {
        val month = WidgetGrid.Widget(WidgetGrid.Kind.MONTH, 2, 1, 4, 3)
        val full = WidgetGrid.fullscreen(month)
        assertEquals(1, full.size)
        assertTrue(WidgetGrid.isFullscreen(full))
        // The kind and therefore the widget's identity is preserved.
        assertEquals(WidgetGrid.Kind.MONTH, full[0].kind)
    }

    @Test
    fun aTwoWidgetLayoutIsNotFullscreen() {
        assertFalse(WidgetGrid.isFullscreen(WidgetGrid.default(wide = true)))
        assertFalse(WidgetGrid.isFullscreen(WidgetGrid.default(wide = false)))
    }

    // -- encode / parse -----------------------------------------------------

    @Test
    fun aLayoutSurvivesTheRoundTrip() {
        val layout = WidgetGrid.normalize(WidgetGrid.default(wide = true))
        val encoded = WidgetGrid.encode(layout)
        assertEquals(layout, WidgetGrid.parse(encoded, wide = true))
    }

    @Test
    fun anUnreadableStoredLayoutYieldsTheDefault() {
        // A corrupt value must not blank the wall.
        assertEquals(WidgetGrid.default(wide = true), WidgetGrid.parse("", wide = true))
        assertEquals(WidgetGrid.default(wide = true), WidgetGrid.parse("garbage", wide = true))
        assertEquals(
            WidgetGrid.default(wide = true),
            WidgetGrid.parse("month:not,numbers;agenda:1,2", wide = true),
        )
        // A valid widget next to an unknown kind keeps the valid one.
        val mixed = WidgetGrid.parse("moon:0,0,4,4;month:0,0,6,4", wide = true)
        assertEquals(1, mixed.size)
        assertEquals(WidgetGrid.Kind.MONTH, mixed[0].kind)
    }

    @Test
    fun anOlderLayoutWithAnUnknownWidgetStillReads() {
        // A widget kind this build does not know is dropped, not fatal: a layout
        // written by a newer build must not stop an older one from showing.
        val parsed = WidgetGrid.parse("month:0,0,8,6;hologram:8,0,4,6", wide = true)
        assertEquals(1, parsed.size)
        assertEquals(WidgetGrid.Kind.MONTH, parsed[0].kind)
    }

    // -- geometry -----------------------------------------------------------

    @Test
    fun aRectangleIsAFractionOfThePanel() {
        val rect = WidgetGrid.rectOf(WidgetGrid.Widget(WidgetGrid.Kind.MONTH, 0, 0, 6, 4))
        assertEquals(0f, rect.left, 0.0001f)
        assertEquals(0f, rect.top, 0.0001f)
        assertEquals(0.5f, rect.right, 0.0001f)
        assertEquals(0.5f, rect.bottom, 0.0001f)
    }

    @Test
    fun aFullscreenWidgetFillsThePanel() {
        val rect = WidgetGrid.rectOf(
            WidgetGrid.Widget(WidgetGrid.Kind.MONTH, 0, 0, WidgetGrid.COLS, WidgetGrid.ROWS),
        )
        assertEquals(1f, rect.right, 0.0001f)
        assertEquals(1f, rect.bottom, 0.0001f)
    }

    private fun assertNoOverlaps(layout: List<WidgetGrid.Widget>) {
        for (i in layout.indices) {
            for (j in i + 1 until layout.size) {
                val a = layout[i]
                val b = layout[j]
                val overlap = a.col < b.col + b.colSpan && b.col < a.col + a.colSpan &&
                    a.row < b.row + b.rowSpan && b.row < a.row + a.rowSpan
                assertFalse("$a overlaps $b", overlap)
            }
        }
    }
}
