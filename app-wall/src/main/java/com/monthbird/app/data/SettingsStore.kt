package com.monthbird.app.data

import com.monthbird.app.hub.lan.ViewMode
import com.monthbird.app.hub.settings.SettingsCatalog
import com.monthbird.app.hub.model.CalendarNode
import com.monthbird.app.hub.model.CalendarGrant
import com.monthbird.app.hub.model.CalendarKind
import com.monthbird.app.hub.model.CalendarState
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.hub.model.UserNode
import com.monthbird.app.hub.model.FeedSubscription
import com.monthbird.app.hub.model.HubScreen
import com.monthbird.app.hub.model.isOnWall

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.monthbird.app.crypto.DeviceIdentity
import com.monthbird.app.hub.db.LocalEventEntity
import com.monthbird.app.hub.db.openHubDatabase
import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.pairing.PairedController
import com.monthbird.app.pairing.PairingPayload
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

private val Context.dataStore by preferencesDataStore(name = "monthbird")

class SettingsStore private constructor(private val context: Context) {

    /**
     * Local events are memory-first. A controller POST must reach the wall's
     * grid in the next frame, not after a DataStore round-trip; the disk write
     * follows behind. The in-memory list is the single read path for the UI
     * and the LAN server, so both see a mutation immediately.
     */
    private val localEventsState = MutableStateFlow<List<LocalEvent>>(emptyList())
    private val localEventsReady = CompletableDeferred<Unit>()
    private val localEventsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val hubDb by lazy { context.openHubDatabase() }
    private val localEventDao by lazy { hubDb.localEvents() }

    /**
     * Persistence is a single writer queue. Memory is updated under a short
     * monitor lock and the row write is handed off; a slow SQLite commit can
     * never hold up the next UI-visible mutation. Callers that need
     * durability (the LAN server) await the per-op completion.
     */
    private sealed interface EventWrite {
        val done: CompletableDeferred<Unit>
        data class Upsert(val row: LocalEventEntity, override val done: CompletableDeferred<Unit>) : EventWrite
        data class Delete(val id: String, override val done: CompletableDeferred<Unit>) : EventWrite
        /** Debug seeding / restore: upsert every row (ids not in the list are left alone — seeding only owns `seed`-prefixed ids). */
        data class ReplaceAll(
            val rows: List<LocalEventEntity>,
            override val done: CompletableDeferred<Unit>,
        ) : EventWrite
    }

    private val localEventsMemory = Any()
    private val localEventsQueue = kotlinx.coroutines.channels.Channel<EventWrite>(
        kotlinx.coroutines.channels.Channel.UNLIMITED,
    )

    init {
        localEventsScope.launch {
            for (op in localEventsQueue) {
                runCatching {
                    when (op) {
                        is EventWrite.Upsert -> localEventDao.upsert(op.row)
                        is EventWrite.Delete -> localEventDao.delete(op.id)
                        is EventWrite.ReplaceAll -> op.rows.forEach { localEventDao.upsert(it) }
                    }
                }.fold(
                    onSuccess = { op.done.complete(Unit) },
                    onFailure = { op.done.completeExceptionally(it) },
                )
            }
        }
        localEventsScope.launch {
            runCatching {
                var rows = localEventDao.all()
                if (rows.isEmpty()) {
                    // One-time move from the old JSON blob. The key is removed
                    // only after the rows are committed.
                    val legacy = context.dataStore.data.first()[KEY_LOCAL_EVENTS]
                    val migrated = LocalEvent.listFromJson(legacy)
                    if (migrated.isNotEmpty()) {
                        rows = migrated.map(LocalEventEntity::from)
                        localEventDao.insertAll(rows)
                        context.dataStore.edit { it.remove(KEY_LOCAL_EVENTS) }
                    }
                }
                localEventsState.value = rows.map { it.toModel() }
            }
            localEventsReady.complete(Unit)
        }
    }

    companion object {
        private val KEY_FEEDS = stringPreferencesKey("feeds")
        private val KEY_SUBSCRIPTIONS = stringPreferencesKey("feed_subscriptions")
        private val KEY_CALENDARS = stringPreferencesKey("calendars")
        private val KEY_CALENDAR_GRANTS = stringPreferencesKey("calendar_grants")
        private val KEY_MEMBER_PROFILES = stringPreferencesKey("member_profiles")
        private val KEY_USERS = stringPreferencesKey("users")
        private val KEY_PENDING_JOINS = stringPreferencesKey("pending_joins")
        private val KEY_APPROVAL_AUTO = stringPreferencesKey("approval_auto")
        private val KEY_SHELL_RECENTS = stringPreferencesKey("shell_recents")
        private val KEY_SHELL_PINNED = stringPreferencesKey("shell_pinned")
        private val KEY_SHELL_SEEDED = booleanPreferencesKey("shell_pinned_seeded")
        private val KEY_SHELL_ACTIONS = stringPreferencesKey("shell_actions")
        private val KEY_SHELL_ACTIONS_SEEDED =
            booleanPreferencesKey("shell_actions_seeded")

        /** The recents list is a lane, not a history: short and deduped. */
        private const val RECENTS_CAP = 8
        private val KEY_SCREENS = stringPreferencesKey("screens")
        private val KEY_DEVICE_NAME = stringPreferencesKey("device_name")
        private val KEY_KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        private val KEY_LAST_SYNC = longPreferencesKey("last_sync")
        private val KEY_BRIGHTNESS = intPreferencesKey("brightness")
        private val KEY_VIEW_MODE = stringPreferencesKey("view_mode")
        private val KEY_MOTION_MODE = stringPreferencesKey("motion_mode")
        private val KEY_SKIN = stringPreferencesKey("skin")
        private val KEY_ROLE = stringPreferencesKey("role")
        private val KEY_REMINDERS = booleanPreferencesKey("reminders")
        private val KEY_WIZARD_DONE = booleanPreferencesKey("wizard_done")
        private val KEY_ONBOARDING = stringPreferencesKey("onboarding")
        private val KEY_PRIVACY_VERSION = stringPreferencesKey("privacy_version")
        private val KEY_PRIVACY_ACCEPTED_AT = longPreferencesKey("privacy_accepted_at")
        private val KEY_SERVICE_RELATION = stringPreferencesKey("service_relation")

        /** The single "never again" value of the onboarding record. */
        const val ONBOARDING_DONE = "done"

        /** Version of the privacy text this build ships; see the block comment above. */
        const val PRIVACY_VERSION = "2"
        private val KEY_SCREENSAVER = booleanPreferencesKey("screensaver")
        private val KEY_WEATHER_CITY = stringPreferencesKey("weather_city")
        private val KEY_WEATHER_LAT = stringPreferencesKey("weather_lat")
        private val KEY_WEATHER_LON = stringPreferencesKey("weather_lon")
        private val KEY_MESSAGES = stringPreferencesKey("messages")
        private val KEY_FONT_SCALE = stringPreferencesKey("font_scale")
        private val KEY_UI_SCALE = stringPreferencesKey("ui_scale")
        private val KEY_LANGUAGE = stringPreferencesKey("language")
        private val KEY_TIMEZONE = stringPreferencesKey("timezone")
        // Who last set the zone: "manual" or "auto". The zone string alone cannot
        // answer it, and the answer decides whether the network may replace it —
        // a zone the network wrote must not look hand-picked forever.
        private val KEY_TIMEZONE_SOURCE = stringPreferencesKey("timezone_source")
        private val KEY_WEATHER_SOURCE = stringPreferencesKey("weather_source")
        private val KEY_CLOCK_24 = booleanPreferencesKey("clock_24")
        private val KEY_WEEK_START = stringPreferencesKey("week_start")
        private val KEY_TEMP_UNIT = stringPreferencesKey("temp_unit")
        private val KEY_EDGE_INSETS = stringPreferencesKey("edge_insets")
        private val KEY_SS_INTERVAL = intPreferencesKey("ss_interval_s")
        private val KEY_SS_MODE = stringPreferencesKey("ss_mode")
        private val KEY_SS_IDLE_MIN = intPreferencesKey("ss_idle_min")
        private val KEY_LOCAL_EVENTS = stringPreferencesKey("local_events")
        private val KEY_UNIT_ID = stringPreferencesKey("unit_id")
        private val KEY_IDENTITY_SIGN = stringPreferencesKey("identity_sign")
        private val KEY_IDENTITY_SEAL = stringPreferencesKey("identity_seal")
        private val KEY_IDENTITY_SIGN_SEALED = stringPreferencesKey("identity_sign_sealed")
        private val KEY_IDENTITY_SEAL_SEALED = stringPreferencesKey("identity_seal_sealed")
        private val KEY_PAIRED_CONTROLLERS = stringPreferencesKey("paired_controllers")
        private val KEY_PAIRING_SECRET = stringPreferencesKey("pairing_secret")
        private val KEY_PAIRING_SECRET_AT = longPreferencesKey("pairing_secret_at")

        const val MIN_BRIGHTNESS = 10
        const val MAX_BRIGHTNESS = 100
        const val DEFAULT_BRIGHTNESS = 100

        /** Separator between message text and timestamp inside the stored line. */
        private const val SEP = '\u0001'

        @Volatile
        private var instance: SettingsStore? = null

        fun get(context: Context): SettingsStore =
            instance ?: synchronized(this) {
                instance ?: SettingsStore(context.applicationContext).also { instance = it }
            }
    }

