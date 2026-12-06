package com.monthbird.app.hub.host

import com.monthbird.app.hub.lan.EdgeInsetCodec
import com.monthbird.app.hub.lan.FeedSnapshot
import com.monthbird.app.hub.lan.FeedSource
import com.monthbird.app.hub.lan.HubStore
import com.monthbird.app.hub.lan.MediaStore
import com.monthbird.app.hub.lan.SyncPage
import com.monthbird.app.hub.lan.ViewMode
import com.monthbird.app.hub.settings.SettingsCatalog
import com.monthbird.app.hub.model.CalendarGrant
import com.monthbird.app.hub.model.CalendarNode
import com.monthbird.app.hub.model.UserNode
import com.monthbird.app.hub.model.FeedSubscription
import com.monthbird.app.hub.model.HubScreen
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.pairing.PairedController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A filesystem-backed hub store for a headless host.
 *
 * Deliberately plain: the same state the Android build keeps in DataStore,
 * written as JSON files under one directory. It exists so a hub can run on a NAS
 * or an always-on box today, and so the protocol can be exercised without
 * Android in the loop.
 *
 * This is the smallest thing that can be correct. Room is already a dependency
 * and would carry the entity model, but the settings half is a bag of scalars
 * and rewriting them into a schema would add migration surface for no gain.
 */
class FileHubStore(private val dir: File) : HubStore {

    private val file = File(dir, "hub-state.json")
    private val lock = Any()

    private var state: JSONObject = run {
        dir.mkdirs()
        if (file.exists()) {
            runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
        } else JSONObject()
    }

    private val subscriptions = MutableStateFlow(readSubscriptions())
    private val lastSync = MutableStateFlow(long("last_sync", 0L))

    /**
     * Every catalog setting, one map.
     *
     * Seeded from [SettingsCatalog.defaults] and then overlaid with whatever the
     * file holds, so a key added to the catalog appears here without this class
     * being edited — and a key removed from it disappears rather than lingering
     * as dead state. Legacy keys are translated on the way in: this store
     * shipped `ss_interval` / `ss_idle` before the catalog existed, and a
     * household that had tuned its screensaver timing must not be reset by a
     * rename.
     */
    @Volatile
    private var settings: Map<String, String> = readSettings()
    private val settingsFlowState = MutableStateFlow(settings)

    private fun readSettings(): Map<String, String> {
        val merged = SettingsCatalog.defaults.toMutableMap()
        val keys = state.keys()
        while (keys.hasNext()) {
            val raw = keys.next()
            val id = SettingsCatalog.canonical(raw)
            val def = SettingsCatalog.get(id) ?: continue
            // Accept only values the catalog would accept. A hand-edited file
            // must not be able to put the hub in a state its own validator
            // rejects, which would make the setting unreadable *and* unwritable.
            val value = state.optString(raw, def.default)
            if (def.accepts(value)) merged[id] = value
        }
        return merged
    }

    override val settingsFlow: Flow<Map<String, String>> get() = settingsFlowState.asStateFlow()

    override suspend fun setSetting(id: String, value: String) {
        synchronized(lock) {
            settings = settings + (id to value)
            state.put(id, value)
            persist()
        }
        settingsFlowState.value = settings
    }

    // ---- small typed accessors over the JSON state -------------------------

    private fun string(key: String, fallback: String = ""): String =
        state.optString(key, fallback)

    private fun boolean(key: String, fallback: Boolean): Boolean =
        state.optBoolean(key, fallback)

    private fun integer(key: String, fallback: Int): Int = state.optInt(key, fallback)

    private fun long(key: String, fallback: Long): Long = state.optLong(key, fallback)

    private fun put(key: String, value: Any?) {
        state.put(key, value ?: JSONObject.NULL)
        persist()
    }

    private fun persist() = synchronized(lock) {
        dir.mkdirs()
        file.writeText(state.toString())
    }

    private fun array(key: String): JSONArray =
        state.optJSONArray(key) ?: JSONArray().also { state.put(key, it) }

    private fun readSubscriptions(): List<FeedSubscription> =
        FeedSubscription.listFromJson(state.optString("subscriptions", null))

    // ---- calendar tree ------------------------------------------------------

