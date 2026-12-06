package com.monthbird.app.lan

import android.content.Context
import com.monthbird.app.data.IcsRepository
import com.monthbird.app.data.SettingsStore
import com.monthbird.app.hub.lan.FeedSnapshot
import com.monthbird.app.hub.lan.FeedSource
import com.monthbird.app.hub.lan.HubStore
import com.monthbird.app.hub.lan.MediaStore
import com.monthbird.app.hub.model.CalendarGrant
import com.monthbird.app.hub.model.CalendarNode
import com.monthbird.app.hub.model.FeedSubscription
import com.monthbird.app.hub.model.HubScreen
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.hub.model.UserNode
import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.pairing.PairedController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * The Android implementation of the hub's ports.
 *
 * Everything here is a one-line delegation: the rules moved to :hub, but the
 * storage did not, because DataStore and Keystore are Android facilities. This
 * class is the seam — a headless host replaces it and nothing above changes.
 */
class AndroidHubStore(
    private val context: Context,
    private val settings: SettingsStore = SettingsStore.get(context),
) : HubStore {

    // ---- calendar tree ------------------------------------------------------
    override suspend fun ensureCalendarsMigrated() = settings.ensureCalendarsMigrated()
    override suspend fun calendars(): List<CalendarNode> = settings.calendars()
    override suspend fun upsertCalendar(node: CalendarNode) = settings.upsertCalendar(node)
    override suspend fun deleteCalendar(id: String) = settings.deleteCalendar(id)
    override suspend fun calendarGrants(): List<CalendarGrant> = settings.calendarGrants()
    override suspend fun upsertCalendarGrant(grant: CalendarGrant) =
        settings.upsertCalendarGrant(grant)
    override suspend fun removeCalendarGrant(calendarId: String, granteeFp: String) =
        settings.removeCalendarGrant(calendarId, granteeFp)

    // ---- local events -------------------------------------------------------
    override fun localEventsSnapshot(): List<LocalEvent> = settings.localEventsSnapshot()
    override suspend fun addLocalEvent(event: LocalEvent) = settings.addLocalEvent(event)
    override suspend fun removeLocalEvent(id: String) = settings.removeLocalEvent(id)

    // ---- subscriptions ------------------------------------------------------
    override val subscriptionsFlow: Flow<List<FeedSubscription>> get() = settings.subscriptionsFlow
    override suspend fun setSubscriptions(feeds: List<FeedSubscription>) =
        settings.setSubscriptions(feeds)

    // ---- members and controllers -------------------------------------------
    override suspend fun ensureMemberProfilesMigrated() = settings.ensureMemberProfilesMigrated()
    override suspend fun memberProfiles(): List<MemberProfile> = settings.memberProfiles()
    override suspend fun memberProfile(fingerprint: String): MemberProfile? =
        settings.memberProfile(fingerprint)
    override suspend fun upsertMemberProfile(profile: MemberProfile) =
        settings.upsertMemberProfile(profile)
    override suspend fun pairedControllers(): List<PairedController> = settings.pairedControllers()
    override suspend fun addPairedController(controller: PairedController) =
        settings.addPairedController(controller)
    override suspend fun removePairedController(fingerprint: String) =
        settings.removePairedController(fingerprint)
    override suspend fun setControllerRole(fingerprint: String, role: ControllerRole): Boolean =
        settings.setControllerRole(fingerprint, role)

    // ---- users (SERVICE_MODEL 4.1) ------------------------------------------

    override suspend fun users(): List<UserNode> = settings.users()
    override suspend fun user(userId: String): UserNode? = settings.user(userId)
    override suspend fun upsertUser(user: UserNode) = settings.upsertUser(user)
    override suspend fun deleteUser(userId: String) = settings.deleteUser(userId)

    override suspend fun pendingJoins(): List<com.monthbird.app.hub.model.PendingJoinRecord> =
        settings.pendingJoins()
    override suspend fun upsertPendingJoin(record: com.monthbird.app.hub.model.PendingJoinRecord) =
        settings.upsertPendingJoin(record)
    override suspend fun removePendingJoin(pendingId: String) = settings.removePendingJoin(pendingId)
    override suspend fun autoApproveFps(): List<String> = settings.autoApproveFps()
    override suspend fun addAutoApproveFp(fingerprint: String) = settings.addAutoApproveFp(fingerprint)
    override suspend fun removeAutoApproveFp(fingerprint: String) = settings.removeAutoApproveFp(fingerprint)

    // ---- screens ------------------------------------------------------------

    override val screensFlow: Flow<List<HubScreen>> get() = settings.screensFlow

    override suspend fun upsertScreen(screen: HubScreen) = settings.upsertScreen(screen)

    override suspend fun removeScreen(id: String): Boolean = settings.removeScreen(id)

    override suspend fun setScreenOverride(id: String, settingId: String, value: String?) {
        if (id == HubScreen.LOCAL_ID) {
            // The hub's own panel is the hub; write through the settings map so
            // there is one copy of the value rather than a shadow of it.
            if (value != null) settings.setSetting(settingId, value)
            return
        }
        settings.setScreenOverride(id, settingId, value)
    }

    // ---- relay (sub-hub) ----------------------------------------------------

    // Decoded from the one settings map, the same way every typed accessor is:
    // there is no second store and no second key spelling.
    override val relayParentFlow: Flow<String> =
        settings.settingsFlow.map { it["relay_parent"].orEmpty() }
    override val relayParentSignKeyFlow: Flow<String> =
        settings.settingsFlow.map { it["relay_parent_sign"].orEmpty() }
    override val relayParentSealKeyFlow: Flow<String> =
        settings.settingsFlow.map { it["relay_parent_seal"].orEmpty() }

    override suspend fun setRelayParent(address: String, signKey: String, sealKey: String) {
        settings.setSetting("relay_parent", address.trim())
        settings.setSetting("relay_parent_sign", signKey.trim())
        settings.setSetting("relay_parent_seal", sealKey.trim())
    }

    override suspend fun clearRelayParent() {
        settings.setSetting("relay_parent", "")
        settings.setSetting("relay_parent_sign", "")
        settings.setSetting("relay_parent_seal", "")
    }

    // ---- device identity ----------------------------------------------------
    override suspend fun unitId(): String = settings.unitId()
    override suspend fun deviceName(): String = settings.deviceName()
    override suspend fun setDeviceName(name: String) = settings.setDeviceName(name)
    override suspend fun pairingSecret(maxAgeSeconds: Long): String =
        settings.pairingSecret(maxAgeSeconds)
    override suspend fun rotatePairingSecret(): String = settings.rotatePairingSecret()

    // ---- wall settings ------------------------------------------------------
    override val settingsFlow: Flow<Map<String, String>> get() = settings.settingsFlow
    override suspend fun setSetting(id: String, value: String) = settings.setSetting(id, value)

    override val keepScreenOnFlow: Flow<Boolean> get() = settings.keepScreenOnFlow
    override val brightnessFlow: Flow<Int> get() = settings.brightnessFlow
    override val viewModeFlow: Flow<com.monthbird.app.hub.lan.ViewMode>
        get() = settings.viewModeFlow
    override val skinFlow: Flow<String> get() = settings.skinFlow
    override val remindersFlow: Flow<Boolean> get() = settings.remindersFlow
    override val screensaverFlow: Flow<Boolean> get() = settings.screensaverFlow
    override val ssIntervalFlow: Flow<Int> get() = settings.ssIntervalFlow
    override val ssIdleMinFlow: Flow<Int> get() = settings.ssIdleMinFlow
    override val ssModeFlow: Flow<String> get() = settings.ssModeFlow
    override val lastSyncFlow: Flow<Long> get() = settings.lastSyncFlow

    override suspend fun setKeepScreenOn(on: Boolean) = settings.setKeepScreenOn(on)
    override suspend fun setBrightness(value: Int) = settings.setBrightness(value)
    override suspend fun setViewMode(mode: com.monthbird.app.hub.lan.ViewMode) =
        settings.setViewMode(mode)
    override suspend fun setSkin(name: String) = settings.setSkin(name)
    override suspend fun setReminders(on: Boolean) = settings.setReminders(on)
    override suspend fun setScreensaver(on: Boolean) = settings.setScreensaver(on)
    override suspend fun setSsInterval(seconds: Int) = settings.setSsInterval(seconds)
    override suspend fun setSsIdleMin(minutes: Int) = settings.setSsIdleMin(minutes)
    override suspend fun setSsMode(mode: String) = settings.setSsMode(mode)

    // ---- display and localisation ------------------------------------------
    override val fontScaleFlow: Flow<String> get() = settings.fontScaleFlow
    override val uiScaleFlow: Flow<String> get() = settings.uiScaleFlow
    override val languageFlow: Flow<String> get() = settings.languageFlow
    override val timezoneFlow: Flow<String> get() = settings.timezoneFlow
    override val clock24Flow: Flow<Boolean> get() = settings.clock24Flow
    override val weekStartFlow: Flow<String> get() = settings.weekStartFlow
    override val tempUnitFlow: Flow<String> get() = settings.tempUnitFlow
    override val motionModeFlow: Flow<String> get() = settings.motionModeFlow

    override suspend fun setFontScale(scale: String) = settings.setFontScale(scale)
    override suspend fun setUiScale(scale: String) = settings.setUiScale(scale)
    override suspend fun setLanguage(tag: String) = settings.setLanguage(tag)
    override suspend fun setTimezone(zoneId: String) = settings.setTimezone(zoneId)
    override suspend fun setClock24(on: Boolean) = settings.setClock24(on)
    override suspend fun setWeekStart(day: String) = settings.setWeekStart(day)
    override suspend fun setTempUnit(unit: String) = settings.setTempUnit(unit)
    override suspend fun setMotionMode(mode: String) = settings.setMotionMode(mode)

    override val edgeInsetsFlow: Flow<List<Int>> get() = settings.edgeInsetsFlow
    override suspend fun setEdgeInsets(insets: List<Int>) = settings.setEdgeInsets(insets)

    // ---- message board ------------------------------------------------------
    override suspend fun addMessage(text: String, at: Long) = settings.addMessage(text, at)

    // ---- tables -------------------------------------------------------------
    // The wall is a hub and owns its tables like a headless host does; only the
    // storage differs (SQLite here, a file per table there).
    private val tables = AndroidTableStore.get(context)

    override suspend fun tables() = tables.tables()
    override suspend fun table(id: String) = tables.table(id)
    override suspend fun upsertTable(table: com.monthbird.app.table.Table) = tables.upsert(table)
    override suspend fun deleteTable(id: String) = tables.delete(id)
    override suspend fun writeTableCell(
        tableId: String,
        row: Int,
        col: Int,
        text: String,
        colorIndex: Int,
    ) = tables.writeCell(tableId, row, col, text, colorIndex)

    // ---- checklists ---------------------------------------------------------
    // Same argument as tables: the wall is a hub and owns this content. What
    // differs is the write pattern, and the store carries it.
    private val checklists = AndroidChecklistStore.get(context)

    override suspend fun checklists() = checklists.lists()
    override suspend fun checklist(id: String) = checklists.list(id)
    override suspend fun upsertChecklist(list: com.monthbird.app.checklist.Checklist) =
        checklists.upsert(list)
    override suspend fun deleteChecklist(id: String) = checklists.delete(id)
    override suspend fun scheduleChecklist(id: String, due: java.time.LocalDate?) =
        checklists.schedule(id, due)
    override suspend fun slotChecklist(id: String, startMinute: Int?, durationMinutes: Int) =
        checklists.setSlot(id, startMinute, durationMinutes)
    override suspend fun remindChecklist(id: String, minute: Int?) =
        checklists.setReminder(id, minute)
    override suspend fun assignChecklist(id: String, assignee: String) =
        checklists.setAssignee(id, assignee)
    override suspend fun addChecklistItem(listId: String, text: String, colorIndex: Int) =
        checklists.addItem(listId, text, colorIndex)
    override suspend fun writeChecklistItem(
        listId: String,
        itemId: String,
        text: String?,
        done: Boolean?,
        colorIndex: Int,
        remove: Boolean,
    ) {
        if (remove) {
            checklists.removeItem(listId, itemId)
            return
        }
        // Absent means "leave alone", empty text means "remove": the same rule the
        // wall's own editor applies, kept in one place.
        text?.let { checklists.renameItem(listId, itemId, it) }
        done?.let { checklists.toggle(listId, itemId, it) }
    }
    override suspend fun closeChecklist(
        listId: String,
        leftover: com.monthbird.app.checklist.Leftover,
        carryTitle: String?,
    ) = checklists.close(listId, leftover, carryTitle)

    // ---- identity for sealing ----------------------------------------------
    override suspend fun identity(): com.monthbird.app.crypto.DeviceIdentity = settings.identity()
}

