package com.monthbird.app.hub.lan

import com.monthbird.app.hub.model.CalendarGrant
import com.monthbird.app.hub.model.CalendarNode
import com.monthbird.app.hub.model.FeedSubscription
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.pairing.PairedController
import com.monthbird.app.hub.settings.SettingsCatalog
import kotlinx.coroutines.flow.Flow

/** Wall display view mode; every value here is also settable over the LAN protocol. */
enum class ViewMode {
    MONTH, WEEK, TIMELINE,

    /**
     * DAY_VIEW_DESIGN v1.0 (2026-12-07): one day, one timeline, full width.
     * A projection like MONTH/WEEK — not a separate content type — so it
     * rides `view_mode` through the same protocol path.
     */
    DAY,
    /**
     * A stored table instead of the calendar.
     *
     * The first three are projections of the same event set onto different time
     * axes; TABLE is not. It shows data the household typed into cells, so it
     * exists in a mode list whose other members are "the same events, drawn
     * differently" — the group is "what fills the wall", not "how the month is
     * drawn".
     */
    TABLE,

    /**
     * A checklist instead of the calendar.
     *
     * A list is not a table with one column. A table's row 3 means "period 3"
     * and its shape is fixed by the axes; a list's order is whatever the user
     * typed, each line carries its own tick, and a list with a due day *is* a
     * task. Which list is shown is `checklist_id`.
     */
    CHECKLIST,

    /**
     * The whole year at once: twelve mini months on one wall, event days
     * bright with feed dots, the rest dim. Still a projection of the same
     * event set — the year is a time axis like the month and the week.
     */
    YEAR;

    companion object {
        fun from(raw: String?): ViewMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: MONTH
    }
}

/**
 * What the routes need from the hub's storage.
 *
 * Deliberately narrow: it lists exactly the members the endpoints call, not
 * every setting the app has. A port that mirrors a whole store becomes a second
 * copy of it, and then every new setting has to be added in three places.
 *
 * The Android app implements this with its DataStore/Room store; a headless
 * host implements it however it likes. The routes above never learn which.
 */
interface HubStore {

    // ---- calendar tree ------------------------------------------------------
    suspend fun ensureCalendarsMigrated()
    suspend fun calendars(): List<CalendarNode>
    suspend fun upsertCalendar(node: CalendarNode)
    suspend fun deleteCalendar(id: String)
    suspend fun calendarGrants(): List<CalendarGrant>
    suspend fun upsertCalendarGrant(grant: CalendarGrant)
    suspend fun removeCalendarGrant(calendarId: String, granteeFp: String)

    // ---- local events -------------------------------------------------------
    fun localEventsSnapshot(): List<LocalEvent>
    suspend fun addLocalEvent(event: LocalEvent)
    suspend fun removeLocalEvent(id: String)

    // ---- subscriptions ------------------------------------------------------
    val subscriptionsFlow: Flow<List<FeedSubscription>>
    suspend fun setSubscriptions(feeds: List<FeedSubscription>)

    // ---- members and controllers -------------------------------------------
    suspend fun ensureMemberProfilesMigrated()
    suspend fun memberProfiles(): List<MemberProfile>
    suspend fun memberProfile(fingerprint: String): MemberProfile?
    suspend fun upsertMemberProfile(profile: MemberProfile)
    suspend fun pairedControllers(): List<PairedController>
    suspend fun addPairedController(controller: PairedController)
    suspend fun removePairedController(fingerprint: String)
    suspend fun setControllerRole(fingerprint: String, role: ControllerRole): Boolean

    // ---- join approvals (SERVICE_MODEL 4.1) ----------------------------------
    suspend fun pendingJoins(): List<com.monthbird.app.hub.model.PendingJoinRecord>
    suspend fun upsertPendingJoin(record: com.monthbird.app.hub.model.PendingJoinRecord)
    suspend fun removePendingJoin(pendingId: String)

    /** Fingerprints admitted without asking (SERVICE_MODEL 3.1): per-device,
     * revocable, never a SettingsCatalog row. */
    suspend fun autoApproveFps(): List<String>
    suspend fun addAutoApproveFp(fingerprint: String)
    suspend fun removeAutoApproveFp(fingerprint: String)

