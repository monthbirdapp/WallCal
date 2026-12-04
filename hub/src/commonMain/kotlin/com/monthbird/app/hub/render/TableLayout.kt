package com.monthbird.app.hub.render

import kotlin.math.max
import kotlin.math.min

/**
 * Geometry for a table, as arithmetic — the counterpart to [MonthGridLayout].
 *
 * The two are deliberately separate rather than one grid with a flag. A month
 * grid's shape is fixed by the calendar (seven columns, six rows reserved) and
 * its meaning is a projection: a cell is a *day*, and drawing it says nothing
 * about what is stored. A table's shape is data (rows and columns the household
 * chose) and its meaning *is* the cell: there is no underlying record the cell
 * refers to. That is the whole difference the product rests on, and collapsing
 * them would put a conditional in every line of the month drawer.
 *
 * What they share is the one rule that matters for a wall: neither may derive
 * its numbers inside `onDraw`. Both hand the caller a `Metrics` struct so an
 * Android View, a headless rasteriser and a tap handler all resolve the same
 * rectangle for the same cell.
 */
object TableLayout {

    /**
     * The label column's width as a fraction of the table's width.
     *
     * A timetable's left column holds "第1节" and a meal plan's holds "早餐" —
     * between one and four characters — so it needs less room than a data
     * column with "语文" in it, but not so little that it truncates. Capped in
     * dp below so a wide TV does not get an absurdly wide label column.
     */
    const val LABEL_COL_OF_WIDTH = 0.16f
    const val LABEL_COL_MIN_DP = 56f
    const val LABEL_COL_MAX_DP = 140f

    /** The header row's height as a fraction of a body row's height. */
    const val HEADER_ROW_OF_CELL = 0.72f
    const val HEADER_ROW_MIN_DP = 28f

    /** Cell text size relative to the narrower of cell width and height. */
    const val TEXT_OF_CELL = 0.26f
    const val TEXT_MIN_DP = 12f
    const val TEXT_MAX_OF_WIDTH = 0.34f

    /**
     * The shortest a data row may be, regardless of how many rows there are.
     *
     * Filling the height by dividing it among the rows is right until the
     * answer is "19 px per row": eight periods on a 320 dp panel gave each row
     * less than one line of text, and the row labels stacked into an
     * unreadable column of half-glyphs. Below this floor the table keeps its
     * rows readable and scrolls instead — the View already supports that, and
     * a timetable you can scroll is a timetable; one you cannot read is not.
     */
    const val ROW_MIN_DP = 30f

    /**
     * Padding inside a cell, as a fraction of the cell's smaller side.
     *
     * Text is measured against the cell minus this, so a two-character entry
     * sits inside its box instead of touching the rule.
     */
    const val CELL_PAD_OF_CELL = 0.10f

    /**
     * Pixel geometry of a whole table.
     *
     * @param labelW  width of the left label column
     * @param headerH height of the top label row
     * @param cellW   width of one data column
     * @param cellH   height of one data row
     * @param textPx  data-cell text size
     * @param labelTextPx label-column text size (one step smaller)
     */
    data class Metrics(
        val labelW: Float,
        val headerH: Float,
        val cellW: Float,
        val cellH: Float,
        val textPx: Float,
        val labelTextPx: Float,
        /** Left edge of column 0's *data* area; label column is to its left. */
        val gridLeft: Float,
        /** Top of row 0's data area; header row is above it. */
        val gridTop: Float,
        val rows: Int,
        val cols: Int,
    ) {

        /** Total height the table occupies, header included. */
        val totalH: Float get() = headerH + cellH * rows

        /** Total width the table occupies, label column included. */
        val totalW: Float get() = labelW + cellW * cols

        /** Rect of a data cell, in view coordinates. */
        fun cellRect(row: Int, col: Int): Cell? {
            if (row < 0 || row >= rows || col < 0 || col >= cols) return null
            return Cell(
                row = row,
                col = col,
                left = gridLeft + col * cellW,
                top = gridTop + row * cellH,
                width = cellW,
                height = cellH,
            )
        }

        /** Rect of column [col]'s header label, or null when out of range. */
        fun colHeaderRect(col: Int): Cell? {
            if (col < 0 || col >= cols) return null
            return Cell(
                row = -1,
                col = col,
                left = gridLeft + col * cellW,
                top = gridTop - headerH,
                width = cellW,
                height = headerH,
            )
        }

        /** Rect of row [row]'s header label, or null when out of range. */
        fun rowHeaderRect(row: Int): Cell? {
            if (row < 0 || row >= rows) return null
            return Cell(
                row = row,
                col = -1,
                left = 0f,
                top = gridTop + row * cellH,
                width = labelW,
                height = cellH,
            )
        }

        /** Data cell under a point, or null in the label column/header. */
        fun cellAt(x: Float, y: Float): Cell? {
            if (x < gridLeft || y < gridTop) return null
            val col = ((x - gridLeft) / cellW).toInt()
            val row = ((y - gridTop) / cellH).toInt()
            return cellRect(row, col)
        }
    }

