package com.monthbird.app.lan

import com.monthbird.app.data.SettingsStore
import com.monthbird.app.data.ViewMode
import com.monthbird.app.hub.model.CalendarAccess
import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.hub.policy.AccessPolicy
import fi.iki.elonen.NanoHTTPD.Response
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * The device shadow: `GET /status` reports what the wall currently is.
 *
 * The body is assembled from three sources that failed differently in practice:
 * user-visible settings, the calendar tree, and the member list. Each block is
 * fetched defensively — a single unreadable preference must not blank the whole
 * shadow, because a blank status looks to the phone like an unpaired wall.
 *
 * Everything visibility-related comes from [AccessPolicy], so this method only
 * decides what to include, never who may see it.
 */
class StatusRoutes(ctx: LanContext) : Routes(ctx) {

    fun status(): Response {
        val settings = ctx.settings
        val suspended = runBlocking {
            runCatching {
                Suspended(
                    keepScreenOn = settings.keepScreenOnFlow.first(),
                    lastSync = settings.lastSyncFlow.first(),
                    brightness = settings.brightnessFlow.first(),
                    viewMode = settings.viewModeFlow.first(),
                    skin = settings.skinFlow.first(),
                    reminders = settings.remindersFlow.first(),
                )
            }.getOrDefault(Suspended())
        }
        val display = runBlocking {
            runCatching {
                Display(
                    fontScale = settings.fontScaleFlow.first(),
                    uiScale = settings.uiScaleFlow.first(),
                    language = settings.languageFlow.first(),
                    timezone = settings.timezoneFlow.first(),
                    clock24 = settings.clock24Flow.first(),
                    weekStart = settings.weekStartFlow.first(),
                    tempUnit = settings.tempUnitFlow.first(),
                )
            }.getOrDefault(Display())
        }
        val (subscriptions, nodes, grants, controllers, profiles) = runBlocking {
            settings.ensureCalendarsMigrated()
            settings.ensureMemberProfilesMigrated()
            Snapshot(
                subscriptions = settings.subscriptionsFlow.first(),
                nodes = settings.calendars(),
                grants = settings.calendarGrants(),
                controllers = settings.pairedControllers(),
                profiles = settings.memberProfiles().associateBy { it.fingerprint },
            )
        }

        val actor = caller()
        val actorFp = actor?.fingerprint
        val role = currentRole()
        val visible = AccessPolicy.visibleCalendars(nodes, grants, actorFp, role)
        val accessibleIds = visible.map { it.node.id }.toSet()
        val visibleUrls = visible.mapNotNull { it.node.url }.toSet()

        val calendarArr = JSONArray().apply {
            visible.forEach { v ->
                put(
                    LanJson.calendar(
                        v.node, v.access, nodes,
                        showUrl = AccessPolicy.canSeeFeedUrl(v.node, actorFp, v.access),
                    )
                )
            }
        }

        val members = JSONArray().apply {
            controllers.forEach { c ->
                put(LanJson.member(profiles[c.fingerprint] ?: LanJson.fallbackProfile(c), c.role))
            }
        }
        val me = actor?.let { a ->
            controllers.firstOrNull { it.fingerprint == a.fingerprint }?.let { c ->
                LanJson.member(profiles[c.fingerprint] ?: LanJson.fallbackProfile(c), c.role)
            }
        }

        val subscriptionArr = JSONArray().apply {
            subscriptions.forEach { sub ->
                // A subscription is visible when its calendar is, or when it
                // already belongs to a visible feed URL.
                if (sub.id !in accessibleIds && sub.url !in visibleUrls) return@forEach
                val node = nodes.firstOrNull { it.id == sub.id && !it.deleted }
                val access = node?.let { AccessPolicy.canSeeFeedUrl(it, actorFp, accessOf(it, nodes, grants, actorFp, role)) }
                put(
                    JSONObject()
                        .put("id", sub.id)
                        .put("url", if (access == true) sub.url else "")
                        .put("name", sub.name)
                        .put("owner_fp", sub.ownerFingerprint ?: "")
                        .put("owner_name", sub.ownerFingerprint?.let { profiles[it]?.displayName } ?: "")
                        .put("color_index", sub.colorIndex)
                )
            }
        }

        val manageableUrls = visible
            .filter { AccessPolicy.canSeeFeedUrl(it.node, actorFp, it.access) }
            .mapNotNull { it.node.url }
            .toSet()

        val body = JSONObject()
            .put("protocol_version", 1)
            .put("sealed", true)
            .put("unit_id", runBlocking { settings.unitId() })
            .put("revision", currentRevision())
            .put("role", role.name.lowercase())
            .put(
                "device_name",
                runBlocking { settings.deviceName() }
                    .ifBlank { android.os.Build.MODEL },
            )
            .put("members", members)
            .put("me", me ?: JSONObject.NULL)
            .put("subscriptions", subscriptionArr)
            .put("calendars", calendarArr)
            .put("reported", reported(suspended, display, manageableUrls, accessibleIds))
        return json(Response.Status.OK, body)
    }