    override suspend fun ensureCalendarsMigrated() = synchronized(lock) {
        if (state.has("calendars")) return@synchronized
        val now = System.currentTimeMillis()
        val root = CalendarNode.root(now)
        state.put("calendars", CalendarNode.listToJson(listOf(root)))
        persist()
    }

    override suspend fun calendars(): List<CalendarNode> =
        CalendarNode.listFromJson(state.optString("calendars", null))

    override suspend fun upsertCalendar(node: CalendarNode) {
        val nodes = calendars().filterNot { it.id == node.id } + node
        synchronized(lock) {
            state.put("calendars", CalendarNode.listToJson(nodes))
            persist()
        }
    }

    override suspend fun deleteCalendar(id: String) {
        val nodes = calendars().map { if (it.id == id) it.copy(deleted = true) else it }
        synchronized(lock) {
            state.put("calendars", CalendarNode.listToJson(nodes))
            persist()
        }
    }

    // ---- users (SERVICE_MODEL 4.1) ------------------------------------------

    override suspend fun users(): List<UserNode> =
        UserNode.listFromJson(state.optString("users", null))

    override suspend fun user(userId: String): UserNode? =
        users().firstOrNull { it.id == userId }

    override suspend fun upsertUser(user: UserNode) {
        val nodes = users().filterNot { it.id == user.id } + user
        synchronized(lock) {
            state.put("users", UserNode.listToJson(nodes))
            persist()
        }
    }

    override suspend fun deleteUser(userId: String) {
        val nodes = users().filterNot { it.id == userId }
        synchronized(lock) {
            state.put("users", UserNode.listToJson(nodes))
            persist()
        }
    }

    // ---- join approvals (SERVICE_MODEL 4.1) ----------------------------------

    override suspend fun pendingJoins(): List<com.monthbird.app.hub.model.PendingJoinRecord> =
        com.monthbird.app.hub.model.PendingJoinRecord.listFromJson(state.optString("pending_joins", null))

    override suspend fun upsertPendingJoin(record: com.monthbird.app.hub.model.PendingJoinRecord) {
        val nodes = pendingJoins().filterNot { it.pendingId == record.pendingId } + record
        synchronized(lock) {
            state.put("pending_joins", com.monthbird.app.hub.model.PendingJoinRecord.listToJson(nodes))
            persist()
        }
    }

    override suspend fun removePendingJoin(pendingId: String) {
        val nodes = pendingJoins().filterNot { it.pendingId == pendingId }
        synchronized(lock) {
            state.put("pending_joins", com.monthbird.app.hub.model.PendingJoinRecord.listToJson(nodes))
            persist()
        }
    }

    override suspend fun autoApproveFps(): List<String> {
        val arr = state.optJSONArray("approval_auto") ?: return emptyList()
        return (0 until arr.length()).map { arr.optString(it) }
    }

    override suspend fun addAutoApproveFp(fingerprint: String) {
        synchronized(lock) {
            val arr = state.optJSONArray("approval_auto") ?: org.json.JSONArray()
            arr.put(fingerprint)
            state.put("approval_auto", arr)
            persist()
        }
    }

    override suspend fun removeAutoApproveFp(fingerprint: String) {
        synchronized(lock) {
            val arr = state.optJSONArray("approval_auto") ?: org.json.JSONArray()
            val out = org.json.JSONArray()
            for (i in 0 until arr.length()) {
                if (arr.optString(i) != fingerprint) out.put(arr.optString(i))
            }
            state.put("approval_auto", out)
            persist()
        }
    }

    override suspend fun calendarGrants(): List<CalendarGrant> =
        CalendarGrant.listFromJson(state.optString("grants", null))

    override suspend fun upsertCalendarGrant(grant: CalendarGrant) {
        val grants = calendarGrants()
            .filterNot { it.calendarId == grant.calendarId && it.granteeFp == grant.granteeFp } +
            grant
        synchronized(lock) {
            state.put("grants", CalendarGrant.listToJson(grants))
            persist()
        }
    }

    override suspend fun removeCalendarGrant(calendarId: String, granteeFp: String) {
        val grants = calendarGrants()
            .filterNot { it.calendarId == calendarId && it.granteeFp == granteeFp }
        synchronized(lock) {
            state.put("grants", CalendarGrant.listToJson(grants))
            persist()
        }
    }

