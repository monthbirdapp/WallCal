package com.monthbird.app.hub.settings

import kotlin.math.abs

/**
 * The bars' three height tiers (BAR_HEIGHT_MODES §1): discrete by design —
 * continuous sliders produce half-height states no tier can be regression-
 * tested against. Values are DESIGN PX (DESIGN_BASELINE); renderers convert
 * with designPx / DesignBaseline.designScale, never with device density.
 */
object BarTiers {
    /** Status bar heights in design px: compact / normal / relaxed. */
    val STATUS = intArrayOf(56, 72, 96)

    /** Nav bar heights in design px: compact / normal / relaxed. */
    val NAV = intArrayOf(72, 88, 112)

    /** The tier index whose value is closest to [v] (snap for legacy writes). */
    fun nearestIndex(v: Int, tiers: IntArray): Int {
        var best = 0
        for (i in tiers.indices) {
            if (abs(tiers[i] - v) < abs(tiers[best] - v)) best = i
        }
        return best
    }

    fun snap(v: Int, tiers: IntArray): Int = tiers[nearestIndex(v, tiers)]

    // ---- per-tier element bases (§2.1; fontScale=1.0, designScale=1.0) ----
    // Renderers: text  = T0[i] * fontScale        (linear)
    //            icon = I0[i] * sqrt(fontScale)    (root — 1.30 must fit 88)
    //            then through designPx / DesignBaseline.designScale.
    // Hit boxes never shrink below 48dp (§2.2 line 1).
    val HOME_ICON = intArrayOf(44, 56, 64)
    val HOME_PRESS = intArrayOf(56, 64, 72)
    val PILL_W = intArrayOf(64, 76, 88)
    val PILL_H = intArrayOf(52, 62, 72)
    val BADGE = intArrayOf(16, 18, 20)
    val BADGE_EDIT = intArrayOf(20, 22, 24)
    val SLOT_W = intArrayOf(56, 64, 76)
    val SLOT_ICON = intArrayOf(36, 44, 52)
    val SLOT_PRESS = intArrayOf(48, 64, 72)
    // NAVBAR_CONTENT §7 (v1.6): the right anchor block 152/176/208.
    val NAV_INFO_W = intArrayOf(152, 176, 208)
    val NAV_INFO_H = intArrayOf(40, 40, 48)

    val STATUS_TIME = intArrayOf(19, 22, 26)
    val STATUS_DATE = intArrayOf(13, 15, 18)
    val STATUS_WX_ICON = intArrayOf(18, 22, 26)
    val STATUS_SLOT = intArrayOf(36, 44, 52)
    val STATUS_PAD_V = intArrayOf(6, 8, 10)

    /** Capsule corner radius: §2.1 "高度 × 0.29 取整". */
    fun pillRadius(tier: Int): Int = PILL_H[tier] * 29 / 100
}
