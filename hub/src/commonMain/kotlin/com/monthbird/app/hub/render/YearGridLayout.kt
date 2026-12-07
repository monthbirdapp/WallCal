package com.monthbird.app.hub.render

/**
 * Geometry for the year view's 4x3 mini-month board, as arithmetic — the same
 * pattern as [MonthGridLayout]: pure numbers, JVM-testable, shareable with a
 * non-Android rasteriser.
 *
 * Every design-px constant below was set on device (反馈 2026-12-06) and each
 * carries the reason it exists. Pixel units in [Metrics]: callers have already
 * resolved density and the UI scale, so nothing here multiplies by them again.
 */
object YearGridLayout {

    /** Mini months per row / rows on the landscape reference frame. */
    const val COLS = 4
    const val ROWS = 3

    /** Design canvas, shared with the month grid. */
    const val DESIGN_WIDTH = 1920f

    /** Month label glyph and its band height, design px. */
    const val LABEL_DESIGN_PX = 26f
    const val LABEL_H_DESIGN_PX = 40f

    /** Weekday-initial strip: band height and glyph, design px. */
    const val HEADER_H_DESIGN_PX = 20f
    const val HEADER_TEXT_DESIGN_PX = 12f

    /** Day-number glyph, design px. */
    const val DAY_TEXT_DESIGN_PX = 16f

    /**
     * One mini-week's vertical pitch, design px.
     *
     * The row must hold the numeral AND its dot row without bleeding into the
     * next numeral (26 px pitch put December's dots on top of the next week's
     * numbers on device). The board can afford taller — cards breathe.
     */
    const val MINI_ROW_H_DESIGN_PX = 36f

    /** Air between a card's last week row and the next card, design px. */
    const val CARD_BOTTOM_GAP_DESIGN_PX = 8f

    /** Today disc radius relative to the day numeral (month uses 43/30). */
    const val TODAY_DISC_OF_DAY = 0.75f

    /** Feed-dot radius, design px. */
    const val DOT_R_DESIGN_PX = 2.5f

    /** Horizontal gutter around a mini grid's numeral columns, of day text. */
    const val GRID_INSET_OF_DAY = 0.8f

    /**
     * A card board's full derived geometry in px.
     */
    data class Metrics(
        val cellW: Float,
        val cardH: Float,
        /** Total content height = [ROWS] x [cardH]; a shorter viewport scrolls. */
        val contentH: Float,
        val labelH: Float,
        val headerH: Float,
        val headerText: Float,
        val miniRowH: Float,
        val dayText: Float,
        val labelSize: Float,
        val dotR: Float,
        /** The design scale actually applied (screen width / 1920, x uiScale). */
        val designScale: Float,
    ) {
        /** Mini-grid numeral columns start this far inside the card. */
        fun gridInset(): Float = dayText * GRID_INSET_OF_DAY

        /** Numeral column width once the inset is removed. */
        fun numColW(): Float = (cellW - gridInset() * 2f) / 7f

        /** Top of the mini grid inside a card (below label + weekday strip). */
        fun gridTopFromCardTop(): Float = labelH + headerH

        /** Weekday-initial baseline from the card top. */
        fun headerBaselineFromCardTop(): Float = labelH + headerH * 0.8f

        /** Month label baseline from the card top. */
        fun labelBaselineFromCardTop(): Float = labelH * 0.7f

        /** Today disc radius in px. */
        fun todayDiscR(): Float = dayText * TODAY_DISC_OF_DAY

        /** Card top for [row]. */
        fun cardTop(row: Int): Float = row * cardH
    }

    /**
     * @param widthPx   canvas width
     * @param heightPx  viewport height (content may exceed it → scroll)
     * @param uiScale   whole-UI multiplier from the display-size picker
     * @param fontScale user font multiplier
     * @param designScale screen-width / 1920; defaults derived from [widthPx]
     */
    fun measure(
        widthPx: Int,
        heightPx: Int,
        uiScale: Float = 1f,
        fontScale: Float = 1f,
        designScale: Float = widthPx / DESIGN_WIDTH,
    ): Metrics? {
        if (widthPx <= 0 || heightPx <= 0) return null
        val s = designScale * uiScale
        val fs = fontScale
        val cellW = widthPx / COLS.toFloat()
        val dayText = DAY_TEXT_DESIGN_PX * s * fs
        val miniRowH = MINI_ROW_H_DESIGN_PX * s * fs
        val labelH = LABEL_H_DESIGN_PX * s * fs
        val headerH = HEADER_H_DESIGN_PX * s * fs
        val cardH = labelH + headerH + 6 * miniRowH + CARD_BOTTOM_GAP_DESIGN_PX * s
        return Metrics(
            cellW = cellW,
            cardH = cardH,
            contentH = ROWS * cardH,
            labelH = labelH,
            headerH = headerH,
            headerText = HEADER_TEXT_DESIGN_PX * s * fs,
            miniRowH = miniRowH,
            dayText = dayText,
            labelSize = LABEL_DESIGN_PX * s * fs,
            dotR = DOT_R_DESIGN_PX * s * fs,
            designScale = s,
        )
    }
}
