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
}
