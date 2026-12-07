package com.monthbird.app.hub.settings

import com.monthbird.app.hub.lan.ViewMode
import com.monthbird.app.hub.lan.WireMap
import dcc.v0.HubApi

/**
 * The one place a proto field name meets a catalog id.
 *
 * Split from [SettingsCatalog] so the catalog stays a table of facts and this
 * file stays the adapter: adding a setting touches one row there and one line
 * here, instead of a new `if (hasX())` in the route, a new assignment in
 * `/status`, and a new member on the store interface.
 *
 * Both directions are written out rather than generated. A reflective mapping
 * over the descriptor would be shorter and would also make a renamed field
 * compile, silently routing a write nowhere — the failure this whole exercise
 * exists to prevent. Three explicit lines that fail loudly beat a clever loop
 * that fails quietly.
 */
object SettingsWire {

    /** Reads a `DesiredSettings`/`DesiredDisplay` write into catalog ids. */
    fun fromDesired(
        settings: HubApi.DesiredSettings,
        display: HubApi.DesiredDisplay? = null,
    ): Map<String, String> = buildMap {
        if (settings.hasKeepScreenOn()) put("keep_screen_on", settings.keepScreenOn.str())
        if (settings.hasBrightness()) put("brightness", settings.brightness.str())
        if (settings.hasViewMode()) put("view_mode", WireMap.viewModeName(settings.viewMode))
        if (settings.hasSkin()) {
            // Lowercase and a blank-means-classic fallback live here, not in the
            // route: the wire is where a Name could arrive with odd casing.
            put("skin", settings.skin.lowercase().ifEmpty { "classic" })
        }
        if (settings.hasRemindersEnabled()) put("reminders", settings.remindersEnabled.str())
        if (settings.hasScreensaver()) put("screensaver", settings.screensaver.str())
        if (settings.hasScreensaverIntervalS()) {
            put("ss_interval_s", settings.screensaverIntervalS.str())
        }
        if (settings.hasScreensaverIdleMin()) {
            put("ss_idle_min", settings.screensaverIdleMin.str())
        }
        if (settings.hasScreensaverMode()) {
            put("ss_mode", WireMap.screensaverMode(settings.screensaverMode))
        }
        if (settings.hasScreensaverVideo()) {
            put("ss_video", settings.screensaverVideo.str())
        }
        if (settings.hasSleepEnabled()) put("sleep_enabled", settings.sleepEnabled.str())
        if (settings.hasSleepAfterMin()) put("sleep_after_min", settings.sleepAfterMin.str())
        if (settings.hasSleepBrightness()) {
            put("sleep_brightness", settings.sleepBrightness.str())
        }
        if (settings.hasRotation()) put("rotation", settings.rotation.lowercase())
        if (settings.hasNavHeight()) put("nav_height", settings.navHeight.str())
        if (settings.hasStatusBarHeight()) put("status_bar_height", settings.statusBarHeight.str())
        if (settings.hasNavGap()) put("nav_gap", settings.navGap.str())
        if (settings.hasNavApplistSlot()) put("nav_applist_slot", settings.navApplistSlot.str())
        if (settings.hasNavNextupSource()) {
            put("nav_nextup_source", settings.navNextupSource.lowercase())
        }
        if (settings.hasSsClockPos()) put("ss_clock_pos", settings.ssClockPos.trim())
        if (settings.hasNavNextupItem()) put("nav_nextup_item", settings.navNextupItem.trim())
        if (settings.hasWeekMode()) put("week_mode", settings.weekMode.lowercase())
        if (settings.hasNavNextupSource()) {
            put("nav_nextup_source", settings.navNextupSource.lowercase())
        }
        if (settings.hasCurrentUser()) put("current_user", settings.currentUser.trim())
        if (settings.hasHomeMode()) put("home_mode", settings.homeMode)
        if (settings.hasAgendaCollapsed()) put("agenda_collapsed", settings.agendaCollapsed.str())
        if (settings.hasMonthSwipeAnim()) put("month_swipe_anim", settings.monthSwipeAnim.str())
        if (settings.hasTapSound()) put("tap_sound", settings.tapSound.str())
        if (settings.hasTapVolume()) put("tap_volume", settings.tapVolume.str())
        if (settings.hasTapHaptic()) put("tap_haptic", settings.tapHaptic.str())
        if (settings.hasAutoTimezone()) put("auto_timezone", settings.autoTimezone.str())
        if (settings.hasAutoLocation()) put("auto_location", settings.autoLocation.str())
        // Coordinates arrive as doubles and store as their text form — the one
        // storage shape every backend already agrees on.
        if (settings.hasWeatherCity()) put("weather_city", settings.weatherCity.trim())
        if (settings.hasWeatherLat()) put("weather_lat", settings.weatherLat.toString())
        if (settings.hasWeatherLon()) put("weather_lon", settings.weatherLon.toString())
        if (settings.hasVideoTranscodeFrom()) {
            put("ss_video_transcode_from", settings.videoTranscodeFrom)
        }
        if (settings.hasVoiceBriefing()) put("voice_briefing", settings.voiceBriefing.str())
        if (settings.hasVoiceHour()) put("voice_hour", settings.voiceHour.toString())
        if (settings.hasVoiceIncludeTasks()) {
            put("voice_include_tasks", settings.voiceIncludeTasks.str())
        }
        if (settings.hasVoiceProvider()) put("voice_provider", settings.voiceProvider)
        if (settings.hasVoiceRemoteEndpoint()) {
            put("voice_remote_endpoint", settings.voiceRemoteEndpoint)
        }
        if (settings.hasAssistantEndpoint()) put("assistant_endpoint", settings.assistantEndpoint)
        if (settings.hasAssistantModel()) put("assistant_model", settings.assistantModel)
        if (settings.hasAssistantSkill()) put("assistant_skill", settings.assistantSkill)
        if (settings.hasHomeLayout()) put("home_layout", settings.homeLayout)
        if (settings.hasMirrorHub()) put("mirror_hub", settings.mirrorHub.trim())
        if (settings.hasMirrorTier()) put("mirror_tier", settings.mirrorTier.lowercase())
        if (settings.hasRenderNode()) put("render_node", settings.renderNode.trim())
        if (settings.hasVoiceWake()) put("voice_wake", settings.voiceWake.str())
        if (settings.hasVoiceWakePhrases()) {
            put("voice_wake_phrases", settings.voiceWakePhrases.trim())
        }
        if (settings.hasAlarmFullscreen()) put("alarm_fullscreen", settings.alarmFullscreen.str())
        if (settings.hasAlarmRepeatMin()) put("alarm_repeat_min", settings.alarmRepeatMin.toString())
        if (settings.hasAlarmSnoozeMin()) put("alarm_snooze_min", settings.alarmSnoozeMin.toString())
        // Write-only: accepted on the way in, never reported back, so a key
        // does not travel to every controller that asks for /status.
        if (settings.hasVoiceRemoteKey()) put("voice_remote_key", settings.voiceRemoteKey)
        if (settings.hasAssistantKey()) put("assistant_key", settings.assistantKey)

        if (display != null) putAll(fromDesiredDisplay(display))
    }

