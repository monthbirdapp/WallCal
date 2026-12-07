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
     * DESIGN v1.1 (MONTH_VIEW_DESIGN.md §2–3): a month renders in exactly two
     * forms — five rows or six. A six-row month fills the height at height/6;
     * a five-row month fills it at height/5. Nothing between, no growth cap:
     * on the 1080p reference frame that is the 156.8 / 130.7 px pair the
     * design fixes.
     */
    const val ROWS_TOTAL = 6

    /** Months shorter than this render in the five-row form. */
    const val MIN_SIZED_ROWS = 5

    /**
     * The design canvas this geometry is specified on. Every design-px value
     * below scales by [measure]'s canvas width over this, so another panel
     * gets the same picture proportionally (§9.1: scale, never reflow).
     */
    const val DESIGN_WIDTH = 1920f

    /** Day-number glyph in design px (§4: 30sp, weight 600). */
    const val DAY_TEXT_DESIGN_PX = 30f
    /** Centre of the day numeral from the cell top, design px (§4: 11+22). */
    const val DAY_CENTRE_DESIGN_PX = 33f
    /** Today/selected disc diameter in design px (§4: 43 = 30 x 1.44). */
    const val DISC_DESIGN_PX = 43f

    /** Event chip height / vertical gap / first-chip top, design px (§5). */
    const val CHIP_HEIGHT_DESIGN_PX = 26f
    const val CHIP_GAP_DESIGN_PX = 4f
    const val CHIP_TOP_DESIGN_PX = 52f
    /** Chip title glyph in design px (§5: 16sp; the time prefix is 13sp). */
    const val CHIP_TEXT_DESIGN_PX = 16f
    const val CHIP_TIME_DESIGN_PX = 13f

    /**
     * The grid's design height (§2: 784 px on the 1080 canvas). Fixed-height
     * scheme: the caller sizes the canvas at this height x the design scale
     * regardless of how much room is left, and scrolls whatever does not fit
     * under the weekday header — a month's rows keep the design's 156.8 /
     * 130.7 px instead of being squeezed by the chrome around them.
     */
    const val GRID_HEIGHT_DESIGN_PX = 784f

    /** Day-number size relative to cell width (narrow-cell ceiling). */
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
        /** Event chip height in px (design 26 x scale, floor-fit). */
        val chipH: Float,
        /** Vertical gap between chips, px. */
        val chipGap: Float,
        /** Top of the first chip from the cell top, px. */
        val chipTop: Float,
        /** Chip title glyph size in px; the time prefix is [chipTimePx]. */
        val chipTextPx: Float,
        /** Chip time-prefix glyph size in px. */
        val chipTimePx: Float,
    ) {

        /** Top of [row] in view coordinates. */
        fun rowTop(row: Int): Float = gridTop + row * cellH

        /**
         * How many event chips fit under the day number in this cell
         * (§3: 3 chips on the 5-row form, 2 on the 6-row). Overflow goes to
         * the "+N" corner badge, which spends no row height.
         */
        fun chipCapacity(): Int {
            val room = cellH - chipTop + chipGap
            return (room / (chipH + chipGap)).toInt().coerceIn(0, MAX_LINES)
        }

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
        /**
         * The panel's design scale: screen width over the 1920 design canvas.
         *
         * Defaults to deriving it from [widthPx], which is correct for a
         * full-screen renderer. A view that shares the screen with panes (the
         * two-pane month's left column) must pass the *screen*-derived scale —
         * sizing from its own width would shrink every glyph below the design
         * (the mock is 1:1 on the whole canvas, not on a column).
         */
        designScale: Float = DesignBaseline.designScale(widthPx, heightPx),
    ): Metrics? {
        if (widthPx <= 0 || heightPx <= 0) return null
        if (daysInMonth <= 0) return null

        val usedRows = (leadingBlanks + daysInMonth + COLS - 1) / COLS
        if (usedRows <= 0 || usedRows > ROWS_TOTAL + 1) return null

        val width = widthPx.toFloat()
        val height = heightPx.toFloat()
        // DESIGN §2–3: the grid fills its height in exactly two forms. A
        // four-row February renders in the five-row form (centred), so no
        // month ever invents a third type size.
        val sizedRows = usedRows.coerceAtLeast(MIN_SIZED_ROWS)
        val cellH = height / sizedRows
        val cellW = width / COLS
        val contentH = usedRows * cellH
        // Only the shrunken-in five-row form has leftover: centre it so the
        // gap reads as margin rather than as a missing week.
        val gridTop = if (sizedRows > usedRows) (height - contentH) / 2f else 0f

        // Design-px scale: the whole picture scales with the *screen* width
        // (§9.1), not the pane width — a two-pane month must keep design size.
        val density = densityPx * uiScale
        val textScale = fontScale
        // The glyph wants to be the design's 30 px per scale; the dp floor is
        // still a *preference* clamped inside the cell ceilings — a floor that
        // beat the ceiling is exactly how numerals overlapped on the LX04.
        // uiScale rides along: the display-size picker is a density change.
        val roomy = DAY_TEXT_DESIGN_PX * designScale * textScale * uiScale
        val dayText = roomy
            .coerceAtLeast(min(DAY_TEXT_MIN_DP * density * textScale, roomy))
            .coerceAtMost(cellH * DAY_TEXT_MAX_OF_CELL)
            .coerceAtMost(cellW * DAY_TEXT_MAX_OF_WIDTH)
        // Dot-mode / legacy line size stays derived from the day number.
        val lineText = (dayText * LINE_TEXT_OF_DAY)
            .coerceAtLeast(LINE_TEXT_MIN_DP * density * textScale)
            .coerceAtMost(cellH * 0.32f)
        // Event chips (§5): fixed design heights scaled, floored so the glyph
        // still fits the chip on tiny panels.
        val chipText = (CHIP_TEXT_DESIGN_PX * designScale * textScale * uiScale)
            .coerceAtLeast(min(LINE_TEXT_MIN_DP * density * textScale * uiScale, CHIP_TEXT_DESIGN_PX * designScale * textScale * uiScale))
            .coerceAtMost(cellH * 0.32f)
        val chipTime = chipText * (CHIP_TIME_DESIGN_PX / CHIP_TEXT_DESIGN_PX)
        val chipH = (CHIP_HEIGHT_DESIGN_PX * designScale)
            .coerceAtLeast(chipText * 1.3f)
        val chipGap = CHIP_GAP_DESIGN_PX * designScale
        // The numeral's centre from the cell top: design 33 px, bounded by
        // the cell itself.
        val numberCentre = (DAY_CENTRE_DESIGN_PX * designScale * textScale * uiScale)
            .coerceAtMost(cellH * 0.35f)
            .coerceAtLeast(cellH * 0.10f + dayText * 0.5f)
        // First chip clears the number disc (Ø43). The gap is 2px on purpose:
        // the fixed row (156.8) must hold three chips AND the "… +N" overflow
        // slot, and a wider gap pushed that slot into the next row
        // (反馈 2026-12-06).
        val discR = min(DISC_DESIGN_PX * 0.5f * designScale * textScale * uiScale, cellH * 0.42f)
        val chipTop = (CHIP_TOP_DESIGN_PX * designScale)
            .coerceAtLeast(numberCentre + discR + 2f * designScale)
            .coerceAtMost(cellH - chipH - chipGap)

        return Metrics(
            cellW = cellW,
            cellH = cellH,
            gridTop = gridTop,
            usedRows = usedRows,
            dayTextPx = dayText,
            lineTextPx = lineText,
            // Callers draw the numeral from this offset plus the usual
            // +textSize/3 baseline correction.
            dayBaselineOffset = numberCentre,
            // The discs are the design's 43 px diameter, bounded by the cell:
            // on a short row a full-diameter disc paints over the neighbour.
            selectedRadius = discR,
            todayRingRadius = min(DISC_DESIGN_PX * 0.5f * designScale * textScale * uiScale, cellH * 0.40f),
            dotRadius = (dayText * 0.075f).coerceAtLeast(2.4f),
            chipH = chipH,
            chipGap = chipGap,
            chipTop = chipTop,
            chipTextPx = chipText,
            chipTimePx = chipTime,
        )
    }

    /**
     * How many event lines fit under a day number in [row].
     *
     * DESIGN §3: chips are fixed-height (26 px at design scale), so capacity
     * comes from the chip geometry, not from a text-size multiple. Zero is a
     * valid answer on a short cell: the caller then draws a dot row instead.
     *
     * [row] is accepted but does not affect the result: every row has the same
     * height, so the room below a day number is the same in all of them. It is
     * kept in the signature because callers naturally have a row at hand, and
     * because a future layout with variable rows would need it.
     */
    fun linesThatFit(metrics: Metrics, row: Int): Int = metrics.chipCapacity()
}
