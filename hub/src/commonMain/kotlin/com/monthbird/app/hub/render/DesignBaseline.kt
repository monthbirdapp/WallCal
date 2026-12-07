package com.monthbird.app.hub.render

import kotlin.math.min

/**
 * The design baseline's canvas and the one scaling rule (DESIGN_BASELINE §1/§4).
 *
 * Every renderer derives its picture from [designScale]; no view may compute
 * its own ratio from a raw dimension. The rule is min of both axes on purpose:
 * a non-16:9 panel must shrink to fit its *smaller* axis rather than crop or
 * stretch the other one. The code does not read device density anywhere — the
 * 1920x1080 canvas is the only coordinate system (决策 2026-12-07: 不依赖设备
 * dpi，动态分辨率下由本函数吸收全部差异).
 */
object DesignBaseline {
    const val CANVAS_W = 1920f
    const val CANVAS_H = 1080f

    /** The panel's design scale: <=1 on smaller panels, 1 on the baseline. */
    fun designScale(widthPx: Int, heightPx: Int): Float =
        min(widthPx / CANVAS_W, heightPx / CANVAS_H)
}