    private fun fromDesiredDisplay(d: HubApi.DesiredDisplay): Map<String, String> = buildMap {
        if (d.hasFontScale()) put("font_scale", d.fontScale)
        if (d.hasUiScale()) {
            // Normalized so "2" and "2.0" store identically; the catalog's check
            // only bounds the number, it does not pick a spelling.
            put("ui_scale", d.uiScale.toFloatOrNull()?.toString() ?: d.uiScale)
        }
        if (d.hasLanguage()) put("language", d.language)
        if (d.hasTimezone()) put("timezone", d.timezone.trim())
        if (d.hasClock24()) put("clock_24", d.clock24.str())
        if (d.hasWeekStart()) put("week_start", d.weekStart)
        if (d.hasTempUnit()) put("temp_unit", d.tempUnit)
        if (d.hasMotion()) put("motion", d.motion)
        if (d.hasTableId()) put("table_id", d.tableId.trim())
        if (d.hasChecklistId()) put("checklist_id", d.checklistId.trim())
        if (d.hasEdgeLeft() || d.hasEdgeTop() || d.hasEdgeRight() || d.hasEdgeBottom()) {
            // Edge insets are a partial update: only the edges present are
            // replaced. The packed record is emitted as overrides so the caller
            // can overlay it on the current value rather than resetting the
            // other three.
            put(EDGE_OVERRIDES, encodeEdges(d))
        }
    }