    // ---- local events -------------------------------------------------------

    override fun localEventsSnapshot(): List<LocalEvent> =
        LocalEvent.listFromJson(state.optString("events", null))

    override suspend fun addLocalEvent(event: LocalEvent) = synchronized(lock) {
        val events = localEventsSnapshot().filterNot { it.id == event.id } + event
        state.put("events", LocalEvent.listToJson(events))
        persist()
    }

    override suspend fun removeLocalEvent(id: String) = synchronized(lock) {
        val events = localEventsSnapshot().filterNot { it.id == id }
        state.put("events", LocalEvent.listToJson(events))
        persist()
    }

    // ---- subscriptions ------------------------------------------------------

    override val subscriptionsFlow: Flow<List<FeedSubscription>> get() = subscriptions.asStateFlow()

    override suspend fun setSubscriptions(feeds: List<FeedSubscription>) = synchronized(lock) {
        val arr = JSONArray().apply { feeds.forEach { put(it.toJson()) } }
        state.put("subscriptions", arr)
        persist()
        subscriptions.value = feeds
    }

    // ---- screens ------------------------------------------------------------

    /**
     * The hub's own panel plus every registered mirror.
     *
     * Built by name from the file on each call rather than cached in a Flow,
     * because the list is small, changes rarely, and a stale cache here would
     * show a screen as offline long after it came back. The hub's own screen is
     * always first and always present: it is not a registration, it is the
     * device.
     */
    override val screensFlow: Flow<List<HubScreen>> = settingsFlow.map {
        val stored = HubScreen.listFromJson(state.optString("screens", null))
        val now = System.currentTimeMillis() / 1000
        listOf(HubScreen.local(deviceName())) +
            stored.filter { s -> s.id != HubScreen.LOCAL_ID }
                .map { s -> HubScreen.withLiveness(s, now) }
    }

    override suspend fun upsertScreen(screen: HubScreen) {
        if (screen.id == HubScreen.LOCAL_ID) return
        synchronized(lock) {
            val existing = HubScreen.listFromJson(state.optString("screens", null))
            // Overrides are the screen's own opinion and arrive from the
            // controller; a panel reporting in must not be able to blank them by
            // omitting them from its registration message.
            val previous = existing.firstOrNull { it.id == screen.id }
            val merged = screen.copy(overrides = previous?.overrides ?: screen.overrides)
            val next = existing.filterNot { it.id == screen.id } + merged
            state.put("screens", HubScreen.listToJson(next))
            persist()
        }
    }

    override suspend fun removeScreen(id: String): Boolean {
        if (id == HubScreen.LOCAL_ID) return false
        synchronized(lock) {
            val existing = HubScreen.listFromJson(state.optString("screens", null))
            val next = existing.filterNot { it.id == id }
            if (next.size == existing.size) return false
            state.put("screens", HubScreen.listToJson(next))
            persist()
        }
        return true
    }

    override suspend fun setScreenOverride(id: String, settingId: String, value: String?) {
        if (id == HubScreen.LOCAL_ID) {
            // The hub's own screen *is* the hub: its "override" would be a second
            // copy of a value the settings map already holds. Writing it through
            // there is both simpler and the only shape that cannot drift.
            if (value != null) setSetting(settingId, value)
            return
        }
        synchronized(lock) {            val existing = HubScreen.listFromJson(state.optString("screens", null))
            val screen = existing.firstOrNull { it.id == id } ?: return
            val overrides = screen.overrides.toMutableMap()
            if (value == null) overrides.remove(settingId) else overrides[settingId] = value
            val next = existing.map {
                if (it.id == id) it.copy(overrides = overrides) else it
            }
            state.put("screens", HubScreen.listToJson(next))
            persist()
        }
    }

    // ---- members and controllers -------------------------------------------

    override suspend fun ensureMemberProfilesMigrated() = Unit

    override suspend fun memberProfiles(): List<MemberProfile> =
        MemberProfile.listFromJson(state.optString("profiles", null))

    override suspend fun memberProfile(fingerprint: String): MemberProfile? =
        memberProfiles().firstOrNull { it.fingerprint == fingerprint }