    // ---- users (SERVICE_MODEL 4.1: a user owns devices, not the reverse) ----
    suspend fun users(): List<com.monthbird.app.hub.model.UserNode>
    suspend fun user(userId: String): com.monthbird.app.hub.model.UserNode?
    suspend fun upsertUser(user: com.monthbird.app.hub.model.UserNode)
    suspend fun deleteUser(userId: String)

    // ---- screens ------------------------------------------------------------
    /**
     * Every screen this hub drives, including its own.
     *
     * The hub's own panel is `HubScreen.local()`; the rest are mirror panels that
     * have registered. Always non-empty: a hub with nobody else attached is still
     * a hub with one screen, and an empty list would read as "no display" rather
     * than "just this one".
     *
     * A screen carries its own display settings as overrides; the calendar,
     * members and subscriptions are always the hub's.
     */
    val screensFlow: Flow<List<com.monthbird.app.hub.model.HubScreen>>

    /**
     * Records or updates one screen. Registering is idempotent: a panel that
     * reconnects with the same fingerprint updates its `last_seen` rather than
     * creating a second entry, because a duplicate screen in the list means a
     * household sees the same physical panel twice and has no way to tell which
     * one to rename.
     */
    suspend fun upsertScreen(screen: com.monthbird.app.hub.model.HubScreen)

    /** Forgets a screen. Refuses (returns false) for the hub's own panel. */
    suspend fun removeScreen(id: String): Boolean

    /**
     * Writes one screen-scoped setting for one screen, or clears it.
     *
     * [value] null removes the override so the screen inherits the hub's value
     * again. Validation — that the id is screen-scoped and the value acceptable —
     * is the route's job, so both backends reject identically.
     */
    suspend fun setScreenOverride(id: String, settingId: String, value: String?)

    // ---- relay (sub-hub) ----------------------------------------------------
    /**
     * The parent this hub mirrors, or blank when this hub owns its calendar.
     *
     * Blank is the normal state and must stay cheap to answer: every request
     * asks it. A hub that owns data is not a relay at all.
     */
    val relayParentFlow: Flow<String>

    /**
     * The parent's pinned public identity.
     *
     * The sub-hub signs and seals to the parent exactly as a controller does, so
     * it needs the parent's keys; and it verifies the parent's replies against
     * them, so it must not learn them per request from an unauthenticated
     * source. Blank means "not paired to the parent yet", which is a hub that
     * answers reads cold and refuses writes rather than one that guesses.
     */
    val relayParentSignKeyFlow: Flow<String>
    val relayParentSealKeyFlow: Flow<String>

    suspend fun setRelayParent(address: String, signKey: String, sealKey: String)

    /** Forgets the parent: this hub becomes self-owning again. */
    suspend fun clearRelayParent()

    // ---- device identity ----------------------------------------------------
    /**
     * The hub's own key material. Used to verify a pairing proof and to unseal
     * requests, so it belongs to the store rather than to a transport.
     */
    suspend fun identity(): com.monthbird.app.crypto.DeviceIdentity

    suspend fun unitId(): String
    suspend fun deviceName(): String
    suspend fun setDeviceName(name: String)
    suspend fun pairingSecret(maxAgeSeconds: Long = 600): String
    suspend fun rotatePairingSecret(): String

    // ---- wall settings ------------------------------------------------------

    /**
     * The generic setting surface: every id in
     * [com.monthbird.app.hub.settings.SettingsCatalog], as a string.
     *
     * The typed accessors below are kept because many call sites already read
     * them, but they are expressed *in terms of this* rather than being the
     * source of truth. That is what stops the two backends from drifting again:
     * there is one map keyed by catalog id, and a typed getter decodes it rather
     * than being a fifth place the key name is written.
     *
     * A backend must return every catalog id, defaulted. A missing key is a bug,
     * not "unset" — [com.monthbird.app.hub.settings.SettingsCatalog.defaults] is
     * the list to seed from.
     */
    val settingsFlow: Flow<Map<String, String>>