/** Android feed data, delegating parsing and caching to [IcsRepository]. */
class AndroidFeedSource(context: Context) : FeedSource {

    private val repo = IcsRepository.get(context)

    override val feedsFlow: Flow<List<String>> get() = repo.feedsFlow

    override suspend fun feedsWithEvents(): List<FeedSnapshot> =
        repo.feedsWithEvents().map { snapshot ->
            FeedSnapshot(
                calendarId = snapshot.subscription.id,
                url = snapshot.subscription.url,
                colorIndex = snapshot.subscription.colorIndex,
                events = snapshot.events,
            )
        }

    override suspend fun addFeed(url: String, ownerFingerprint: String?, name: String) =
        repo.addFeed(url, ownerFingerprint, name)

    override suspend fun removeFeed(idOrUrl: String) = repo.removeFeed(idOrUrl)

    override suspend fun refreshAll(force: Boolean) {
        repo.refreshAll(force = force)
    }
}

/** Screensaver photos, stored under the app's private files directory. */
class AndroidHostInfo(private val context: Context) : com.monthbird.app.hub.lan.HostInfo {
    override val panelWidthDp: Int get() = context.resources.configuration.screenWidthDp
    override val panelHeightDp: Int get() = context.resources.configuration.screenHeightDp
    override val defaultBrightness: Int = SettingsStore.DEFAULT_BRIGHTNESS
    override val bootTimeMillis: Long = System.currentTimeMillis()

