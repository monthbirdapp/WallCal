package com.monthbird.app.lan

import com.monthbird.app.data.DisplayScale
import com.monthbird.app.data.ReminderScheduler
import com.monthbird.app.data.ViewMode
import com.monthbird.app.hub.model.FeedSubscription
import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.ui.theme.AppType
import com.monthbird.app.ui.theme.Skin
import fi.iki.elonen.NanoHTTPD.Response
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/**
 * Wall settings and subscriptions: `POST /settings` and `POST /feeds`.
 *
 * Split from the calendar tree because it is a different kind of state: these
 * values are wall-local display attributes, not shared content, and they never
 * carry `base_rev` — an out-of-date settings write is simply overwritten, which
 * is what a person dragging a slider expects.
 */
class SettingsRoutes(ctx: LanContext) : Routes(ctx) {

    fun apply(body: JSONObject): Response {
        val desired = body.optJSONObject("desired") ?: return badRequest("missing desired")
        return withGate(body) { opId ->
            if (desired.has("keep_screen_on")) {
                runBlocking { ctx.settings.setKeepScreenOn(desired.getBoolean("keep_screen_on")) }
            }
            if (desired.has("brightness")) {
                val value = desired.optInt("brightness", -1)
                if (value !in 1..100) return@withGate badRequest("brightness must be 1..100")
                runBlocking { ctx.settings.setBrightness(value) }
            }
            if (desired.has("view_mode")) {
                val mode = ViewMode.from(desired.optString("view_mode"))
                runBlocking { ctx.settings.setViewMode(mode) }
            }
            if (desired.has("skin")) {
                val raw = desired.optString("skin", "classic").uppercase()
                val skin = Skin.entries.firstOrNull { it.name == raw }
                    ?: return@withGate badRequest("unknown skin")
                runBlocking { ctx.settings.setSkin(skin.name.lowercase()) }
            }
            if (desired.has("reminders_enabled")) {
                val value = desired.getBoolean("reminders_enabled")
                runBlocking { ctx.settings.setReminders(value) }
                ctx.appScope.launch { ReminderScheduler.reschedule(ctx.appContext) }
            }
            if (desired.has("screensaver")) {
                runBlocking { ctx.settings.setScreensaver(desired.getBoolean("screensaver")) }
            }
            if (desired.has("screensaver_interval_s")) {
                val secs = desired.optInt("screensaver_interval_s", -1)
                if (secs !in 15..3600) {
                    return@withGate badRequest("screensaver_interval_s must be 15..3600")
                }
                runBlocking { ctx.settings.setSsInterval(secs) }
            }
            if (desired.has("screensaver_idle_min")) {
                val mins = desired.optInt("screensaver_idle_min", -1)
                if (mins !in 1..60) {
                    return@withGate badRequest("screensaver_idle_min must be 1..60")
                }
                runBlocking { ctx.settings.setSsIdleMin(mins) }
            }
            if (desired.has("screensaver_mode")) {
                val mode = desired.optString("screensaver_mode")
                if (mode !in setOf("sequence", "shuffle")) {
                    return@withGate badRequest(
                        "screensaver_mode must be \"sequence\" or \"shuffle\""
                    )
                }
                runBlocking { ctx.settings.setSsMode(mode) }
            }
            desired.optJSONObject("display")?.let { d ->
                applyDisplay(d)?.let { return@withGate it }
            }
            ctx.bump(type = "settings", action = "update", opId = opId)
            okRevision()
        }
    }

    /** Display/localization settings, same shape as `/status` reported.display. */
    private fun applyDisplay(d: JSONObject): Response? {
        if (d.has("font_scale")) {
            val raw = d.optString("font_scale")
            if (AppType.SCALES.none { it.toString() == raw }) {
                return badRequest("font_scale must be one of 0.85/1.0/1.15/1.3")
            }
            runBlocking { ctx.settings.setFontScale(raw) }
        }
        if (d.has("motion")) {
            val raw = d.optString("motion")
            if (raw !in setOf("", "speed", "balanced", "comfort")) {
                return badRequest("motion must be speed/balanced/comfort")
            }
            runBlocking { ctx.settings.setMotionMode(raw) }
        }
        if (d.has("ui_scale")) {
            val parsed = d.optString("ui_scale").toFloatOrNull()
            if (parsed == null || parsed !in 1.0f..4.0f) {
                return badRequest("ui_scale must be a number in 1.0..4.0")
            }
            runBlocking { ctx.settings.setUiScale(DisplayScale.formatScale(parsed)) }
        }
        if (d.has("language")) {
            val raw = d.optString("language")
            if (raw.isNotEmpty() && raw !in setOf("en", "zh-CN")) {
                return badRequest("language must be \"\", \"en\" or \"zh-CN\"")
            }
            runBlocking { ctx.settings.setLanguage(raw) }
        }
        if (d.has("timezone")) {
            val raw = d.optString("timezone").trim()
            if (raw.isNotEmpty() && runCatching { java.time.ZoneId.of(raw) }.isFailure) {
                return badRequest("unknown timezone id")
            }
            runBlocking { ctx.settings.setTimezone(raw) }
        }
        if (d.has("clock_24")) {
            runBlocking { ctx.settings.setClock24(d.getBoolean("clock_24")) }
        }
        if (d.has("week_start")) {
            val raw = d.optString("week_start")
            if (raw !in setOf("", "monday", "sunday")) {
                return badRequest("week_start must be \"\", \"monday\" or \"sunday\"")
            }
            runBlocking { ctx.settings.setWeekStart(raw) }
        }
        if (d.has("temp_unit")) {
            runBlocking { ctx.settings.setTempUnit(d.optString("temp_unit")) }
        }
        return null
    }

    fun feeds(body: JSONObject): Response {
        val add = body.optString("add", body.optString("url", "")).trim()
        val owner = body.optString("owner_fp", "").trim().takeIf { it.isNotEmpty() }
        val name = body.optString("name", "").trim()
        val remove = body.optString("remove", "").trim()
        if (add.isEmpty() && remove.isEmpty()) return badRequest("nothing to do")

        return withGate(body) { opId ->
            if (owner != null) {
                val known = runBlocking { ctx.settings.pairedControllers() }
                    .any { it.fingerprint == owner }
                if (!known) return@withGate badRequest("unknown subscription owner")
            }
            runBlocking {
                if (add.isNotEmpty()) ctx.repo.addFeed(add, owner, name)
                if (remove.isNotEmpty()) ctx.repo.removeFeed(remove)
                ctx.repo.refreshAll(force = true)
            }
            ctx.bump(
                type = "subscription",
                entityId = if (add.isNotEmpty()) FeedSubscription.idFor(add) else remove,
                action = if (add.isNotEmpty()) "upsert" else "delete",
                opId = opId,
            )
            okRevision()
        }
    }
}