    /** Writes one catalog id. Validation is the route's job; this stores. */
    suspend fun setSetting(id: String, value: String)

    val keepScreenOnFlow: Flow<Boolean>
    val brightnessFlow: Flow<Int>
    val viewModeFlow: Flow<ViewMode>
    val skinFlow: Flow<String>
    val remindersFlow: Flow<Boolean>
    val screensaverFlow: Flow<Boolean>
    val ssIntervalFlow: Flow<Int>
    val ssIdleMinFlow: Flow<Int>
    val ssModeFlow: Flow<String>
    val lastSyncFlow: Flow<Long>

    suspend fun setKeepScreenOn(on: Boolean)
    suspend fun setBrightness(value: Int)
    suspend fun setViewMode(mode: ViewMode)
    suspend fun setSkin(name: String)
    suspend fun setReminders(on: Boolean)
    suspend fun setScreensaver(on: Boolean)
    suspend fun setSsInterval(seconds: Int)
    suspend fun setSsIdleMin(minutes: Int)
    suspend fun setSsMode(mode: String)

    // ---- display and localisation ------------------------------------------
    val fontScaleFlow: Flow<String>
    val uiScaleFlow: Flow<String>
    val languageFlow: Flow<String>
    val timezoneFlow: Flow<String>
    val clock24Flow: Flow<Boolean>
    val weekStartFlow: Flow<String>
    val tempUnitFlow: Flow<String>
    val motionModeFlow: Flow<String>

    suspend fun setFontScale(scale: String)
    suspend fun setUiScale(scale: String)
    suspend fun setLanguage(tag: String)
    suspend fun setTimezone(zoneId: String)
    suspend fun setClock24(on: Boolean)
    suspend fun setWeekStart(day: String)
    suspend fun setTempUnit(unit: String)
    suspend fun setMotionMode(mode: String)

    // ---- frame occlusion ----------------------------------------------------
    // One flow of four values rather than four flows: the insets are read
    // together to build one layout, and a half-updated set would move content
    // twice. Empty list = the build default.
    val edgeInsetsFlow: Flow<List<Int>>

    /** [insets] is left, top, right, bottom in dp; empty restores defaults. */
    suspend fun setEdgeInsets(insets: List<Int>)

    // ---- message board ------------------------------------------------------
    suspend fun addMessage(text: String, at: Long)

    // ---- tables -------------------------------------------------------------
    /**
     * Tables the wall shows, in menu order, without their cells.
     *
     * A separate call from [table] because the menu needs names and nothing
     * else, and loading every cell of every table to draw a list of six titles
     * is the kind of thing that is invisible until a household has a big one.
     */
    suspend fun tables(): List<com.monthbird.app.table.Table>

    /** One table with its cells, or null when it does not exist. */
    suspend fun table(id: String): com.monthbird.app.table.Table?

    suspend fun upsertTable(table: com.monthbird.app.table.Table)

    suspend fun deleteTable(id: String)

    /**
     * Writes one cell, or clears it when [text] is empty and [colorIndex] < 0.
     *
     * Single-cell on purpose: this is the write behind a tap-to-edit gesture,
     * and it must not rewrite the table.
     */
    suspend fun writeTableCell(
        tableId: String,
        row: Int,
        col: Int,
        text: String,
        colorIndex: Int,
    )

    // ---- checklists ---------------------------------------------------------
    /**
     * Lists the wall shows, in menu order.
     *
     * Items included, unlike [tables]: a list is short and every caller — the
     * chip row (progress), the list view, the protocol — needs them, so paging
     * them would be complexity for no benefit.
     */
    suspend fun checklists(): List<com.monthbird.app.checklist.Checklist>

    suspend fun checklist(id: String): com.monthbird.app.checklist.Checklist?

    suspend fun upsertChecklist(list: com.monthbird.app.checklist.Checklist)

    suspend fun deleteChecklist(id: String)

    /** Sets or clears the whole list's day. With one, the record is a task. */
    suspend fun scheduleChecklist(id: String, due: java.time.LocalDate?)