    /**
     * Read live rather than captured: a panel can be muted, or a headset
     * unplugged, between two `/status` calls. A cached answer would tell the
     * phone the wall is fine while it is silently not.
     *
     * These are reads of the hardware and of a system setting. Neither asks for
     * a permission, and both are cheap enough to answer per request.
     */
    override val hasSpeaker: Boolean
        get() = com.monthbird.app.data.Capabilities.hasSpeaker(context)
    override val hasVibrator: Boolean
        get() = com.monthbird.app.data.Capabilities.hasVibrator(context)

    /** A hardware decoder specifically: a software one is "supported" and unwatchable. */
    override val hasVideoDecoder: Boolean
        get() = com.monthbird.app.data.Capabilities.hasHardwareH264Decoder()

    /** "Cannot tell" reports as true, so a panel is never wrongly called mute. */
    override val systemTouchSound: Boolean
        get() = com.monthbird.app.data.Capabilities.systemTouchSound(context) ?: true
}

class AndroidMediaStore(private val context: Context) : MediaStore {

    private val dir: File get() = File(context.filesDir, "screensaver").apply { mkdirs() }

    override fun photoCount(): Int = dir.listFiles()?.size ?: 0

    override suspend fun savePhoto(bytes: ByteArray, extension: String) {
        File(dir, "upload_%d.%s".format(System.currentTimeMillis(), extension)).writeBytes(bytes)
    }
}
