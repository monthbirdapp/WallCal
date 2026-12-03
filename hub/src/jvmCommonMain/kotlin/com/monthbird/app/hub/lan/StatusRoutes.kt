package com.monthbird.app.hub.lan

import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.hub.policy.AccessPolicy
import dcc.v0.HubApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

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

    fun status(): LanResponse {
        val suspended = runBlocking {
            runCatching {
                Suspended(
                    keepScreenOn = ctx.store.keepScreenOnFlow.first(),
                    lastSync = ctx.store.lastSyncFlow.first(),
                    brightness = ctx.store.brightnessFlow.first(),
                    viewMode = ctx.store.viewModeFlow.first(),
                    skin = ctx.store.skinFlow.first(),
                    reminders = ctx.store.remindersFlow.first(),
                )
            }.getOrDefault(Suspended(brightness = ctx.host.defaultBrightness))
        }
        val display = runBlocking {
            runCatching {
                Display(
                    fontScale = ctx.store.fontScaleFlow.first(),
                    uiScale = ctx.store.uiScaleFlow.first(),
                    language = ctx.store.languageFlow.first(),
                    timezone = ctx.store.timezoneFlow.first(),
                    clock24 = ctx.store.clock24Flow.first(),
                    weekStart = ctx.store.weekStartFlow.first(),
                    tempUnit = ctx.store.tempUnitFlow.first(),
                    edges = ctx.store.edgeInsetsFlow.first(),
                )
            }.getOrDefault(Display())
        }
        val (subscriptions, nodes, grants, controllers, profiles) = runBlocking {
            ctx.store.ensureCalendarsMigrated()
            ctx.store.ensureMemberProfilesMigrated()
            Snapshot(
                subscriptions = ctx.store.subscriptionsFlow.first(),
                nodes = ctx.store.calendars(),
                grants = ctx.store.calendarGrants(),
                controllers = ctx.store.pairedControllers(),
                profiles = ctx.store.memberProfiles().associateBy { it.fingerprint },
            )
        }

        val actor = caller()
        val actorFp = actor?.fingerprint
        val role = currentRole()
        val visible = AccessPolicy.visibleCalendars(nodes, grants, actorFp, role)
        val accessibleIds = visible.map { it.node.id }.toSet()
        val visibleUrls = visible.mapNotNull { it.node.url }.toSet()

        fun memberOf(controller: com.monthbird.app.pairing.PairedController) = WireMap.member(
            profiles[controller.fingerprint] ?: WireMap.fallbackProfile(controller),
            controller.role,
        )

        val snapshot = HubApi.StatusSnapshot.newBuilder()
            .setProtocolVersion(1)
            .setSealed(true)
            .setUnitId(runBlocking { ctx.store.unitId() })
            .setRevision(currentRevision())
            .setRole(WireMap.roleOf(role))
            .setDeviceName(runBlocking { ctx.store.deviceName() }.ifBlank { "Wall" })

        visible.forEach { v ->
            snapshot.addCalendars(
                WireMap.calendar(
                    v.node, v.access, nodes,
                    showUrl = AccessPolicy.canSeeFeedUrl(v.node, actorFp, v.access),
                )
            )
        }
        controllers.forEach { snapshot.addMembers(memberOf(it)) }

        actor?.let { a ->
            controllers.firstOrNull { it.fingerprint == a.fingerprint }
                ?.let { snapshot.setMe(memberOf(it)) }
        }

        subscriptions.forEach { sub ->
            // A subscription is visible when its calendar is, or when it
            // already belongs to a visible feed URL.
            if (sub.id !in accessibleIds && sub.url !in visibleUrls) return@forEach
            val node = nodes.firstOrNull { it.id == sub.id && !it.deleted }
            val showUrl = node?.let {
                AccessPolicy.canSeeFeedUrl(
                    it, actorFp, accessOf(it, nodes, grants, actorFp, role),
                )
            } == true
            snapshot.addSubscriptions(
                HubApi.SubscriptionView.newBuilder()
                    .setId(sub.id)
                    .setUrl(if (showUrl) sub.url else "")
                    .setName(sub.name)
                    .setOwnerFp(sub.ownerFingerprint.orEmpty())
                    .setOwnerName(
                        sub.ownerFingerprint?.let { profiles[it]?.displayName }.orEmpty()
                    )
                    .setColorIndex(sub.colorIndex)
                    .build()
            )
        }

        val manageableUrls = visible
            .filter { AccessPolicy.canSeeFeedUrl(it.node, actorFp, it.access) }
            .mapNotNull { it.node.url }
            .toSet()

        snapshot.setReported(reported(suspended, display, manageableUrls, accessibleIds))
        return respond(snapshot.build())
    }

    private fun accessOf(
        node: com.monthbird.app.hub.model.CalendarNode,
        nodes: List<com.monthbird.app.hub.model.CalendarNode>,
        grants: List<com.monthbird.app.hub.model.CalendarGrant>,
        actorFp: String?,
        role: com.monthbird.app.pairing.ControllerRole,
    ): com.monthbird.app.hub.model.CalendarAccess? = AccessPolicy.visibleCalendars(
        nodes.filter { it.id == node.id }, grants, actorFp, role,
    ).firstOrNull()?.access

    private fun reported(
        suspended: Suspended,
        display: Display,
        manageableUrls: Set<String>,
        accessibleIds: Set<String>,
    ): HubApi.ReportedState {
        val feeds = HubApi.ReportedState.newBuilder()
            .setKeepScreenOn(suspended.keepScreenOn)
            .setBrightness(suspended.brightness)
            .setViewMode(WireMap.viewMode(suspended.viewMode))
            .setSkin(suspended.skin)
            .setRemindersEnabled(suspended.reminders)
            .setScreensaver(runBlocking { ctx.store.screensaverFlow.first() })
            .setScreensaverIntervalS(runBlocking { ctx.store.ssIntervalFlow.first() })
            .setScreensaverIdleMin(runBlocking { ctx.store.ssIdleMinFlow.first() })
            .setScreensaverMode(
                WireMap.screensaverMode(runBlocking { ctx.store.ssModeFlow.first() })
            )
            .setScreensaverPhotos(ctx.media.photoCount())
            .setDisplay(
                HubApi.DisplayState.newBuilder()
                    .setFontScale(display.fontScale)
                    .setUiScale(display.uiScale)
                    // Native logical panel size: lets the controller build the
                    // same ratio-locked resolution list the wall offers.
                    .setPanelW(ctx.host.panelWidthDp)
                    .setPanelH(ctx.host.panelHeightDp)
                    .setLanguage(display.language)
                    .setTimezone(display.timezone)
                    .setClock24(display.clock24)
                    .setWeekStart(display.weekStart)
                    .setTempUnit(display.tempUnit)
                    // "" = derive from the panel's hardware tier.
                    .setMotion(runBlocking { ctx.store.motionModeFlow.first() })
                    .setEdgeLeft(display.edges.getOrElse(0) { 0 })
                    .setEdgeTop(display.edges.getOrElse(1) { 0 })
                    .setEdgeRight(display.edges.getOrElse(2) { 0 })
                    .setEdgeBottom(display.edges.getOrElse(3) { 0 })
                    .build()
            )
            .setLastSync(suspended.lastSync)
            .setUptimeMs(System.currentTimeMillis() - ctx.host.bootTimeMillis)

        runBlocking { ctx.feeds.feedsFlow.first() }
            .filter { it in manageableUrls }
            .forEach { feeds.addFeeds(it) }
        ctx.store.localEventsSnapshot()
            .filter { it.calendarId in accessibleIds }
            .forEach { feeds.addLocalEvents(WireMap.event(it)) }
        return feeds.build()
    }

    private data class Suspended(
        val keepScreenOn: Boolean = true,
        val lastSync: Long = 0L,
        val brightness: Int = 80,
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
        /** left, top, right, bottom in dp; empty = build default. */
        val edges: List<Int> = emptyList(),
    )

    private data class Snapshot(
        val subscriptions: List<com.monthbird.app.hub.model.FeedSubscription>,
        val nodes: List<com.monthbird.app.hub.model.CalendarNode>,
        val grants: List<com.monthbird.app.hub.model.CalendarGrant>,
        val controllers: List<com.monthbird.app.pairing.PairedController>,
        val profiles: Map<String, MemberProfile>,
    )
}