    override suspend fun upsertMemberProfile(profile: MemberProfile) {
        val profiles = memberProfiles().filterNot { it.fingerprint == profile.fingerprint } +
            profile
        synchronized(lock) {
            state.put("profiles", MemberProfile.listToJson(profiles))
            persist()
        }
    }

    override suspend fun pairedControllers(): List<PairedController> =
        readControllers(state.optJSONArray("controllers"))

    private fun readControllers(arr: JSONArray?): List<PairedController> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val fp = o.optString("fingerprint")
                if (fp.isEmpty()) continue
                add(
                    PairedController(
                        fingerprint = fp,
                        signKey = o.optString("sign_key"),
                        sealKey = o.optString("seal_key"),
                        name = o.optString("name"),
                        pairedAt = o.optLong("paired_at"),
                        role = ControllerRole.parse(o.optString("role")),
                    )
                )
            }
        }
    }

    private fun controllersJson(list: List<PairedController>): JSONArray = JSONArray().apply {
        list.forEach { c ->
            put(
                JSONObject()
                    .put("fingerprint", c.fingerprint)
                    .put("sign_key", c.signKey)
                    .put("seal_key", c.sealKey)
                    .put("name", c.name)
                    .put("paired_at", c.pairedAt)
                    .put("role", c.role.name.lowercase())
            )
        }
    }

    override suspend fun addPairedController(controller: PairedController) {
        val list = pairedControllers().filterNot { it.fingerprint == controller.fingerprint } +
            controller
        synchronized(lock) {
            state.put("controllers", controllersJson(list))
            persist()
        }
    }

    override suspend fun removePairedController(fingerprint: String) {
        val list = pairedControllers().filterNot { it.fingerprint == fingerprint }
        synchronized(lock) {
            state.put("controllers", controllersJson(list))
            persist()
        }
    }

    override suspend fun setControllerRole(fingerprint: String, role: ControllerRole): Boolean {
        val list = pairedControllers()
        val target = list.firstOrNull { it.fingerprint == fingerprint } ?: return false
        synchronized(lock) {
            val updated = list.map {
                if (it.fingerprint == fingerprint) target.copy(role = role) else it
            }
            state.put("controllers", controllersJson(updated))
            persist()
        }
        return true
    }

    // ---- relay (sub-hub) ----------------------------------------------------

    override val relayParentFlow: Flow<String> = settingsFlow.map { it[RELAY_PARENT].orEmpty() }

    override val relayParentSignKeyFlow: Flow<String> =
        settingsFlow.map { it[RELAY_PARENT_SIGN].orEmpty() }

    override val relayParentSealKeyFlow: Flow<String> =
        settingsFlow.map { it[RELAY_PARENT_SEAL].orEmpty() }

    override suspend fun setRelayParent(address: String, signKey: String, sealKey: String) {
        setSetting(RELAY_PARENT, address.trim())
        setSetting(RELAY_PARENT_SIGN, signKey.trim())
        setSetting(RELAY_PARENT_SEAL, sealKey.trim())
    }

    override suspend fun clearRelayParent() {
        setSetting(RELAY_PARENT, "")
        setSetting(RELAY_PARENT_SIGN, "")
        setSetting(RELAY_PARENT_SEAL, "")
    }

    // ---- device identity ----------------------------------------------------

    override suspend fun identity(): com.monthbird.app.crypto.DeviceIdentity = synchronized(lock) {
        val raw = state.optString("identity", null)
        if (raw != null) {
            val parts = raw.split('.')
            if (parts.size == 2) {
                return@synchronized com.monthbird.app.crypto.DeviceIdentity.restore(parts[0], parts[1])
            }
        }
        val fresh = com.monthbird.app.crypto.DeviceIdentity.generate()
        val (sign, seal) = fresh.exportPrivate()
        state.put("identity", "$sign.$seal")
        persist()
        fresh
    }

    override suspend fun unitId(): String = synchronized(lock) {
        val existing = state.optString("unit_id", "")
        if (existing.isNotEmpty()) return@synchronized existing
        val id = java.util.UUID.randomUUID().toString().replace("-", "").take(16)
        state.put("unit_id", id)
        persist()
        id
    }

    override suspend fun deviceName(): String = string("device_name", "")

    override suspend fun setDeviceName(name: String) = put("device_name", name)

    override suspend fun pairingSecret(maxAgeSeconds: Long): String = synchronized(lock) {
        val now = System.currentTimeMillis() / 1000
        val created = long("pairing_created", 0L)
        val secret = string("pairing_secret", "")
        if (secret.isNotEmpty() && now - created < maxAgeSeconds) {
            return@synchronized secret
        }
        // PairingPayload.newSecret() rather than a locally sized random block:
        // the payload parser checks for exactly SECRET_BYTES, so a 24-byte
        // secret made every headless hub's code unparseable — a code that looks
        // valid and is refused by the one parser that matters.
        val fresh = com.monthbird.app.pairing.PairingPayload.newSecret()
        state.put("pairing_secret", fresh)
        state.put("pairing_created", now)
        persist()
        fresh
    }

    override suspend fun rotatePairingSecret(): String = synchronized(lock) {
        // PairingPayload.newSecret() rather than a locally sized random block:
        // the payload parser checks for exactly SECRET_BYTES, so a 24-byte
        // secret made every headless hub's code unparseable — a code that looks
        // valid and is refused by the one parser that matters.
        val fresh = com.monthbird.app.pairing.PairingPayload.newSecret()
        state.put("pairing_secret", fresh)
        state.put("pairing_created", System.currentTimeMillis() / 1000)
        persist()
        fresh
    }

    // ---- wall settings ------------------------------------------------------

    // Typed accessors are decodes of [settingsFlow], not separate state.
    //
    // They exist because dozens of call sites read them; keeping them as
    // properties of one map is what prevents the drift this refactor is
    // fixing. The id strings here are the only spelling outside the catalog,
    // and [SettingsParityTest] walks the catalog to prove every one resolves.

    private fun <T : Any> decode(id: String, parse: (String) -> T?, fallback: T): Flow<T> =
        settingsFlow.map { (it[id] ?: SettingsCatalog.default(id)).let(parse) ?: fallback }

    override val keepScreenOnFlow: Flow<Boolean>
        get() = decode("keep_screen_on", String::toBoolean, true)
    override val brightnessFlow: Flow<Int>
        get() = decode("brightness", { it.toIntOrNull() }, 100)
    override val viewModeFlow: Flow<ViewMode>
        get() = decode("view_mode", { ViewMode.from(it) }, ViewMode.MONTH)
    override val skinFlow: Flow<String>
        get() = decode("skin", { it }, "classic")
    override val remindersFlow: Flow<Boolean>
        get() = decode("reminders", String::toBoolean, true)
    override val screensaverFlow: Flow<Boolean>
        get() = decode("screensaver", String::toBoolean, false)
    override val ssIntervalFlow: Flow<Int>
        get() = decode("ss_interval_s", { it.toIntOrNull() }, 300)
    override val ssIdleMinFlow: Flow<Int>
        get() = decode("ss_idle_min", { it.toIntOrNull() }, 5)
    override val ssModeFlow: Flow<String>
        get() = decode("ss_mode", { it }, "sequence")
    override val lastSyncFlow: Flow<Long> get() = lastSync.asStateFlow()

    override suspend fun setKeepScreenOn(on: Boolean) = setSetting("keep_screen_on", on.str())
    override suspend fun setBrightness(value: Int) = setSetting("brightness", value.toString())
    override suspend fun setViewMode(mode: ViewMode) =
        setSetting("view_mode", mode.name.lowercase())
    override suspend fun setSkin(name: String) = setSetting("skin", name)
    override suspend fun setReminders(on: Boolean) = setSetting("reminders", on.str())
    override suspend fun setScreensaver(on: Boolean) = setSetting("screensaver", on.str())
    override suspend fun setSsInterval(seconds: Int) =
        setSetting("ss_interval_s", seconds.toString())
    override suspend fun setSsIdleMin(minutes: Int) = setSetting("ss_idle_min", minutes.toString())
    override suspend fun setSsMode(mode: String) = setSetting("ss_mode", mode)

    // ---- display and localisation ------------------------------------------

    override val fontScaleFlow: Flow<String> get() = decode("font_scale", { it }, "1.0")
    override val uiScaleFlow: Flow<String> get() = decode("ui_scale", { it }, "1.0")
    override val languageFlow: Flow<String> get() = decode("language", { it }, "")
    override val timezoneFlow: Flow<String> get() = decode("timezone", { it }, "")
    override val clock24Flow: Flow<Boolean> get() = decode("clock_24", String::toBoolean, true)
    override val weekStartFlow: Flow<String> get() = decode("week_start", { it }, "")
    override val tempUnitFlow: Flow<String> get() = decode("temp_unit", { it }, "C")
    override val motionModeFlow: Flow<String> get() = decode("motion", { it }, "")

    override suspend fun setFontScale(scale: String) = setSetting("font_scale", scale)
    override suspend fun setUiScale(scale: String) = setSetting("ui_scale", scale)
    override suspend fun setLanguage(tag: String) = setSetting("language", tag)
    override suspend fun setTimezone(zoneId: String) = setSetting("timezone", zoneId)
    override suspend fun setClock24(on: Boolean) = setSetting("clock_24", on.str())
    override suspend fun setWeekStart(day: String) = setSetting("week_start", day)
    override suspend fun setTempUnit(unit: String) = setSetting("temp_unit", unit)
    override suspend fun setMotionMode(mode: String) = setSetting("motion", mode)

    override val edgeInsetsFlow: Flow<List<Int>> =
        settingsFlow.map { EdgeInsetCodec.decode(it["edge_insets"] ?: "") }

    override suspend fun setEdgeInsets(insets: List<Int>) =
        setSetting("edge_insets", EdgeInsetCodec.encode(insets) ?: "")

    private fun Boolean.str() = if (this) "true" else "false"

    // ---- message board ------------------------------------------------------

    override suspend fun addMessage(text: String, at: Long) = synchronized(lock) {
        val arr = array("messages")
        arr.put(JSONObject().put("text", text).put("at", at))
        // Keep the newest twenty, like the app does.
        while (arr.length() > 20) arr.remove(0)
        persist()
    }

    // ---- tables -------------------------------------------------------------
    // A file per table rather than state in this document: a cell edit is the
    // write behind tap-to-edit, and it must not rewrite every table a
    // household owns. See TableFileStore.
    private val tableStore = TableFileStore(dir)

    override suspend fun tables() = tableStore.tables()
    override suspend fun table(id: String) = tableStore.table(id)
    override suspend fun upsertTable(table: com.monthbird.app.table.Table) =
        tableStore.upsert(table)
    override suspend fun deleteTable(id: String) = tableStore.delete(id)
    override suspend fun writeTableCell(
        tableId: String,
        row: Int,
        col: Int,
        text: String,
        colorIndex: Int,
    ) = tableStore.writeCell(tableId, row, col, text, colorIndex)

    // ---- checklists ---------------------------------------------------------
    // One file per list, the same argument as one file per table.
    private val checklistStore = ChecklistFileStore(dir)

    override suspend fun checklists() = checklistStore.lists()
    override suspend fun checklist(id: String) = checklistStore.list(id)
    override suspend fun upsertChecklist(list: com.monthbird.app.checklist.Checklist) =
        checklistStore.upsert(list)
    override suspend fun deleteChecklist(id: String) = checklistStore.delete(id)
    override suspend fun scheduleChecklist(id: String, due: java.time.LocalDate?) =
        checklistStore.schedule(id, due)
    override suspend fun slotChecklist(id: String, startMinute: Int?, durationMinutes: Int) =
        checklistStore.setSlot(id, startMinute, durationMinutes)
    override suspend fun remindChecklist(id: String, minute: Int?) =
        checklistStore.setReminder(id, minute)
    override suspend fun assignChecklist(id: String, assignee: String) =
        checklistStore.setAssignee(id, assignee)
    override suspend fun addChecklistItem(listId: String, text: String, colorIndex: Int) =
        checklistStore.addItem(listId, text, colorIndex)
    override suspend fun writeChecklistItem(
        listId: String,
        itemId: String,
        text: String?,
        done: Boolean?,
        colorIndex: Int,
        remove: Boolean,
    ) = checklistStore.writeItem(listId, itemId, text, done, remove)
    override suspend fun closeChecklist(
        listId: String,
        leftover: com.monthbird.app.checklist.Leftover,
        carryTitle: String?,
    ) = checklistStore.close(listId, leftover, carryTitle)
}