    /**
     * Puts the task in a slot, or takes it out of one.
     *
     * A store ignores this for a list with no day: a slot cannot be placed
     * without one, and the two hosts must agree that such a write is a no-op
     * rather than one inventing a date.
     */
    suspend fun slotChecklist(id: String, startMinute: Int?, durationMinutes: Int)

    /** Sets or clears "ping me at". Independent of the slot. */
    suspend fun remindChecklist(id: String, minute: Int?)

    /** Assigns the task to a member fingerprint; "" unassigns. */
    suspend fun assignChecklist(id: String, assignee: String)

    /**
     * Appends an item and returns its id.
     *
     * The id is minted by the store because two writers can append at once and
     * an id derived from a list the *route* read would be handed to both.
     */
    suspend fun addChecklistItem(
        listId: String,
        text: String,
        colorIndex: Int,
    ): String?

    suspend fun writeChecklistItem(
        listId: String,
        itemId: String,
        text: String?,
        done: Boolean?,
        colorIndex: Int,
        remove: Boolean,
    )

    /**
     * Closes a list, applying [leftover] to the lines never ticked.
     *
     * @return the carried-forward list's id, or null when there is none.
     */
    suspend fun closeChecklist(
        listId: String,
        leftover: com.monthbird.app.checklist.Leftover,
        carryTitle: String?,
    ): String?
}

/**
 * What the routes need from ICS feeds. Separate from [HubStore] because it is a
 * different capability: fetching and caching remote data, not owning state.
 */
interface FeedSource {
    val feedsFlow: Flow<List<String>>
    suspend fun feedsWithEvents(): List<FeedSnapshot>
    suspend fun addFeed(url: String, ownerFingerprint: String? = null, name: String = "")
    suspend fun removeFeed(idOrUrl: String)
    suspend fun refreshAll(force: Boolean)
}

/** One parsed feed and the colour it draws with. */
data class FeedSnapshot(
    val calendarId: String,
    val url: String,
    val colorIndex: Int,
    val events: List<com.monthbird.app.ics.IcsEvent>,
)

/**
 * Where uploaded screensaver photos and other host-local files live.
 *
 * Kept as a capability rather than a path so a headless host can put them
 * anywhere and the routes never touch the filesystem.
 */
interface MediaStore {
    fun photoCount(): Int
    suspend fun savePhoto(bytes: ByteArray, extension: String)
}

/**
 * Facts about the host panel that a controller needs but cannot guess: the
 * native logical size (so it can offer the same ratio-locked resolution list)
 * and the default brightness for a device with no stored value.
 */
interface HostInfo {
    val panelWidthDp: Int
    val panelHeightDp: Int
    val defaultBrightness: Int
    /** Process start, so the phone can show uptime instead of guessing. */
    val bootTimeMillis: Long

    /**
     * Hardware capability, asked of the host rather than stored as a setting.
     *
     * A controller must be able to grey out a switch that cannot work on this
     * panel. That is a different question from whether it is turned on, and
     * different again from whether the system is currently muting it, so the
     * three travel separately: capability here, choice in the settings map, and
     * the system's own state in [systemTouchSound].
     *
     * Defaulted to true so a host that has not implemented them — a container,
     * a thin test harness — keeps reporting what it always did rather than
     * suddenly claiming every panel is mute.
     */
    val hasSpeaker: Boolean get() = true
    val hasVibrator: Boolean get() = true

    /**
     * Whether a hardware video decoder exists.
     *
     * Same rule as the speaker: a phone must be able to grey out the video
     * screensaver switch on a panel that cannot decode H.264, instead of
     * offering it and failing when the first clip is shown. A headless host
     * has no screen at all, so it defaults to false — the honest answer for a
     * container is "no video", not "assume yes".
     */
    val hasVideoDecoder: Boolean get() = false

    /**
     * The system's own touch-sound switch, when the host can see it.
     *
     * "Enabled here, muted by the system" is the state that makes a working
     * feature look broken, and it is invisible unless the wall reports it.
     */
    val systemTouchSound: Boolean get() = true
}