    /** Calendar tree; empty only before [ensureCalendarsMigrated] has run. */
    val calendarsFlow: Flow<List<CalendarNode>> = context.dataStore.data.map { prefs ->
        CalendarNode.listFromJson(prefs[KEY_CALENDARS]).filterNot { it.deleted }
    }

    val calendarGrantsFlow: Flow<List<CalendarGrant>> = context.dataStore.data.map { prefs ->
        CalendarGrant.listFromJson(prefs[KEY_CALENDAR_GRANTS])
    }

    /** Structured subscriptions derived from ICS child calendars. */
    val subscriptionsFlow: Flow<List<FeedSubscription>> = context.dataStore.data.map { prefs ->
        val raw = prefs[KEY_CALENDARS]
        if (raw == null) {
            FeedSubscription.listFromJson(prefs[KEY_SUBSCRIPTIONS])
                .ifEmpty { legacySubscriptions(prefs[KEY_FEEDS]) }
        } else {
            CalendarNode.listFromJson(raw)
                .filter { !it.deleted && it.kind == CalendarKind.ICS && it.state == CalendarState.CHILD }
                .mapNotNull { node ->
                    val url = node.url ?: return@mapNotNull null
                    FeedSubscription(
                        id = node.id,
                        url = url,
                        name = node.name,
                        ownerFingerprint = node.ownerFp,
                        colorIndex = node.colorIndex,
                        addedAt = node.createdAt,
                    )
                }
        }
    }

    /** Feed URLs, kept for older controllers and the existing refresh paths. */
    val feedsFlow: Flow<List<String>> = subscriptionsFlow.map { list -> list.map { it.url } }

    /** Calendars (and their children) the shared wall is allowed to render. */
    val onWallCalendarIdsFlow: Flow<Set<String>> = calendarsFlow.map { nodes ->
        nodes.filter { it.isOnWall(nodes) }.map { it.id }.toSet()
    }

    /** ICS URLs whose calendars are on the wall; null-free and stable for filtering. */
    val onWallFeedUrlsFlow: Flow<Set<String>> = calendarsFlow.map { nodes ->
        nodes.filter { it.isOnWall(nodes) }.mapNotNull { it.url }.toSet()
    }

    private fun legacySubscriptions(raw: String?): List<FeedSubscription> =
        raw?.split('\n')?.filter { it.isNotBlank() }?.mapIndexedNotNull { index, url ->
            FeedSubscription.create(url, colorIndex = index % MemberProfile.COLOR_COUNT)
        } ?: emptyList()

    /**
     * One-time conversion: create the wall's MAIN "Family" calendar and hang
     * every existing subscription below it as a CHILD ICS node.
     */
    suspend fun ensureCalendarsMigrated() {
        context.dataStore.edit { prefs ->
            if (prefs[KEY_CALENDARS] != null) return@edit
            val subscriptions = FeedSubscription.listFromJson(prefs[KEY_SUBSCRIPTIONS])
                .ifEmpty { legacySubscriptions(prefs[KEY_FEEDS]) }
            val now = System.currentTimeMillis()
            val root = CalendarNode.root(now)
            val children = subscriptions.map { sub ->
                CalendarNode(
                    id = sub.id,
                    name = sub.name.ifBlank { sub.url },
                    kind = CalendarKind.ICS,
                    state = CalendarState.CHILD,
                    parentId = root.id,
                    sourceKey = sub.id,
                    url = sub.url,
                    ownerFp = sub.ownerFingerprint,
                    colorIndex = sub.colorIndex,
                    createdAt = sub.addedAt.takeIf { it > 0 } ?: now,
                    updatedAt = now,
                )
            }
            prefs[KEY_CALENDARS] = CalendarNode.listToJson(listOf(root) + children)
            prefs.remove(KEY_SUBSCRIPTIONS)
            prefs.remove(KEY_FEEDS)
        }
    }

    /** Legacy setter used by the ICS repository; keeps ICS children in sync. */
    suspend fun setSubscriptions(feeds: List<FeedSubscription>) {
        ensureCalendarsMigrated()
        val now = System.currentTimeMillis()
        val existing = calendars()
        val root = existing.firstOrNull { it.isRoot } ?: CalendarNode.root(now)
        val nonIcs = existing.filterNot {
            it.kind == CalendarKind.ICS && it.state == CalendarState.CHILD
        }
        val icsNodes = feeds.map { sub ->
            CalendarNode(
                id = sub.id,
                name = sub.name.ifBlank { sub.url },
                kind = CalendarKind.ICS,
                state = CalendarState.CHILD,
                parentId = root.id,
                sourceKey = sub.id,
                url = sub.url,
                ownerFp = sub.ownerFingerprint,
                colorIndex = sub.colorIndex,
                createdAt = sub.addedAt.takeIf { it > 0 } ?: now,
                updatedAt = now,
            )
        }
        setCalendars((nonIcs + icsNodes).ifEmpty { listOf(root) })
    }

    suspend fun calendars(): List<CalendarNode> =
        CalendarNode.listFromJson(context.dataStore.data.first()[KEY_CALENDARS])

    /** Drops the tree and its grants; the next read rebuilds the root. */
    suspend fun resetCalendars() {
        context.dataStore.edit {
            it.remove(KEY_CALENDARS)
            it.remove(KEY_CALENDAR_GRANTS)
            it.remove(KEY_SUBSCRIPTIONS)
            it.remove(KEY_FEEDS)
        }
    }

    suspend fun setCalendars(nodes: List<CalendarNode>) {
        context.dataStore.edit { it[KEY_CALENDARS] = CalendarNode.listToJson(nodes) }
    }

    suspend fun upsertCalendar(node: CalendarNode) {
        ensureCalendarsMigrated()
        val updated = calendars().filterNot { it.id == node.id } + node
        setCalendars(updated)
    }

    /** Soft-deletes a node; children of a removed parent are removed too. */
    suspend fun deleteCalendar(id: String) {
        ensureCalendarsMigrated()
        val now = System.currentTimeMillis()
        setCalendars(
            calendars().map {
                if (it.id == id || it.parentId == id) {
                    it.copy(deleted = true, updatedAt = now)
                } else it
            }
        )
        setCalendarGrants(calendarGrants().filterNot { it.calendarId == id })
    }

    suspend fun calendarGrants(): List<CalendarGrant> =
        CalendarGrant.listFromJson(context.dataStore.data.first()[KEY_CALENDAR_GRANTS])

