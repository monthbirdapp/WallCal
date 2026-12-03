package com.monthbird.app.hub.lan

import com.monthbird.app.hub.lan.ViewMode
import com.monthbird.app.hub.model.FeedSubscription
import com.monthbird.app.hub.model.MemberProfile
import dcc.v0.HubApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Wall settings and subscriptions: `POST /settings` and `POST /feeds`.
 *
 * Split from the calendar tree because it is a different kind of state: these
 * values are wall-local display attributes, not shared content, and they never
 * carry `base_rev` — an out-of-date settings write is simply overwritten, which
 * is what a person dragging a slider expects.
 */
class SettingsRoutes(ctx: LanContext) : Routes(ctx) {

    fun apply(request: HubApi.SettingsWrite): LanResponse {
        if (!request.hasDesired()) return badRequest("missing desired")
        val desired = request.desired
        return withGate(request.context) { opId ->
            if (desired.hasKeepScreenOn()) {
                runBlocking { ctx.store.setKeepScreenOn(desired.keepScreenOn) }
            }
            if (desired.hasBrightness()) {
                val value = desired.brightness
                if (value !in 1..100) return@withGate badRequest("brightness must be 1..100")
                runBlocking { ctx.store.setBrightness(value) }
            }
            if (desired.hasViewMode()) {
                runBlocking { ctx.store.setViewMode(WireMap.viewMode(desired.viewMode)) }
            }
            if (desired.hasSkin()) {
                // The set of skins is a wire contract, not a UI detail: a
                // controller can send any of these and the wall must know them.
                val raw = desired.skin.lowercase().ifEmpty { "classic" }
                if (raw !in HubProtocol.SKINS) return@withGate badRequest("unknown skin")
                runBlocking { ctx.store.setSkin(raw) }
            }
            if (desired.hasRemindersEnabled()) {
                runBlocking { ctx.store.setReminders(desired.remindersEnabled) }
                ctx.appScope.launch { ctx.onRemindersChanged?.invoke() }
            }
            if (desired.hasScreensaver()) {
                runBlocking { ctx.store.setScreensaver(desired.screensaver) }
            }
            if (desired.hasScreensaverIntervalS()) {
                val secs = desired.screensaverIntervalS
                if (secs !in 15..3600) {
                    return@withGate badRequest("screensaver_interval_s must be 15..3600")
                }
                runBlocking { ctx.store.setSsInterval(secs) }
            }
            if (desired.hasScreensaverIdleMin()) {
                val mins = desired.screensaverIdleMin
                if (mins !in 1..60) {
                    return@withGate badRequest("screensaver_idle_min must be 1..60")
                }
                runBlocking { ctx.store.setSsIdleMin(mins) }
            }
            if (desired.hasScreensaverMode()) {
                runBlocking {
                    ctx.store.setSsMode(WireMap.screensaverMode(desired.screensaverMode))
                }
            }
            if (desired.hasDisplay()) {
                applyDisplay(desired.display)?.let { return@withGate it }
            }
            ctx.bump(type = "settings", action = "update", opId = opId)
            ack()
        }
    }

    /** Display/localization settings, same shape as `/status` reported.display. */
    private fun applyDisplay(d: HubApi.DesiredDisplay): LanResponse? {
        if (d.hasFontScale()) {
            val raw = d.fontScale
            if (raw !in HubProtocol.FONT_SCALES) {
                return badRequest("font_scale must be one of 0.85/1.0/1.15/1.3")
            }
            runBlocking { ctx.store.setFontScale(raw) }
        }
        if (d.hasMotion()) {
            val raw = d.motion
            if (raw !in setOf("", "speed", "balanced", "comfort")) {
                return badRequest("motion must be speed/balanced/comfort")
            }
            runBlocking { ctx.store.setMotionMode(raw) }
        }
        if (d.hasUiScale()) {
            val parsed = d.uiScale.toFloatOrNull()
            if (parsed == null || parsed !in 1.0f..4.0f) {
                return badRequest("ui_scale must be a number in 1.0..4.0")
            }
            runBlocking { ctx.store.setUiScale(parsed.toString()) }
        }
        if (d.hasLanguage()) {
            val raw = d.language
            if (raw.isNotEmpty() && raw !in setOf("en", "zh-CN")) {
                return badRequest("language must be \"\", \"en\" or \"zh-CN\"")
            }
            runBlocking { ctx.store.setLanguage(raw) }
        }
        if (d.hasTimezone()) {
            val raw = d.timezone.trim()
            if (raw.isNotEmpty() && runCatching { java.time.ZoneId.of(raw) }.isFailure) {
                return badRequest("unknown timezone id")
            }
            runBlocking { ctx.store.setTimezone(raw) }
        }
        if (d.hasClock24()) {
            runBlocking { ctx.store.setClock24(d.clock24) }
        }
        if (d.hasWeekStart()) {
            val raw = d.weekStart
            if (raw !in setOf("", "monday", "sunday")) {
                return badRequest("week_start must be \"\", \"monday\" or \"sunday\"")
            }
            runBlocking { ctx.store.setWeekStart(raw) }
        }
        if (d.hasTempUnit()) {
            runBlocking { ctx.store.setTempUnit(d.tempUnit) }
        }
        // Any one edge present means the request is about insets. Read the
        // current set and overlay the present edges, so a controller that only
        // moves the left edge does not silently reset the other three.
        if (d.hasEdgeLeft() || d.hasEdgeTop() || d.hasEdgeRight() || d.hasEdgeBottom()) {
            val overrides = buildMap {
                if (d.hasEdgeLeft()) put(0, d.edgeLeft)
                if (d.hasEdgeTop()) put(1, d.edgeTop)
                if (d.hasEdgeRight()) put(2, d.edgeRight)
                if (d.hasEdgeBottom()) put(3, d.edgeBottom)
            }
            val next = EdgeInsetCodec.overlay(
                runBlocking { ctx.store.edgeInsetsFlow.first() },
                overrides,
            )
            if (next.any { it < 0 || it > HubProtocol.MAX_EDGE_DP }) {
                return badRequest("edge insets must be 0..${HubProtocol.MAX_EDGE_DP} dp")
            }
            runBlocking { ctx.store.setEdgeInsets(next) }
        }
        return null
    }

    fun feeds(request: HubApi.FeedWrite): LanResponse {
        val add = request.url.trim()
        val owner = request.ownerFp.trim().takeIf { it.isNotEmpty() }
        val name = request.name.trim()
        val remove = request.remove.trim()
        if (add.isEmpty() && remove.isEmpty()) return badRequest("nothing to do")

        return withGate(request.context) { opId ->
            if (owner != null) {
                val known = runBlocking { ctx.store.pairedControllers() }
                    .any { it.fingerprint == owner }
                if (!known) return@withGate badRequest("unknown subscription owner")
            }
            runBlocking {
                if (add.isNotEmpty()) ctx.feeds.addFeed(add, owner, name)
                if (remove.isNotEmpty()) ctx.feeds.removeFeed(remove)
                ctx.feeds.refreshAll(force = true)
            }
            ctx.bump(
                type = "subscription",
                entityId = if (add.isNotEmpty()) FeedSubscription.idFor(add) else remove,
                action = if (add.isNotEmpty()) "upsert" else "delete",
                opId = opId,
            )
            ack()
        }
    }
}