/** A headless host has no ICS fetcher yet; feeds stay empty until it gains one. */
class EmptyFeedSource : FeedSource {
    override val feedsFlow: Flow<List<String>> =
        MutableStateFlow<List<String>>(emptyList()).asStateFlow()
    override suspend fun feedsWithEvents(): List<FeedSnapshot> = emptyList()
    override suspend fun addFeed(url: String, ownerFingerprint: String?, name: String) = Unit
    override suspend fun removeFeed(idOrUrl: String) = Unit
    override suspend fun refreshAll(force: Boolean) = Unit
}

/** Photos land in a directory next to the state file. */
class FileMediaStore(private val dir: File) : MediaStore {
    override fun photoCount(): Int = dir.listFiles()?.size ?: 0
    override suspend fun savePhoto(bytes: ByteArray, extension: String) {
        dir.mkdirs()
        File(dir, "upload_%d.%s".format(System.currentTimeMillis(), extension))
            .writeBytes(bytes)
    }
}

/** In-memory journal persistence for a headless host. */
class FileJournalStore(dir: File) : com.monthbird.app.hub.lan.RevisionJournalPort {

    private val file = File(dir, "journal.json")
    private val lock = Object()
    private var revision: Long = 0L
    private var entries: MutableList<SyncPage.Change> = mutableListOf()