    data class Cell(
        /** -1 for a column header. */
        val row: Int,
        /** -1 for a row header. */
        val col: Int,
        val left: Float,
        val top: Float,
        val width: Float,
        val height: Float,
    )

    /**
     * @param widthPx  canvas width
     * @param heightPx canvas height
     * @param rows     data rows, at least 1
     * @param cols     data columns, at least 1
     * @param densityPx display density
     * @param uiScale  whole-UI multiplier
     * @param fontScale user font multiplier
     * @return null for a zero-sized canvas or a table with no cells
     */
    fun measure(
        widthPx: Int,
        heightPx: Int,
        rows: Int,
        cols: Int,
        densityPx: Float,
        uiScale: Float,
        fontScale: Float,
    ): Metrics? {
        if (widthPx <= 0 || heightPx <= 0) return null
        if (rows <= 0 || cols <= 0) return null

        val width = widthPx.toFloat()
        val height = heightPx.toFloat()
        val density = densityPx * uiScale

        // The label column is a share of the width with dp floors and a ceiling:
        // an 8-column timetable on a 1920 panel would otherwise give its label
        // column 300 px for "第1节".
        val labelW = (width * LABEL_COL_OF_WIDTH)
            .coerceAtLeast(LABEL_COL_MIN_DP * density * fontScale)
            .coerceAtMost(
                min(LABEL_COL_MAX_DP * density * fontScale, width * 0.28f)
            )
        val dataW = (width - labelW).coerceAtLeast(1f)
        val cellW = dataW / cols

        // The header row is sized from the body row, and the body rows fill
        // what is left after it. Solving for cellH directly keeps the header at
        // its fraction rather than taking a slice off each row.
        val headerFactor = HEADER_ROW_OF_CELL
        // The height the table wants, which may exceed the canvas. Callers
        // distinguish the two with `totalH > heightPx` and scroll.
        val minCellH = ROW_MIN_DP * density * fontScale
        val tallestFit = height / (rows + headerFactor)
        val bodyH = maxOf(tallestFit, minCellH)
        var cellH = bodyH
        var headerH = bodyH * headerFactor
        // A 12-row table on a short panel would give rows below the header
        // minimum; the header gives way rather than the data, because the data
        // is what someone put there.
        if (headerH < HEADER_ROW_MIN_DP * density * fontScale) {
            headerH = HEADER_ROW_MIN_DP * density * fontScale
            cellH = maxOf((height - headerH) / rows, minCellH).coerceAtLeast(1f)
        }

        val textPx = min(cellH * TEXT_OF_CELL, cellW * TEXT_OF_CELL)
            .coerceAtLeast(TEXT_MIN_DP * density * fontScale)
            .coerceAtMost(cellW * TEXT_MAX_OF_WIDTH)
        // The label column's own text is one step down: it names the row, it is
        // not the content.
        val labelTextPx = (textPx * 0.85f).coerceAtLeast(TEXT_MIN_DP * density * fontScale * 0.85f)

        return Metrics(
            labelW = labelW,
            headerH = headerH,
            cellW = cellW,
            cellH = cellH,
            textPx = textPx,
            labelTextPx = labelTextPx,
            gridLeft = labelW,
            gridTop = headerH,
            rows = rows,
            cols = cols,
        )
    }

    /**
     * Vertical centring offset, so a table shorter than its canvas sits centred
     * rather than pinned to the top.
     *
     * A timetable with three data rows on a 800 px panel leaves 600 px of paper
     * below it; drawing it against the top edge reads as a rendering failure.
     */
    fun verticalOffset(metrics: Metrics, heightPx: Int): Float {
        val slack = heightPx - metrics.totalH
        return if (slack > 0f) slack / 2f else 0f
    }

    /** Horizontal offset for the same reason, against a narrower table. */
    fun horizontalOffset(metrics: Metrics, widthPx: Int): Float {
        val slack = widthPx - metrics.totalW
        return if (slack > 0f) slack / 2f else 0f
    }
}