    suspend fun setCalendarGrants(grants: List<CalendarGrant>) {
        context.dataStore.edit { it[KEY_CALENDAR_GRANTS] = CalendarGrant.listToJson(grants) }
    }

    suspend fun upsertCalendarGrant(grant: CalendarGrant) {
        val updated = calendarGrants()
            .filterNot { it.calendarId == grant.calendarId && it.granteeFp == grant.granteeFp } +
            grant
        setCalendarGrants(updated)
    }

    suspend fun removeCalendarGrant(calendarId: String, granteeFp: String) {
        setCalendarGrants(
            calendarGrants().filterNot {
                it.calendarId == calendarId && it.granteeFp == granteeFp
            }
        )
    }

    /** Per-wall member appearance; missing entries fall back to the paired name. */
    val memberProfilesFlow: Flow<List<MemberProfile>> = context.dataStore.data.map { prefs ->        MemberProfile.listFromJson(prefs[KEY_MEMBER_PROFILES])
    }

    suspend fun memberProfiles(): List<MemberProfile> =
        MemberProfile.listFromJson(context.dataStore.data.first()[KEY_MEMBER_PROFILES])

    suspend fun memberProfile(fingerprint: String): MemberProfile? =
        memberProfiles().firstOrNull { it.fingerprint == fingerprint }

    suspend fun upsertMemberProfile(profile: MemberProfile) {
        val updated = memberProfiles().filterNot { it.fingerprint == profile.fingerprint } + profile
        context.dataStore.edit {
            it[KEY_MEMBER_PROFILES] = MemberProfile.listToJson(updated)
        }
    }

    // ---- users (SERVICE_MODEL 4.1) ------------------------------------------
    // A user is a person, not a device: it can exist before any phone is
    // paired, which is what a local administrator is.

    /** Observed users, for UI that lists the household's people. */
    val usersFlow: Flow<List<UserNode>> = context.dataStore.data.map { prefs ->
        UserNode.listFromJson(prefs[KEY_USERS])
    }

    suspend fun users(): List<UserNode> =
        UserNode.listFromJson(context.dataStore.data.first()[KEY_USERS])

    suspend fun user(userId: String): UserNode? =
        users().firstOrNull { it.id == userId }

    suspend fun upsertUser(user: UserNode) {
        val updated = users().filterNot { it.id == user.id } + user
        context.dataStore.edit {
            it[KEY_USERS] = UserNode.listToJson(updated)
        }
    }

    suspend fun deleteUser(userId: String) {
        context.dataStore.edit {
            it[KEY_USERS] = UserNode.listToJson(users().filterNot { u -> u.id == userId })
        }
    }

    // ---- join approvals (SERVICE_MODEL 4.1) ----------------------------------

    suspend fun pendingJoins(): List<com.monthbird.app.hub.model.PendingJoinRecord> =
        com.monthbird.app.hub.model.PendingJoinRecord.listFromJson(
            context.dataStore.data.first()[KEY_PENDING_JOINS]
        )

    suspend fun upsertPendingJoin(record: com.monthbird.app.hub.model.PendingJoinRecord) {
        val updated = pendingJoins().filterNot { it.pendingId == record.pendingId } + record
        context.dataStore.edit {
            it[KEY_PENDING_JOINS] = com.monthbird.app.hub.model.PendingJoinRecord.listToJson(updated)
        }
    }

    suspend fun removePendingJoin(pendingId: String) {
        context.dataStore.edit {
            it[KEY_PENDING_JOINS] = com.monthbird.app.hub.model.PendingJoinRecord.listToJson(
                pendingJoins().filterNot { it.pendingId == pendingId }
            )
        }
    }

    suspend fun autoApproveFps(): List<String> =
        stringListFromJson(context.dataStore.data.first()[KEY_APPROVAL_AUTO])

    suspend fun addAutoApproveFp(fingerprint: String) {
        context.dataStore.edit {
            it[KEY_APPROVAL_AUTO] = stringListToJson(autoApproveFps() + fingerprint)
        }
    }

    suspend fun removeAutoApproveFp(fingerprint: String) {
        context.dataStore.edit {
            it[KEY_APPROVAL_AUTO] = stringListToJson(autoApproveFps() - fingerprint)
        }
    }

    // ---- shell navigation (SHELL_NAV §1/§3) -----------------------------------
    // One usage record feeds both the recent slot and the panel's left column
    // (同源共用, §5). Pinned slots are the user's own picks, capped, refused
    // when full — see ShellLogic.

    suspend fun shellRecents(): List<String> =
        stringListFromJson(context.dataStore.data.first()[KEY_SHELL_RECENTS])

    /** Puts [id] at the head, deduped, capped: recents are a short list. */
    suspend fun recordShellUse(id: String) {
        context.dataStore.edit {
            val updated = (listOf(id) + stringListFromJsonSync(it[KEY_SHELL_RECENTS]))
                .distinct()
                .take(RECENTS_CAP)
            it[KEY_SHELL_RECENTS] = stringListToJsonSync(updated)
        }
    }

    /** One-time seeding of the default pinned slots; false before it ran. */
    suspend fun shellPinnedSeeded(): Boolean =
        context.dataStore.data.first()[KEY_SHELL_SEEDED] ?: false

    suspend fun markShellPinnedSeeded() {
        context.dataStore.edit { it[KEY_SHELL_SEEDED] = true }
    }

    /**
     * The three slots are POSITIONS, not a compacting list (产品决定
     * 2026-12-06): removing a pin leaves its slot empty, later pins never
     * slide forward. Unfilled slots are stored as "" and render as the
     * bordered-plus empty slot.
     */
    suspend fun shellPinned(): List<String> =
        stringListFromJson(context.dataStore.data.first()[KEY_SHELL_PINNED])

    /** False when the slots are full — the caller refuses, never replaces. */
    suspend fun addShellPinned(id: String): Boolean {
        val pinned = shellPinned()
        if (id in pinned) return true
        val slots = pinned.toMutableList()
        while (slots.size < com.monthbird.app.ui.shell.ShellLogic.PINNED_MAX) slots.add("")
        val at = slots.indexOf("")
        if (at < 0) return false
        slots[at] = id
        context.dataStore.edit {
            it[KEY_SHELL_PINNED] = stringListToJsonSync(slots)
        }
        return true
    }

    suspend fun removeShellPinned(id: String) {
        context.dataStore.edit {
            val slots = stringListFromJsonSync(it[KEY_SHELL_PINNED]).toMutableList()
            val at = slots.indexOf(id)
            if (at >= 0) slots[at] = ""
            it[KEY_SHELL_PINNED] = stringListToJsonSync(slots)
        }
    }

    /**
     * Edit-mode drag = SWAP, not insert (NAVBAR_CONTENT §5): five fixed cells
     * make the outcome of a swap uniquely predictable. Positions only, so an
     * empty slot can receive a dragged pin and vice versa.
     */
    suspend fun swapShellPinned(a: Int, b: Int) {
        if (a == b || a < 0 || b < 0 ||
            a >= com.monthbird.app.ui.shell.ShellLogic.PINNED_MAX ||
            b >= com.monthbird.app.ui.shell.ShellLogic.PINNED_MAX
        ) return
        context.dataStore.edit {
            val slots = stringListFromJsonSync(it[KEY_SHELL_PINNED]).toMutableList()
            while (slots.size < com.monthbird.app.ui.shell.ShellLogic.PINNED_MAX) slots.add("")
            val tmp = slots[a]
            slots[a] = slots[b]
            slots[b] = tmp
            it[KEY_SHELL_PINNED] = stringListToJsonSync(slots)
        }
    }

    /**
     * The status bar's action slots — same positional model as the nav bar's
     * pinned slots (产品决定 2026-12-06): fixed positions, removing leaves the
     * slot empty, unfilled slots store "".
     */
    suspend fun shellActions(): List<String> =
        stringListFromJson(context.dataStore.data.first()[KEY_SHELL_ACTIONS])

