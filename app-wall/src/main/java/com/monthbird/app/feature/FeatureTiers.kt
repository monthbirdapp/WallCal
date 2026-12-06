// GENERATED FILE — do not edit.
// Source: docs/features.json (run tools/gen_manual.py).
package com.monthbird.app.feature

/**
 * Feature tiers, generated from the feature catalog. Pro gating should
 * read this map through LicenseRepository when billing lands.
 */
object FeatureTiers {
    val FREE: Set<String> = setOf(
        "month_view",
        "week_view",
        "year_view",
        "timeline_view",
        "view_switch",
        "swipe_nav",
        "status_bar",
        "feeds",
        "auto_refresh",
        "sync_errors",
        "event_detail",
        "reminders",
        "skins",
        "display_language",
        "display_size",
        "privacy_policy",
        "feedback",
        "about_help",
        "screensaver",
        "screensaver_video",
        "weather",
        "message_board",
        "pairing",
        "brightness_keepscreen",
        "wizard",
        "role_switch",
        "i18n",
        "crash_log",
        "controller_discovery",
        "controller_remote_settings",
        "controller_feeds",
        "controller_connection",
        "local_events",
        "offline_sync",
        "calendar_visibility",
        "countdowns",
        "photo_push",
        "motion_modes",
        "inapp_gestures",
        "touch_targets",
        "press_feedback",
        "connectivity_status",
        "remote_display",
        "remote_tap",
        "scene_stream",
        "state_memory",
        "panel_orientation",
        "sleep",
        "holiday_presets",
        "capabilities",
        "self_check",
        "auto_location",
        "touch_feedback",
        "table_grid",
        "table_edit",
        "table_protocol",
        "checklists",
        "voice_briefing",
        "assistant",
        "home_widgets",
        "voice_input",
        "alarm_alert",
        "mirror_sync",
        "hub_relay",
        "shell_nav",
    )

    val PRO: Set<String> = setOf(
    )

    fun isPro(featureId: String): Boolean = featureId in PRO
}