    init {
        dir.mkdirs()
        if (file.exists()) {
            runCatching {
                val o = JSONObject(file.readText())
                revision = o.optLong("revision", 0L)
                val arr = o.optJSONArray("entries") ?: JSONArray()
                entries = (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.let {
                        SyncPage.Change(
                            rev = it.optLong("rev"),
                            opId = it.optString("op_id").takeIf { s -> s.isNotBlank() },
                            actorFp = it.optString("actor_fp").takeIf { s -> s.isNotBlank() },
                            type = it.optString("type"),
                            entityId = it.optString("entity_id"),
                            action = it.optString("action"),
                            timestamp = it.optLong("timestamp"),
                        )
                    }
                }.toMutableList()
            }
        }
    }

    override fun current(): Long = synchronized(lock) { revision }

    override fun seen(opId: String): Boolean = synchronized(lock) {
        entries.any { it.opId == opId }
    }

    override fun record(
        type: String,
        entityId: String,
        action: String,
        actorFp: String?,
        opId: String?,
    ): Long = synchronized(lock) {
        if (opId != null && entries.any { it.opId == opId }) return revision
        revision += 1
        entries += SyncPage.Change(
            rev = revision,
            opId = opId,
            actorFp = actorFp,
            type = type,
            entityId = entityId,
            action = action,
            timestamp = System.currentTimeMillis() / 1000,
        )
        while (entries.size > 2000) entries.removeAt(0)
        persist()
        lock.notifyAll()
        revision
    }

