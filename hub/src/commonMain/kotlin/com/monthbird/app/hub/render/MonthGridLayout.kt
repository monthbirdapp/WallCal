package com.monthbird.app.hub.render

import kotlin.math.min

/**
 * Geometry for the month grid, as arithmetic.
 *
 * This was inside `MonthGridView.onDraw`, entangled with `Paint` and a
 * `Canvas`. It is pure layout: given a canvas size, a month and a scaling
 * factor, every number is determined. Pulling it out buys three things that
 * matter more than tidiness:
 *
 *  - it can be **unit tested** on the JVM, at every panel size, without
 *    inflating an Android view or taking a screenshot;
 *  - a rasteriser that is not Android (the headless hub, an e-ink client, a
 *    firmware) can lay out the same grid without re-deriving the rules;
 *  - a divergence between two renderers becomes a failing assertion rather
 *    than "the wall and the preview look slightly different".
 *
 * The rules themselves are unchanged, including the two odd-looking constants
 * below; each carries the reason it exists.
 */
object MonthGridLayout {

    /** Days per week. Fixed by the calendar, not a style choice. */
    const val COLS = 7

    /**
     * The grid always reserves six row heights. A five-row month therefore
     * gets 12% taller cells rather than a jump in glyph size when the month
     * changes — the wall must not reflow between months.
     */
    const val ROWS_TOTAL = 6

    /** A five-row month grows at most this much over the six-row pitch. */
    const val MAX_ROW_GROWTH = 1.12f

    /** Day-number size relative to cell height. */
    const val DAY_TEXT_OF_HEIGHT = 0.24f
    /** Day-number size relative to cell width. */
    const val DAY_TEXT_OF_WIDTH = 0.30f
    /**
     * Floor in dp, applied after the density and font multipliers.
     *
     * A *preference*, not a hard floor: it is clamped so the glyph can never be
     * taller than the cell it sits in. On a 533x320 dp panel a six-row month
     * leaves ~16 dp per row, and an 18 dp numeral is 12% taller than its cell —
     * which is exactly how the day numbers came to overlap each other on a
     * small landscape panel.
     */
    const val DAY_TEXT_MIN_DP = 18f

    /**
     * The tallest a day numeral may be relative to its cell.
     *
     * Below 1.0 on purpose: the number sits above up to three event lines, and
     * a glyph that fills the whole cell leaves no room to distinguish them. At
     * this ratio a numeral is comfortably readable and still leaves a line of
     * air under it.
     */
    const val DAY_TEXT_MAX_OF_CELL = 0.55f
    /** Ceiling relative to cell width: a narrow cell must not look crowded. */
    const val DAY_TEXT_MAX_OF_WIDTH = 0.40f

    /** Event-line size relative to the day number. */
    const val LINE_TEXT_OF_DAY = 0.62f
    /** Event-line floor in dp. */
    const val LINE_TEXT_MIN_DP = 11f
    /** Line spacing as a multiple of line text size. */
    const val LINE_SPACING = 1.15f
    /** Never draw more than three event lines under a day number. */
    const val MAX_LINES = 3

    /**
     * A cell's geometry plus every derived size.
     *
     * Pixel units throughout: callers have already resolved density and the
     * UI scale, so nothing here multiplies by them again. Two renderers that
     * both take this struct cannot disagree about what "cell width" means.
     */
    data class Metrics(
        val cellW: Float,
        val cellH: Float,
        /** Top of row zero. Non-zero when a short month is vertically centred. */
        val gridTop: Float,
        /** Rows the month actually occupies, 4..6. */
        val usedRows: Int,
        /** Day-number text size in px. */
        val dayTextPx: Float,
        /** Event-line text size in px. */
        val lineTextPx: Float,
        /** Baseline offset of a day number from the top of its row. */
        val dayBaselineOffset: Float,
        /** Radius of the selected-day fill. */
        val selectedRadius: Float,
        /** Radius of the today ring. */
        val todayRingRadius: Float,
        /** Radius of a feed-colour dot. */
        val dotRadius: Float,
    ) {

        /** Top of [row] in view coordinates. */
        fun rowTop(row: Int): Float = gridTop + row * cellH

        /** Cell rect for a day, or null for a leading/trailing blank. */
        fun cellFor(day: Int, leadingBlanks: Int, daysInMonth: Int): Cell? {
            val index = leadingBlanks + day - 1
            if (index < 0) return null
            val row = index / COLS
            if (row >= usedRows) return null
            val col = index % COLS
            if (day < 1 || day > daysInMonth) return null
            return Cell(
                col = col,
                row = row,
                left = col * cellW,
                top = rowTop(row),
                width = cellW,
                height = cellH,
            )
        }
    }

