package com.monthbird.app.hub.lan

/**
 * Values the wire protocol allows, independent of how any host renders them.
 *
 * These belong to the hub because a controller and a display must agree on the
 * accepted set. The UI layer maps them onto its own types; it does not define
 * them, or a headless host could not validate a request at all.
 */
object HubProtocol {
    val SKINS = setOf("classic", "mono")
    val FONT_SCALES = setOf("0.85", "1.0", "1.15", "1.3")
    val MOTION = setOf("", "speed", "balanced", "comfort")
    val WEEK_START = setOf("", "monday", "sunday")
    val LANGUAGES = setOf("", "en", "zh-CN")

    /**
     * Frame occlusion limits, in dp. The upper bound is not a style choice:
     * beyond ~96 dp a four-edge inset leaves no drawable area on the smallest
     * supported panel, so a value above it is a typo rather than a layout.
     */
    const val MAX_EDGE_DP = 96

    /**
     * What an unconfigured wall reports: nothing.
     *
     * Matches `EdgeInsets.Default` in the app's design tokens; the two are
     * asserted equal by a unit test because the hub is a data layer and must
     * not import Compose types.
     *
     * Zero rather than 24 dp: occlusion is a property of one piece of frame
     * hardware, not of the product, and a 24 dp default cost 25% of the height
     * on an 800x480 panel. A frame that really covers 20 dp sets its own value
     * once, per device — which is what the setting is for.
     */
    val DEFAULT_EDGE_INSETS = listOf(0, 0, 0, 0)
}