    override fun since(sinceRev: Long): SyncPage = synchronized(lock) {
        when {
            sinceRev < 0 || sinceRev > revision ->
                SyncPage(revision, snapshotRequired = true, changes = emptyList())
            sinceRev == revision -> SyncPage(revision, false, emptyList())
            entries.firstOrNull()?.let { sinceRev < it.rev - 1 } == true ->
                SyncPage(revision, snapshotRequired = true, changes = emptyList())
            else -> SyncPage(revision, false, entries.filter { it.rev > sinceRev })
        }
    }

    override fun waitUntil(afterRev: Long, timeoutMs: Long): Long? = synchronized(lock) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (revision <= afterRev) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) return null
            runCatching { lock.wait(remaining) }
        }
        revision
    }

    private fun persist() {
        val arr = JSONArray().apply {
            entries.forEach {
                put(
                    JSONObject()
                        .put("rev", it.rev)
                        .put("op_id", it.opId ?: "")
                        .put("actor_fp", it.actorFp ?: "")
                        .put("type", it.type)
                        .put("entity_id", it.entityId)
                        .put("action", it.action)
                        .put("timestamp", it.timestamp)
                )
            }
        }
        file.writeText(JSONObject().put("revision", revision).put("entries", arr).toString())
    }
}

private const val RELAY_PARENT = "relay_parent"
private const val RELAY_PARENT_SIGN = "relay_parent_sign"
private const val RELAY_PARENT_SEAL = "relay_parent_seal"