    data class Cell(
        val col: Int,
        val row: Int,
        val left: Float,
        val top: Float,
        val width: Float,
        val height: Float,
    )

    /**
     * @param widthPx   canvas width
     * @param heightPx  canvas height
     * @param leadingBlanks days before the 1st in the first row
     * @param daysInMonth 28..31
     * @param densityPx  display density (dp → px)
     * @param uiScale    whole-UI multiplier from the display-size picker
     * @param fontScale  user font multiplier
     * @return null for a zero-sized canvas or an impossible month
     */
    fun measure(
        widthPx: Int,
        heightPx: Int,
        leadingBlanks: Int,
        daysInMonth: Int,
        densityPx: Float,
        uiScale: Float,
        fontScale: Float,
    ): Metrics? {
        if (widthPx <= 0 || heightPx <= 0) return null
        if (daysInMonth <= 0) return null

        val usedRows = (leadingBlanks + daysInMonth + COLS - 1) / COLS
        if (usedRows <= 0 || usedRows > ROWS_TOTAL + 1) return null

        val width = widthPx.toFloat()
        val height = heightPx.toFloat()
        val pitch = height / ROWS_TOTAL
        // A cell may be at most 12% taller than the six-row pitch, so a short
        // month gets comfortable cells but never a different type size.
        val cellH = min(height / usedRows, pitch * MAX_ROW_GROWTH)
        val cellW = width / COLS
        val contentH = usedRows * cellH
        // Centre a five-row month so the leftover reads as margin rather than
        // as a missing week.
        val gridTop = if (usedRows < ROWS_TOTAL) (height - contentH) / 2f else 0f

        val density = densityPx * uiScale
        // Size in density-independent pixels, not as a screen fraction: a
        // 1920x1080 TV must not shrink the day number to 13sp.
        //
        // The cell-derived sizes are computed first and the dp floor is applied
        // *inside* a ceiling taken from the cell, then the width ceiling closes
        // over it. Order matters: applying the floor last is what let an 18 dp
        // numeral overflow a 16 dp row on a small landscape panel, and the two
        // cores of this bug were the floor and the missing cell ceiling.
        val roomy = min(cellH * DAY_TEXT_OF_HEIGHT, cellW * DAY_TEXT_OF_WIDTH)
        val dayText = roomy
            .coerceAtLeast(DAY_TEXT_MIN_DP * density * fontScale)
            .coerceAtMost(cellH * DAY_TEXT_MAX_OF_CELL)
            .coerceAtMost(cellW * DAY_TEXT_MAX_OF_WIDTH)
        // Lines may not exceed what the cell can hold either: an 11 dp line on a
        // 16 dp cell pushes the second one out of the row.
        val lineText = (dayText * LINE_TEXT_OF_DAY)
            .coerceAtLeast(LINE_TEXT_MIN_DP * density * fontScale)
            .coerceAtMost(cellH * 0.32f)

        return Metrics(
            cellW = cellW,
            cellH = cellH,
            gridTop = gridTop,
            usedRows = usedRows,
            dayTextPx = dayText,
            lineTextPx = lineText,
            // The number sits near the top of the cell so event lines stack
            // underneath; a bare centred number leaves the grid empty.
            dayBaselineOffset = cellH * 0.10f + dayText * 0.5f,
            // The highlight discs are derived from the *rendered* glyph and
            // then bounded by the cell: a 0.95x disc around an 18 dp numeral is
            // 17 dp of radius in a 16 dp row, which paints over the row above.
            selectedRadius = min(dayText * 0.95f, cellH * 0.42f),
            todayRingRadius = min(dayText * 0.88f, cellH * 0.40f),
            dotRadius = (dayText * 0.075f).coerceAtLeast(2.4f),
        )
    }

    /**
     * How many event lines fit under a day number in [row].
     *
     * Zero is a valid answer on a short cell: the caller then draws a dot row
     * instead of titles. The cap keeps a cell from becoming a paragraph.
     *
     * [row] is accepted but does not affect the result: every row has the same
     * height, so the room below a day number is the same in all of them. It is
     * kept in the signature because callers naturally have a row at hand, and
     * because a future layout with variable rows would need it.
     */
    fun linesThatFit(metrics: Metrics, row: Int): Int {
        // Measured from the cell's own top, not the view's: mixing the two
        // would make a vertically centred short month report different room
        // than a full one, which is exactly the kind of drift this class
        // exists to prevent.
        val firstBaselineInCell = metrics.dayBaselineOffset +
            metrics.dayTextPx * 0.62f + metrics.lineTextPx * LINE_SPACING
        val room = metrics.cellH - metrics.lineTextPx * 0.4f - firstBaselineInCell
        val fit = 1 + (room / (metrics.lineTextPx * LINE_SPACING)).toInt()
        return fit.coerceIn(0, MAX_LINES)
    }
}