    /**
     * The one id that is not a plain value.
     *
     * Edge insets are stored as one "l,t,r,b" record but arrive as four optional
     * fields, any subset of which may be present. Encoding the overrides under
     * their own pseudo-id keeps [fromDesired] honest about "what the request
     * asked for" and leaves the decision to merge to the route, which is the
     * only place that can read the current value.
     */
    const val EDGE_OVERRIDES = "@edge_overrides"

    /** "l,t,r,b" for the edges present, with the absent ones as the marker "-". */
    private fun encodeEdges(d: HubApi.DesiredDisplay): String = listOf(
        if (d.hasEdgeLeft()) d.edgeLeft.toString() else "-",
        if (d.hasEdgeTop()) d.edgeTop.toString() else "-",
        if (d.hasEdgeRight()) d.edgeRight.toString() else "-",
        if (d.hasEdgeBottom()) d.edgeBottom.toString() else "-",
    ).joinToString(",")

    /** Parses [EDGE_OVERRIDES] into index → value. */
    fun edgeOverrides(raw: String): Map<Int, Int> =
        raw.split(',').mapIndexedNotNull { index, part ->
            part.trim().toIntOrNull()?.let { index to it }
        }.toMap()

    /** Applies catalog values to a `ReportedState` builder. */
    fun applyReported(
        builder: HubApi.ReportedState.Builder,
        displayBuilder: HubApi.DisplayState.Builder,
        values: Map<String, String>,
    ) {
        fun get(id: String) = values[id] ?: SettingsCatalog.default(id)

        builder
            .setKeepScreenOn(get("keep_screen_on").toBoolean())
            .setBrightness(get("brightness").toIntOrNull() ?: 100)
            .setViewMode(WireMap.viewMode(ViewMode.from(get("view_mode").uppercase())))
            .setSkin(get("skin"))
            .setRemindersEnabled(get("reminders").toBoolean())
            .setScreensaver(get("screensaver").toBoolean())
            .setScreensaverIntervalS(get("ss_interval_s").toIntOrNull() ?: 300)
            .setScreensaverIdleMin(get("ss_idle_min").toIntOrNull() ?: 5)
            .setScreensaverMode(WireMap.screensaverMode(get("ss_mode")))
            .setScreensaverVideo(get("ss_video").toBoolean())
            .setSleepEnabled(get("sleep_enabled").toBoolean())
            .setSleepAfterMin(get("sleep_after_min").toIntOrNull() ?: 30)
            .setSleepBrightness(get("sleep_brightness").toIntOrNull() ?: 0)
            .setRotation(get("rotation"))
            .setNavHeight(
                com.monthbird.app.hub.settings.BarTiers.snap(
                    get("nav_height").toIntOrNull() ?: 88,
                    com.monthbird.app.hub.settings.BarTiers.NAV,
                )
            )
            .setStatusBarHeight(
                com.monthbird.app.hub.settings.BarTiers.snap(
                    get("status_bar_height").toIntOrNull() ?: 72,
                    com.monthbird.app.hub.settings.BarTiers.STATUS,
                )
            )
            .setNavGap((get("nav_gap").toIntOrNull() ?: 20).coerceIn(8, 48))
            .setNavApplistSlot((get("nav_applist_slot").toIntOrNull() ?: 0).coerceIn(0, 3))
            .setNavNextupSource(get("nav_nextup_source").trim().lowercase())
            .setSsClockPos(get("ss_clock_pos"))
            .setNavNextupItem(get("nav_nextup_item"))
            .setWeekMode(get("week_mode"))
            .setCurrentUser(get("current_user"))
            .setHomeMode(get("home_mode").trim().ifEmpty { "month" })
            .setAgendaCollapsed(get("agenda_collapsed").toBoolean())
            .setMonthSwipeAnim(get("month_swipe_anim").toBoolean())
            .setTapSound(get("tap_sound").toBoolean())
            .setTapVolume(get("tap_volume").toIntOrNull() ?: 60)
            .setTapHaptic(get("tap_haptic").toBoolean())
            .setAutoTimezone(get("auto_timezone").toBoolean())
            .setAutoLocation(get("auto_location").toBoolean())
            .setWeatherCity(get("weather_city"))
            // Blank coordinates report as 0, matching "empty city = weather off".
            .setWeatherLat(get("weather_lat").toDoubleOrNull() ?: 0.0)
            .setWeatherLon(get("weather_lon").toDoubleOrNull() ?: 0.0)
            .setVideoTranscodeFrom(get("ss_video_transcode_from"))
            .setVoiceBriefing(get("voice_briefing").toBoolean())
            .setVoiceHour(get("voice_hour").toIntOrNull() ?: 7)
            .setVoiceIncludeTasks(get("voice_include_tasks").toBoolean())
            .setVoiceProvider(get("voice_provider"))
            .setVoiceRemoteEndpoint(get("voice_remote_endpoint"))
            .setAssistantEndpoint(get("assistant_endpoint"))
            .setAssistantModel(get("assistant_model"))
            .setAssistantSkill(get("assistant_skill"))
            .setHomeLayout(get("home_layout"))
            .setMirrorHub(get("mirror_hub"))
            .setMirrorTier(get("mirror_tier"))
            .setRenderNode(get("render_node"))
            .setVoiceWake(get("voice_wake").toBoolean())
            .setVoiceWakePhrases(get("voice_wake_phrases"))
            .setAlarmFullscreen(get("alarm_fullscreen").toBoolean())
            .setAlarmRepeatMin(get("alarm_repeat_min").toIntOrNull() ?: 5)
            .setAlarmSnoozeMin(get("alarm_snooze_min").toIntOrNull() ?: 10)

        displayBuilder
            .setFontScale(get("font_scale"))
            .setUiScale(get("ui_scale"))
            .setLanguage(get("language"))
            .setTimezone(get("timezone"))
            .setClock24(get("clock_24").toBoolean())
            .setWeekStart(get("week_start"))
            .setTempUnit(get("temp_unit"))
            .setMotion(get("motion"))
            .setTableId(get("table_id"))
            .setChecklistId(get("checklist_id"))
        // Edge insets are four report fields from one record.
        val edges = get("edge_insets")
            .takeIf { it.isNotBlank() }
            ?.split(',')
            ?.mapNotNull { it.trim().toIntOrNull() }
            ?.takeIf { it.size == 4 }
            ?: EDGE_DEFAULTS
        displayBuilder
            .setEdgeLeft(edges[0])
            .setEdgeTop(edges[1])
            .setEdgeRight(edges[2])
            .setEdgeBottom(edges[3])
    }

    /**
     * Default insets when the wall has never stored any.
     *
     * Duplicated from `HubProtocol.DEFAULT_EDGE_INSETS` rather than imported to
     * keep the settings package free of the LAN package; a unit test asserts the
     * two are equal.
     */
    val EDGE_DEFAULTS = listOf(0, 0, 0, 0)

    private fun Boolean.str() = if (this) "true" else "false"
    private fun Int.str() = toString()

}