    suspend fun shellActionsSeeded(): Boolean =
        context.dataStore.data.first()[KEY_SHELL_ACTIONS_SEEDED] ?: false

    suspend fun markShellActionsSeeded() {
        context.dataStore.edit { it[KEY_SHELL_ACTIONS_SEEDED] = true }
    }

    /** False when the slots are full — the caller refuses, never replaces. */
    suspend fun addShellAction(id: String): Boolean {
        val slots = shellActions().toMutableList()
        if (id in slots) return true
        while (slots.size < com.monthbird.app.ui.shell.ShellLogic.ACTION_MAX) slots.add("")
        val at = slots.indexOf("")
        if (at < 0) return false
        slots[at] = id
        context.dataStore.edit { it[KEY_SHELL_ACTIONS] = stringListToJsonSync(slots) }
        return true
    }

    suspend fun removeShellAction(id: String) {
        context.dataStore.edit {
            val slots = stringListFromJsonSync(it[KEY_SHELL_ACTIONS]).toMutableList()
            val at = slots.indexOf(id)
            if (at >= 0) slots[at] = ""
            it[KEY_SHELL_ACTIONS] = stringListToJsonSync(slots)
        }
    }

    private suspend fun stringListToJson(items: List<String>): String {
        val arr = org.json.JSONArray()
        items.forEach { arr.put(it) }
        return arr.toString()
    }