    private fun accessOf(
        node: com.monthbird.app.hub.model.CalendarNode,
        nodes: List<com.monthbird.app.hub.model.CalendarNode>,
        grants: List<com.monthbird.app.hub.model.CalendarGrant>,
        actorFp: String?,
        role: com.monthbird.app.pairing.ControllerRole,
    ): CalendarAccess? = AccessPolicy.visibleCalendars(
        nodes.filter { it.id == node.id }, grants, actorFp, role,
    ).firstOrNull()?.access

    private fun reported(
        suspended: Suspended,
        display: Display,
        manageableUrls: Set<String>,
        accessibleIds: Set<String>,
    ): JSONObject {
        val settings = ctx.settings
        return JSONObject()
            .put("keep_screen_on", suspended.keepScreenOn)
            .put("brightness", suspended.brightness)
            .put("view_mode", suspended.viewMode.name.lowercase())
            .put("skin", suspended.skin)
            .put("reminders_enabled", suspended.reminders)
            .put("screensaver", runBlocking { settings.screensaverFlow.first() })
            .put("screensaver_interval_s", runBlocking { settings.ssIntervalFlow.first() })
            .put("screensaver_idle_min", runBlocking { settings.ssIdleMinFlow.first() })
            .put("screensaver_mode", runBlocking { settings.ssModeFlow.first() })
            .put("screensaver_photos", photoCount())
            .put(
                "display",
                JSONObject()
                    .put("font_scale", display.fontScale)
                    .put("ui_scale", display.uiScale)
                    // Native logical panel size: lets the controller build the
                    // same ratio-locked resolution list the wall offers.
                    .put("panel_w", ctx.appContext.resources.configuration.screenWidthDp)
                    .put("panel_h", ctx.appContext.resources.configuration.screenHeightDp)
                    .put("language", display.language)
                    .put("timezone", display.timezone)
                    .put("clock_24", display.clock24)
                    .put("week_start", display.weekStart)
                    .put("temp_unit", display.tempUnit)
                    // "" = derive from the panel's hardware tier.
                    .put("motion", runBlocking { settings.motionModeFlow.first() })
            )
            .put(
                "feeds",
                JSONArray(runBlocking { ctx.repo.feedsFlow.first() }.filter { it in manageableUrls }),
            )
            .put(
                "local_events",
                LanJson.events(
                    settings.localEventsSnapshot().filter { it.calendarId in accessibleIds }
                ),
            )
            .put("last_sync", suspended.lastSync)
            .put("uptime_ms", System.currentTimeMillis() - ctx.bootTime)
    }

    private fun photoCount(): Int =
        java.io.File(ctx.appContext.filesDir, "screensaver").listFiles()?.size ?: 0

    private data class Suspended(
        val keepScreenOn: Boolean = true,
        val lastSync: Long = 0L,
        val brightness: Int = SettingsStore.DEFAULT_BRIGHTNESS,
        val viewMode: ViewMode = ViewMode.MONTH,
        val skin: String = "classic",
        val reminders: Boolean = true,
    )

    private data class Display(
        val fontScale: String = "1.0",
        val uiScale: String = "1.0",
        val language: String = "",
        val timezone: String = "",
        val clock24: Boolean = true,
        val weekStart: String = "",
        val tempUnit: String = "C",
    )

    private data class Snapshot(
        val subscriptions: List<com.monthbird.app.hub.model.FeedSubscription>,
        val nodes: List<com.monthbird.app.hub.model.CalendarNode>,
        val grants: List<com.monthbird.app.hub.model.CalendarGrant>,
        val controllers: List<com.monthbird.app.pairing.PairedController>,
        val profiles: Map<String, MemberProfile>,
    )
}