    private suspend fun stringListFromJson(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).map { arr.optString(it) }
        }.getOrDefault(emptyList())
    }

    /** Non-suspend twin of [stringListToJson] for use inside `edit { }`. */
    private fun stringListToJsonSync(items: List<String>): String {
        val arr = org.json.JSONArray()
        items.forEach { arr.put(it) }
        return arr.toString()
    }

    /** Non-suspend twin of [stringListFromJson] for use inside `edit { }`. */
    private fun stringListFromJsonSync(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).map { arr.optString(it) }
        }.getOrDefault(emptyList())
    }

    /** Backfills profiles for controllers paired before profiles existed. */
    suspend fun ensureMemberProfilesMigrated() {        val controllers = pairedControllers()
        if (controllers.isEmpty()) return
        var profiles = memberProfiles()
        val missing = controllers.filter { c -> profiles.none { it.fingerprint == c.fingerprint } }
        if (missing.isEmpty()) return
        missing.forEach { c ->
            profiles = profiles + MemberProfile(
                fingerprint = c.fingerprint,
                displayName = c.name.ifBlank { "Member" },
                colorIndex = MemberProfile.nextColor(profiles),
                updatedAt = c.pairedAt,
            )
        }
        context.dataStore.edit {
            it[KEY_MEMBER_PROFILES] = MemberProfile.listToJson(profiles)
        }
    }

    suspend fun removeMemberProfile(fingerprint: String) {
        val updated = memberProfiles().filterNot { it.fingerprint == fingerprint }
        context.dataStore.edit {
            it[KEY_MEMBER_PROFILES] = MemberProfile.listToJson(updated)
        }
    }

    /** Test isolation / factory-style reset: forget every per-wall profile. */
    suspend fun clearMemberProfiles() {
        context.dataStore.edit { it.remove(KEY_MEMBER_PROFILES) }
    }

    // ---- screens -----------------------------------------------------------
    //
    // The panels this hub drives. Stored as one JSON array so a screen is a
    // single record — id, name, tier, overrides — rather than a key per panel
    // per setting, which would grow a preference key for every screen a
    // household ever pairs.

    /**
     * Every screen this hub drives, the hub's own first.
     *
     * The local panel is synthesised rather than stored: it is not a record
     * anyone registered, it is the device itself, and a hub with no second panel
     * must still report one screen rather than an empty list that reads as "no
     * display". Its name follows the wall's device name so renaming the wall in
     * settings renames the row too.
     */
    val screensFlow: Flow<List<HubScreen>> = context.dataStore.data.map { prefs ->
        listOf(HubScreen.local(prefs[KEY_DEVICE_NAME].orEmpty())) +
            HubScreen.listFromJson(prefs[KEY_SCREENS]).filterNot { it.id == HubScreen.LOCAL_ID }
    }

    suspend fun screens(): List<HubScreen> =
        listOf(HubScreen.local(deviceName())) +
            HubScreen.listFromJson(context.dataStore.data.first()[KEY_SCREENS])
                .filterNot { it.id == HubScreen.LOCAL_ID }

    /** Stores [screen], keeping the overrides it already had. */
    suspend fun upsertScreen(screen: HubScreen) {
        val existing = screens()
        val previous = existing.firstOrNull { it.id == screen.id }
        val merged = screen.copy(overrides = previous?.overrides ?: screen.overrides)
        val next = existing.filterNot { it.id == screen.id } + merged
        context.dataStore.edit { it[KEY_SCREENS] = HubScreen.listToJson(next) }
    }

    /** Removes a screen. False for the hub's own panel, which is not a record. */
    suspend fun removeScreen(id: String): Boolean {
        if (id == HubScreen.LOCAL_ID) return false
        val existing = screens()
        val next = existing.filterNot { it.id == id }
        if (next.size == existing.size) return false
        context.dataStore.edit { it[KEY_SCREENS] = HubScreen.listToJson(next) }
        return true
    }

    /** Writes or clears one screen-scoped override. */
    suspend fun setScreenOverride(id: String, settingId: String, value: String?) {
        val existing = screens()
        val next = existing.map {
            if (it.id != id) return@map it
            val overrides = it.overrides.toMutableMap()
            if (value == null) overrides.remove(settingId) else overrides[settingId] = value
            it.copy(overrides = overrides)
        }
        context.dataStore.edit { it[KEY_SCREENS] = HubScreen.listToJson(next) }
    }

    /** Friendly name shown on controllers; empty means "use the model name". */
    val deviceNameFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_DEVICE_NAME] ?: ""
    }

    suspend fun deviceName(): String =
        context.dataStore.data.first()[KEY_DEVICE_NAME] ?: ""

    suspend fun setDeviceName(name: String) {
        context.dataStore.edit { it[KEY_DEVICE_NAME] = name.trim().take(32) }
    }

    val keepScreenOnFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_KEEP_SCREEN_ON] ?: true
    }

    val lastSyncFlow: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[KEY_LAST_SYNC] ?: 0L
    }

    // ---- the generic settings surface --------------------------------------
    //
    // Every catalog setting as one map, so a headless hub and this wall read the
    // same names and no longer drift (the headless store shipped "ss_interval"
    // while this one used "ss_interval_s", and a setting written through one
    // host read back as its default on the other).
    //
    // No second copy and no migration file: the catalog ids were chosen to be
    // exactly the preference names already in use, so the map is a projection of
    // Preferences rather than a parallel store. That also means an install that
    // predates this code needs nothing done to it.

    private fun readCatalog(prefs: androidx.datastore.preferences.core.Preferences)
        : Map<String, String> {
        val out = HashMap<String, String>(SettingsCatalog.ALL.size)
        for (def in SettingsCatalog.ALL) {
            // One Preferences instance holds all three primitive kinds; reading
            // by type through the same key name is what lets the catalog stay a
            // table of ids rather than of key objects.
            val value: String? = when (def.type) {
                // Typed reads, because Preferences keys are typed: asking for an
                // Int under a String key throws rather than returning null.
                SettingsCatalog.Type.BOOL ->
                    prefs[booleanPreferencesKey(def.id)]?.toString()
                SettingsCatalog.Type.INT ->
                    prefs[intPreferencesKey(def.id)]?.toString()
                SettingsCatalog.Type.ENUM, SettingsCatalog.Type.STRING ->
                    prefs[stringPreferencesKey(def.id)]
            }
            if (value != null && def.accepts(value)) out[def.id] = value
        }
        // Defaults fill anything absent, so a reader never has to decide what a
        // missing key means.
        SettingsCatalog.defaults.forEach { (id, v) -> out.putIfAbsent(id, v) }
        return out
    }

    val settingsFlow: Flow<Map<String, String>> =
        context.dataStore.data.map { readCatalog(it) }

    /**
     * The parent this hub mirrors, or blank when it owns its calendar.
     *
     * On the store rather than only on the hub port because two hosts read it
     * outside a request: the LAN server restores the link at start-up, and the
     * settings page shows what is configured. Both are legitimate readers of a
     * stored household fact.
     */
    val relayParentFlow: Flow<String> = settingsFlow.map { it["relay_parent"].orEmpty() }
    val relayParentSignKeyFlow: Flow<String> =
        settingsFlow.map { it["relay_parent_sign"].orEmpty() }
    val relayParentSealKeyFlow: Flow<String> =
        settingsFlow.map { it["relay_parent_seal"].orEmpty() }

    /**
     * Writes one catalog id under its own preference key.
     *
     * The type has to be recovered from the catalog, because Preferences stores
     * typed keys: writing a Boolean under an Int key throws rather than storing
     * something odd.
     */
    /** One-shot read of a catalog setting as its stored text. */
    suspend fun valueOnce(id: String, default: String): String =
        context.dataStore.data.map { prefs ->
            when (SettingsCatalog.get(id)?.type) {
                SettingsCatalog.Type.BOOL -> prefs[booleanPreferencesKey(id)]?.toString()
                SettingsCatalog.Type.INT -> prefs[intPreferencesKey(id)]?.toString()
                else -> prefs[stringPreferencesKey(id)]
            } ?: default
        }.first()

    suspend fun setSetting(id: String, value: String) {
        val def = SettingsCatalog.get(id) ?: return
        if (!def.accepts(value)) return
        context.dataStore.edit { prefs ->
            when (def.type) {
                SettingsCatalog.Type.BOOL ->
                    prefs[booleanPreferencesKey(id)] = value.toBoolean()
                SettingsCatalog.Type.INT ->
                    value.toIntOrNull()?.let { prefs[intPreferencesKey(id)] = it }
                SettingsCatalog.Type.ENUM, SettingsCatalog.Type.STRING ->
                    prefs[stringPreferencesKey(id)] = value
            }
            // `timezone` arrives here from a paired phone, which is a person
            // choosing a zone. Recording the source keeps the automatic fixer
            // from overwriting a controller's choice on the next start.
            if (id == "timezone") {
                prefs[KEY_TIMEZONE_SOURCE] = if (value.isBlank()) "" else "manual"
            }
        }
    }

    /** Screen brightness percent [MIN_BRIGHTNESS, MAX_BRIGHTNESS]; applied to the window. */
    val brightnessFlow: Flow<Int> = context.dataStore.data.map { prefs ->
        (prefs[KEY_BRIGHTNESS] ?: DEFAULT_BRIGHTNESS).coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
    }

    val viewModeFlow: Flow<ViewMode> = context.dataStore.data.map { prefs ->
        ViewMode.from(prefs[KEY_VIEW_MODE])
    }

    /** Motion level id ("speed"/"balanced"/"comfort"); blank = device default. */
    val motionModeFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_MOTION_MODE] ?: ""
    }

    /** Skin id; unknown values fall back to CLASSIC. */
    val skinFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_SKIN] ?: "clay"
    }

    /** Device role chosen at first run: "wall" | "control" | null (not chosen). */
    val roleFlow: Flow<String?> = context.dataStore.data.map { prefs ->
        prefs[KEY_ROLE]
    }

    /** Event reminders (VALARM-driven notifications); also settable over the LAN protocol. */
    val remindersFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_REMINDERS] ?: true
    }

    // ---- spoken briefing -------------------------------------------------
    // Projected from the settings map the catalog drives, not given their own
    // preference keys: a briefing is an ordinary setting, and a second store
    // for it is exactly the drift SettingsParityTest exists to prevent.

    val voiceBriefingFlow: Flow<Boolean> = settingsFlow.map { it["voice_briefing"] == "true" }

    val voiceHourFlow: Flow<Int> = settingsFlow.map { it["voice_hour"]?.toIntOrNull() ?: 7 }

    val voiceIncludeTasksFlow: Flow<Boolean> =
        settingsFlow.map { it["voice_include_tasks"] != "false" }

    val voiceProviderFlow: Flow<String> =
        settingsFlow.map { it["voice_provider"].orEmpty().ifBlank { "device" } }

    val voiceRemoteEndpointFlow: Flow<String> =
        settingsFlow.map { it["voice_remote_endpoint"].orEmpty() }

    val voiceRemoteKeyFlow: Flow<String> =
        settingsFlow.map { it["voice_remote_key"].orEmpty() }

    // ---- assistant (experimental) ----------------------------------------
    // Endpoint, model and key are configuration; the key is read only to send the
    // request and is never echoed to the UI. A blank one of the three means the
    // assistant is "not set up", not broken.

    val assistantEndpointFlow: Flow<String> =
        settingsFlow.map { it["assistant_endpoint"].orEmpty() }

    val assistantModelFlow: Flow<String> =
        settingsFlow.map { it["assistant_model"].orEmpty() }

    val assistantKeyFlow: Flow<String> =
        settingsFlow.map { it["assistant_key"].orEmpty() }

    val assistantSkillFlow: Flow<String> =
        settingsFlow.map { it["assistant_skill"].orEmpty() }

    // ASSISTANT_IDENTITY §7: the orb's visibility switch, per panel. Default
    // true — the assistant is an entry, not a secret; hiding is one long-press
    // away and reversible from the assistant settings page.
    val assistantEntryFlow: Flow<Boolean> =
        settingsFlow.map { it["assistant_entry"] != "false" }

    // ---- voice input (experimental) --------------------------------------
    // Wake word then speech recognition then the assistant. The switch is the
    // only thing stored here; whether a recogniser exists and whether the
    // microphone permission was granted are device facts, not settings.

    val voiceWakeFlow: Flow<Boolean> = settingsFlow.map { it["voice_wake"] == "true" }

    val voiceWakePhrasesFlow: Flow<String> =
        settingsFlow.map { it["voice_wake_phrases"].orEmpty() }

    // ---- full-screen alert -------------------------------------------------
    // The panel is in a room and nobody is watching the notification shade, so a
    // reminder that only posts a notification is not a reminder. These three
    // decide what the wall does when one fires.

    val fullscreenAlarmFlow: Flow<Boolean> =
        settingsFlow.map { it["alarm_fullscreen"] != "false" }

    val alarmRepeatMinFlow: Flow<Int> =
        settingsFlow.map { it["alarm_repeat_min"]?.toIntOrNull() ?: 5 }

    val alarmSnoozeMinFlow: Flow<Int> =
        settingsFlow.map { it["alarm_snooze_min"]?.toIntOrNull() ?: 10 }

    // ---- mirror panel ------------------------------------------------------

    /**
     * The hub this panel shows, as host or host:port. Empty means this device is
     * the wall and owns its own calendar.
     *
     * A mirror holds no calendar of its own, so this is the difference between
     * "the device that knows what is on Thursday" and "a screen showing it".
     */
    val mirrorHubFlow: Flow<String> =
        settingsFlow.map { it["mirror_hub"].orEmpty().trim() }

    /** "data" (draw locally) or "frame" (show the hub's rendered image). */
    val mirrorTierFlow: Flow<String> =
        settingsFlow.map { it["mirror_tier"].orEmpty().ifBlank { "data" } }

    // ---- onboarding record --------------------------------------------------
    //
    // One record, not one boolean per step. `wizardDone` alone could not tell
    // "skipped" from "filled in" (both wrote the same flag), and the gate was
    // `!wizardDone && feeds.isEmpty()` — a disjunction that grows unreadable
    // with every step the wizard gains. Values:
    //
    //   ""          not started (or a pre-onboarding install; see the flow)
    //   "in:<step>" mid-flow, resumable at <step>
    //   "done"      finished or deliberately skipped — the only state that
    //               keeps the onboarding from ever showing again

    /** The onboarding record; see the block comment above for the values. */
    val onboardingFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_ONBOARDING].orEmpty()
    }

    /**
     * True only when onboarding reached "done".
     *
     * Installs that finished the old wizard have `KEY_WIZARD_DONE` set and no
     * record; they are migrated by reading, never rewritten, so an upgrade
     * does not replay the wizard on a wall that has been running for months.
     */
    val onboardingDoneFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_ONBOARDING] == ONBOARDING_DONE ||
            prefs[KEY_WIZARD_DONE] == true
    }

    suspend fun setOnboardingDone() {
        context.dataStore.edit { it[KEY_ONBOARDING] = ONBOARDING_DONE }
    }

    /** Marks the flow as mid-way so a killed process resumes, not replays. */
    suspend fun setOnboardingStep(step: String) {
        context.dataStore.edit { it[KEY_ONBOARDING] = "in:" + step.take(32) }
    }

    // ---- privacy consent ----------------------------------------------------
    // FIRST_RUN §5.2: a boolean consents forever to a text nobody can read
    // any more. The version travels with raw/privacy.txt — bump both or
    // neither — and a changed version triggers one confirm screen, not a
    // replay of the whole onboarding.

    /** The version the user last agreed to; empty on a legacy or fresh install. */
    val privacyAcceptedVersionFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_PRIVACY_VERSION].orEmpty()
    }

    suspend fun acceptPrivacy(version: String) {
        context.dataStore.edit {
            it[KEY_PRIVACY_VERSION] = version
            it[KEY_PRIVACY_ACCEPTED_AT] = System.currentTimeMillis()
        }
    }

    /**
     * The personal device's chosen service relation (FIRST_RUN §4b: bind to a
     * household calendar / stay local / sign in). An onboarding-time intent,
     * not a protocol setting: the account path does not exist yet (batch 6),
     * and no peer needs to see it.
     */
    val serviceRelationFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_SERVICE_RELATION].orEmpty()
    }

    suspend fun setServiceRelation(relation: String) {
        context.dataStore.edit { it[KEY_SERVICE_RELATION] = relation.take(32) }
    }

    /** Photo screensaver mode (replaces the calendar grid while on). */
    val screensaverFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_SCREENSAVER] ?: false
    }

    /** Weather location: display name + coordinates (empty = weather off). */
    val weatherCityFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_WEATHER_CITY] ?: ""
    }

    val weatherLatFlow: Flow<Double> = context.dataStore.data.map { prefs ->
        prefs[KEY_WEATHER_LAT]?.toDoubleOrNull() ?: 0.0
    }

    val weatherLonFlow: Flow<Double> = context.dataStore.data.map { prefs ->
        prefs[KEY_WEATHER_LON]?.toDoubleOrNull() ?: 0.0
    }

    /** Screensaver slide interval in seconds (15..3600, default 5 min). */
    val ssIntervalFlow: Flow<Int> = context.dataStore.data.map { prefs ->
        (prefs[KEY_SS_INTERVAL] ?: 300).coerceIn(15, 3600)
    }

    /** Screensaver slide order: "sequence" or "shuffle". */
    val ssModeFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_SS_MODE] ?: "sequence"
    }

    /** Minutes of no interaction before the wall enters the screensaver. */
    val ssIdleMinFlow: Flow<Int> = context.dataStore.data.map { prefs ->
        (prefs[KEY_SS_IDLE_MIN] ?: 5).coerceIn(1, 60)
    }

    suspend fun setSsIdleMin(minutes: Int) {
        context.dataStore.edit { it[KEY_SS_IDLE_MIN] = minutes.coerceIn(1, 60) }
    }

    suspend fun setSsInterval(seconds: Int) {
        context.dataStore.edit { it[KEY_SS_INTERVAL] = seconds.coerceIn(15, 3600) }
    }

    suspend fun setSsMode(mode: String) {
        context.dataStore.edit { it[KEY_SS_MODE] = if (mode == "shuffle") "shuffle" else "sequence" }
    }

    /** Message board: newest first, newest 20 kept ("text<sep>at" lines). */
    val messagesFlow: Flow<List<Pair<String, Long>>> = context.dataStore.data.map { prefs ->
        prefs[KEY_MESSAGES]?.split('\n')?.filter { it.isNotBlank() }?.map { line ->
            val i = line.indexOf(SEP)
            if (i > 0) line.substring(0, i) to (line.substring(i + 1).toLongOrNull() ?: 0L)
            else line to 0L
        } ?: emptyList()
    }

    /** Font-size multiplier string ("0.85" / "1.0" / "1.15" / "1.3"). */
    val fontScaleFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_FONT_SCALE] ?: "1.0"
    }

    /**
     * UI-size multiplier from the resolution picker ("1.0", "1.25", …).
     * Separate from [fontScaleFlow]: this moves the whole layout, that moves
     * only text.
     */
    val uiScaleFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_UI_SCALE] ?: "1.0"
    }

    suspend fun setUiScale(raw: String) {
        val parsed = DisplayScale.parseScale(raw)
        context.dataStore.edit { it[KEY_UI_SCALE] = DisplayScale.formatScale(parsed) }
    }

    /** App language as a BCP-47 tag; empty = follow the system. */
    val languageFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_LANGUAGE] ?: ""
    }

    /** Display timezone id; empty = the device's zone. */
    val timezoneFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_TIMEZONE] ?: ""
    }

    /** true = 24h clock, false = 12h (AM/PM). */
    val clock24Flow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_CLOCK_24] ?: true
    }

    /** "monday" / "sunday" / "" = follow locale. */
    val weekStartFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_WEEK_START] ?: ""
    }

    /** "C" or "F". */
    val tempUnitFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_TEMP_UNIT] ?: "C"
    }

    /**
     * Frame occlusion as left, top, right, bottom in dp; empty = build
     * default. Stored as "l,t,r,b" so the four values change atomically.
     */
    val edgeInsetsFlow: Flow<List<Int>> = context.dataStore.data.map { prefs ->
        com.monthbird.app.hub.lan.EdgeInsetCodec.decode(prefs[KEY_EDGE_INSETS])
    }

    suspend fun setEdgeInsets(insets: List<Int>) {
        val encoded = com.monthbird.app.hub.lan.EdgeInsetCodec.encode(insets)
        context.dataStore.edit {
            if (encoded == null) it.remove(KEY_EDGE_INSETS)
            else it[KEY_EDGE_INSETS] = encoded
        }
    }

    /** Locally-created events, birthdays and anniversaries (JSON array). */
    /** Memory-first: emits before the disk write completes. */
    val localEventsFlow: StateFlow<List<LocalEvent>> = localEventsState

    /** Synchronous snapshot for LAN handlers and optimistic reads. */
    fun localEventsSnapshot(): List<LocalEvent> = localEventsState.value

    suspend fun addLocalEvent(event: LocalEvent) {
        localEventsReady.await()
        val done = CompletableDeferred<Unit>()
        synchronized(localEventsMemory) {
            // Idempotent by id: a retried op must not duplicate the event.
            localEventsState.value =
                localEventsState.value.filterNot { it.id == event.id } + event
            localEventsQueue.trySend(EventWrite.Upsert(LocalEventEntity.from(event), done))
        }
        // Memory is already visible; wait only for the row to be durable.
        done.await()
    }

    /**
     * Bulk replace (debug seeding, restores): one memory swap + a queue of
     * row deletes/upserts. Idempotent by id like [addLocalEvent].
     */
    suspend fun replaceLocalEvents(events: List<LocalEvent>) {
        localEventsReady.await()
        val done = CompletableDeferred<Unit>()
        synchronized(localEventsMemory) {
            localEventsState.value = events
            localEventsQueue.trySend(EventWrite.ReplaceAll(events.map {
                LocalEventEntity.from(it)
            }, done))
        }
        done.await()
    }

    suspend fun removeLocalEvent(id: String) {
        localEventsReady.await()
        val done = CompletableDeferred<Unit>()
        var enqueued = false
        synchronized(localEventsMemory) {
            val current = localEventsState.value
            val updated = current.filterNot { it.id == id }
            if (updated.size != current.size) {
                localEventsState.value = updated
                localEventsQueue.trySend(EventWrite.Delete(id, done))
                enqueued = true
            }
        }
        if (enqueued) done.await()
    }

    suspend fun setClock24(on: Boolean) {
        context.dataStore.edit { it[KEY_CLOCK_24] = on }
    }

    suspend fun setWeekStart(day: String) {
        context.dataStore.edit { it[KEY_WEEK_START] = day }
    }

    suspend fun setTempUnit(unit: String) {
        context.dataStore.edit { it[KEY_TEMP_UNIT] = if (unit == "F") "F" else "C" }
    }

    suspend fun setFontScale(raw: String) {
        context.dataStore.edit { it[KEY_FONT_SCALE] = raw }
    }

    suspend fun setLanguage(tag: String) {
        context.dataStore.edit { it[KEY_LANGUAGE] = tag }
    }

    /**
     * Stores the display zone and records who set it.
     *
     * The source is not decoration: the network may overwrite a zone it wrote
     * itself when the wall moves, but must never overwrite one a person typed.
     * Storing only the string made those two cases identical, so an automatic
     * zone looked hand-picked the moment it was applied and never updated again.
     */
    suspend fun setTimezone(id: String, fromNetwork: Boolean = false) {
        context.dataStore.edit {
            it[KEY_TIMEZONE] = id
            it[KEY_TIMEZONE_SOURCE] = when {
                // Clearing the field hands control back to whatever is enabled.
                id.isBlank() -> ""
                fromNetwork -> "auto"
                else -> "manual"
            }
        }
    }

    /** True when the current zone was written by the network, not by a person. */
    val timezoneFromNetworkFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_TIMEZONE_SOURCE] == "auto"
    }

    /**
     * True when a person set the zone explicitly.
     *
     * Three states, not two: "manual", "auto", and nothing at all. The empty
     * state is every zone stored before the source was recorded, and it must
     * not be mistaken for either. Treating it as manual would make an existing
     * zone un-overwritable forever, so switching automatic time zone on would
     * appear to do nothing; treating it as auto would let the network replace a
     * zone someone may have typed. The honest answer is that it is unknown, and
     * only an explicit "manual" blocks the network.
     */
    val timezoneIsManualFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_TIMEZONE_SOURCE] == "manual"
    }

    suspend fun setRole(role: String) {
        context.dataStore.edit { it[KEY_ROLE] = role }
    }

    /**
     * Erases this device's calendar data and household wiring, in place.
     *
     * This is what makes the onboarding's subtitle true — "switching later
     * erases the calendar data on this device" — so it ships in the same
     * release as that sentence (ONBOARDING §6): a promise the code did not
     * keep was the exact defect this exists to remove.
     *
     * Scope: content (subscriptions, local events, messages, the calendar
     * tree and its grants) and wiring (paired controllers, member profiles,
     * pairing secret, relay parent, mirror endpoint). Deliberately kept:
     * this device's identity (`unit_id`, the identity vault — a device does
     * not stop being the hardware it is), display and locale preferences,
     * the weather place, crash records, and the onboarding record itself.
     *
     * Only DataStore keys live here; the files and databases the keys point
     * at (the ICS page cache, screensaver photos, tables, checklists) are
     * cleared by the caller, which is the only place that can reach them.
     */
    suspend fun wipeCalendarData() {
        context.dataStore.edit { prefs ->
            for (key in listOf(
                KEY_FEEDS, KEY_SUBSCRIPTIONS, KEY_LOCAL_EVENTS, KEY_MESSAGES,
                KEY_CALENDARS, KEY_CALENDAR_GRANTS, KEY_SCREENS,
                KEY_PAIRED_CONTROLLERS, KEY_MEMBER_PROFILES,
                KEY_PAIRING_SECRET, KEY_PAIRING_SECRET_AT,
            )) {
                prefs.remove(key)
            }
            // Household wiring stored through the generic catalog path, under
            // each definition's own key: who this hub follows, who this panel
            // mirrors, and which table or checklist the view pointed at (the
            // targets are about to be deleted with the rest).
            for (id in listOf(
                "relay_parent", "relay_parent_sign", "relay_parent_seal",
                "mirror_hub", "mirror_tier", "render_node",
                "table_id", "checklist_id",
            )) {
                prefs.remove(stringPreferencesKey(id))
            }
        }
    }

    /**
     * Stable identity of this wall unit, generated once. Controllers use it to
     * address the unit across transports (LAN, tunnel) instead of relying on
     * an IP that changes with the network.
     */
    suspend fun unitId(): String {
        val existing = context.dataStore.data.map { it[KEY_UNIT_ID] }.first()
        if (!existing.isNullOrBlank()) return existing
        val generated = java.util.UUID.randomUUID().toString()
        context.dataStore.edit { it[KEY_UNIT_ID] = generated }
        return generated
    }

    suspend fun setReminders(enabled: Boolean) {
        context.dataStore.edit { it[KEY_REMINDERS] = enabled }
    }

    suspend fun setScreensaver(on: Boolean) {
        context.dataStore.edit { it[KEY_SCREENSAVER] = on }
    }

    /** Weather city, with the same who-set-it rule as [setTimezone]. */
    suspend fun setWeatherLocation(
        city: String,
        lat: Double,
        lon: Double,
        fromNetwork: Boolean = false,
    ) {
        context.dataStore.edit {
            it[KEY_WEATHER_CITY] = city
            it[KEY_WEATHER_LAT] = lat.toString()
            it[KEY_WEATHER_LON] = lon.toString()
            it[KEY_WEATHER_SOURCE] = when {
                city.isBlank() -> ""
                fromNetwork -> "auto"
                else -> "manual"
            }
        }
    }

    /** True when the current weather city was written by the network. */
    val weatherFromNetworkFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_WEATHER_SOURCE] == "auto"
    }

    /** True when a person picked the weather city explicitly. See [timezoneIsManualFlow]. */
    val weatherIsManualFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_WEATHER_SOURCE] == "manual"
    }

    /** Prepends a message, keeps newest 20. */
    suspend fun addMessage(text: String, at: Long) {
        val clean = text.replace('\n', ' ').replace(SEP, ' ').take(200)
        if (clean.isBlank()) return
        context.dataStore.edit { prefs ->
            val old = prefs[KEY_MESSAGES]?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()
            prefs[KEY_MESSAGES] = (listOf("$clean$SEP$at") + old).take(20).joinToString("\n")
        }
    }

    suspend fun setSkin(id: String) {
        context.dataStore.edit { it[KEY_SKIN] = id }
    }

    /** Legacy URL-list setter; owner-less subscriptions are family/public. */
    suspend fun setFeeds(feeds: List<String>) {
        setSubscriptions(
            feeds.mapIndexedNotNull { index, url ->
                FeedSubscription.create(url, colorIndex = index % MemberProfile.COLOR_COUNT)
            }
        )
    }

    suspend fun setKeepScreenOn(enabled: Boolean) {
        context.dataStore.edit { it[KEY_KEEP_SCREEN_ON] = enabled }
    }

    suspend fun setLastSync(atMs: Long) {
        context.dataStore.edit { it[KEY_LAST_SYNC] = atMs }
    }

    suspend fun setBrightness(percent: Int) {
        context.dataStore.edit { it[KEY_BRIGHTNESS] = percent.coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS) }
    }

    suspend fun setViewMode(mode: ViewMode) {
        context.dataStore.edit { it[KEY_VIEW_MODE] = mode.name }
    }

    suspend fun setMotionMode(id: String) {
        context.dataStore.edit { it[KEY_MOTION_MODE] = id }
    }

    // --- Pairing / device identity -------------------------------------------

    private val identityLock = kotlinx.coroutines.sync.Mutex()
    @Volatile
    private var cachedIdentity: DeviceIdentity? = null
    private val vault by lazy { IdentityVault() }

    /**
     * This device's long-lived identity, generated on first use.
     *
     * The two Tink keysets are wrapped by [IdentityVault] with a non-exportable
     * Android Keystore key before they reach DataStore. Keysets written by older
     * builds in plain text are migrated on first read. The decrypted identity is
     * cached in memory: every authenticated LAN request needs it, and Keystore
     * unwrap is far too slow for that path.
     */
    suspend fun identity(): DeviceIdentity {
        cachedIdentity?.let { return it }
        return identityLock.withLock {
            cachedIdentity ?: loadIdentity().also { cachedIdentity = it }
        }
    }

    private suspend fun loadIdentity(): DeviceIdentity {
        val prefs = context.dataStore.data.first()
        val sealedSign = prefs[KEY_IDENTITY_SIGN_SEALED]
        val sealedSeal = prefs[KEY_IDENTITY_SEAL_SEALED]
        if (!sealedSign.isNullOrBlank() && !sealedSeal.isNullOrBlank()) {
            val sign = vault.unwrap(sealedSign)
            val seal = vault.unwrap(sealedSeal)
            if (sign != null && seal != null) {
                val restored = runCatching { DeviceIdentity.restore(sign, seal) }.getOrNull()
                if (restored != null) return restored
            }
            // The Keystore key is gone (factory reset, keystore reset) or the
            // blobs are corrupt. Pairing must keep working, so rotate and let
            // controllers re-pair; the wall UI shows the new QR.
            android.util.Log.w(
                "MBIdentity",
                "sealed identity unreadable; rotating — paired controllers must re-pair",
            )
            return DeviceIdentity.generate().also { storeIdentity(it) }
        }

        // Legacy plaintext keysets: wrap, store, and drop the plain copy.
        val sign = prefs[KEY_IDENTITY_SIGN]
        val seal = prefs[KEY_IDENTITY_SEAL]
        if (!sign.isNullOrBlank() && !seal.isNullOrBlank()) {
            val legacy = runCatching { DeviceIdentity.restore(sign, seal) }.getOrNull()
            if (legacy != null) {
                storeIdentity(legacy)
                return legacy
            }
        }
        return DeviceIdentity.generate().also { storeIdentity(it) }
    }

    private suspend fun storeIdentity(identity: DeviceIdentity) {
        val (sign, seal) = identity.exportPrivate()
        val sealedSign = runCatching { vault.wrap(sign) }.getOrNull()
        val sealedSeal = runCatching { vault.wrap(seal) }.getOrNull()
        if (sealedSign == null || sealedSeal == null) {
            // A device with a broken Keystore still has to pair; keep the old
            // plaintext behaviour and retry the wrap on the next launch.
            context.dataStore.edit {
                it[KEY_IDENTITY_SIGN] = sign
                it[KEY_IDENTITY_SEAL] = seal
            }
            return
        }
        context.dataStore.edit {
            it[KEY_IDENTITY_SIGN_SEALED] = sealedSign
            it[KEY_IDENTITY_SEAL_SEALED] = sealedSeal
            it.remove(KEY_IDENTITY_SIGN)
            it.remove(KEY_IDENTITY_SEAL)
        }
    }

    suspend fun pairedControllers(): List<PairedController> {
        val raw = context.dataStore.data.first()[KEY_PAIRED_CONTROLLERS] ?: return emptyList()
        val parsed = runCatching {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val hasRole = o.has("role")
                PairedController(
                    fingerprint = o.getString("fingerprint"),
                    signKey = o.getString("sign_key"),
                    sealKey = o.getString("seal_key"),
                    name = o.optString("name", "Phone"),
                    pairedAt = o.optLong("paired_at", 0L),
                    role = ControllerRole.parse(o.optString("role")),
                ) to hasRole
            }
        }.getOrDefault(emptyList())
        // Pre-role installs had no access control. Keep them working by making
        // the first record the owner and the rest editors, then persist once.
        if (parsed.any { !it.second }) {
            var ownerAssigned = parsed.any { it.second && it.first.role == ControllerRole.OWNER }
            val fixed = parsed.map { (controller, hasRole) ->
                if (hasRole) controller
                else controller.copy(
                    role = if (!ownerAssigned) {
                        ownerAssigned = true
                        ControllerRole.OWNER
                    } else ControllerRole.EDITOR
                )
            }
            saveControllers(fixed)
            return fixed
        }
        return parsed.map { it.first }
    }

    suspend fun addPairedController(controller: PairedController) {
        val updated = (pairedControllers().filterNot { it.fingerprint == controller.fingerprint } +
            controller)
        saveControllers(updated)
    }

    suspend fun removePairedController(fingerprint: String) {
        saveControllers(pairedControllers().filterNot { it.fingerprint == fingerprint })
    }

    /**
     * Changes one controller's role. Returns false when the fingerprint is not
     * paired; callers must enforce who may change whom before calling.
     */
    suspend fun setControllerRole(fingerprint: String, role: ControllerRole): Boolean {
        val controllers = pairedControllers()
        if (controllers.none { it.fingerprint == fingerprint }) return false
        saveControllers(controllers.map {
            if (it.fingerprint == fingerprint) it.copy(role = role) else it
        })
        return true
    }

    private suspend fun saveControllers(controllers: List<PairedController>) {
        val arr = org.json.JSONArray()
        controllers.forEach {
            arr.put(
                org.json.JSONObject()
                    .put("fingerprint", it.fingerprint)
                    .put("sign_key", it.signKey)
                    .put("seal_key", it.sealKey)
                    .put("name", it.name)
                    .put("paired_at", it.pairedAt)
                    .put("role", it.role.name.lowercase())
            )
        }
        context.dataStore.edit { it[KEY_PAIRED_CONTROLLERS] = arr.toString() }
    }

    suspend fun clearPairing() {
        context.dataStore.edit {
            it.remove(KEY_PAIRED_CONTROLLERS)
            it.remove(KEY_PAIRING_SECRET)
            it.remove(KEY_PAIRING_SECRET_AT)
        }
    }

    /**
     * Lost-phone escape hatch: forget every controller and rotate the wall
     * identity, so old pinned keys can never come back.
     */
    suspend fun resetPairing() {
        context.dataStore.edit {
            it.remove(KEY_PAIRED_CONTROLLERS)
            it.remove(KEY_PAIRING_SECRET)
            it.remove(KEY_PAIRING_SECRET_AT)
            it.remove(KEY_IDENTITY_SIGN)
            it.remove(KEY_IDENTITY_SEAL)
            it.remove(KEY_IDENTITY_SIGN_SEALED)
            it.remove(KEY_IDENTITY_SEAL_SEALED)
        }
        // Next identity() generates and stores a fresh keypair.
        cachedIdentity = null
    }

    /**
     * Secret shown in the wall's QR code. Rotated when missing or older than
     * [maxAgeSeconds] so a photographed code stops working.
     */
    suspend fun pairingSecret(maxAgeSeconds: Long = 600): String {
        val prefs = context.dataStore.data.first()
        val current = prefs[KEY_PAIRING_SECRET]
        val createdAt = prefs[KEY_PAIRING_SECRET_AT] ?: 0L
        val age = System.currentTimeMillis() / 1000 - createdAt
        if (!current.isNullOrBlank() && age <= maxAgeSeconds) return current
        return rotatePairingSecret()
    }

    suspend fun pairingSecretCreatedAt(): Long =
        context.dataStore.data.first()[KEY_PAIRING_SECRET_AT] ?: 0L

    suspend fun rotatePairingSecret(): String {
        val fresh = PairingPayload.newSecret()
        context.dataStore.edit {
            it[KEY_PAIRING_SECRET] = fresh
            it[KEY_PAIRING_SECRET_AT] = System.currentTimeMillis() / 1000
        }
        return fresh
    }
}
