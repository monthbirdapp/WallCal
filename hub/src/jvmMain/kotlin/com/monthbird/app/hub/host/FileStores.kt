package com.monthbird.app.hub.host

import com.monthbird.app.hub.lan.EdgeInsetCodec
import com.monthbird.app.hub.lan.FeedSnapshot
import com.monthbird.app.hub.lan.FeedSource
import com.monthbird.app.hub.lan.HubStore
import com.monthbird.app.hub.lan.MediaStore
import com.monthbird.app.hub.lan.SyncPage
import com.monthbird.app.hub.lan.ViewMode
import com.monthbird.app.hub.model.CalendarGrant
import com.monthbird.app.hub.model.CalendarNode
import com.monthbird.app.hub.model.FeedSubscription
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.pairing.PairedController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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
    private val keepScreenOn = MutableStateFlow(boolean("keep_screen_on", true))
    private val brightness = MutableStateFlow(integer("brightness", 80))
    private val viewMode = MutableStateFlow(ViewMode.from(string("view_mode")))
    private val skin = MutableStateFlow(string("skin", "classic"))
    private val reminders = MutableStateFlow(boolean("reminders", true))
    private val screensaver = MutableStateFlow(boolean("screensaver", false))
    private val ssInterval = MutableStateFlow(integer("ss_interval", 300))
    private val ssIdleMin = MutableStateFlow(integer("ss_idle", 5))
    private val ssMode = MutableStateFlow(string("ss_mode", "sequence"))
    private val lastSync = MutableStateFlow(long("last_sync", 0L))
    private val fontScale = MutableStateFlow(string("font_scale", "1.0"))
    private val uiScale = MutableStateFlow(string("ui_scale", "1.0"))
    private val language = MutableStateFlow(string("language", ""))
    private val timezone = MutableStateFlow(string("timezone", ""))
    private val clock24 = MutableStateFlow(boolean("clock_24", true))
    private val weekStart = MutableStateFlow(string("week_start", ""))
    private val tempUnit = MutableStateFlow(string("temp_unit", "C"))
    private val motionMode = MutableStateFlow(string("motion", ""))
    // "l,t,r,b" in one string so the four values move atomically; a JSON array
    // would need its own reader just for a four-int record.
    private val edgeInsets = MutableStateFlow(
        runCatching { readEdges() }.getOrDefault(emptyList())
    )

    private fun readEdges(): List<Int> =
        EdgeInsetCodec.decode(state.optString("edge_insets", ""))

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
        val fresh = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(24).also { java.security.SecureRandom().nextBytes(it) })
        state.put("pairing_secret", fresh)
        state.put("pairing_created", now)
        persist()
        fresh
    }

    override suspend fun rotatePairingSecret(): String = synchronized(lock) {
        val fresh = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(24).also { java.security.SecureRandom().nextBytes(it) })
        state.put("pairing_secret", fresh)
        state.put("pairing_created", System.currentTimeMillis() / 1000)
        persist()
        fresh
    }

    // ---- wall settings ------------------------------------------------------

    override val keepScreenOnFlow: Flow<Boolean> get() = keepScreenOn.asStateFlow()
    override val brightnessFlow: Flow<Int> get() = brightness.asStateFlow()
    override val viewModeFlow: Flow<ViewMode> get() = viewMode.asStateFlow()
    override val skinFlow: Flow<String> get() = skin.asStateFlow()
    override val remindersFlow: Flow<Boolean> get() = reminders.asStateFlow()
    override val screensaverFlow: Flow<Boolean> get() = screensaver.asStateFlow()
    override val ssIntervalFlow: Flow<Int> get() = ssInterval.asStateFlow()
    override val ssIdleMinFlow: Flow<Int> get() = ssIdleMin.asStateFlow()
    override val ssModeFlow: Flow<String> get() = ssMode.asStateFlow()
    override val lastSyncFlow: Flow<Long> get() = lastSync.asStateFlow()

    override suspend fun setKeepScreenOn(on: Boolean) {
        put("keep_screen_on", on); keepScreenOn.value = on
    }

    override suspend fun setBrightness(value: Int) {
        put("brightness", value); brightness.value = value
    }

    override suspend fun setViewMode(mode: ViewMode) {
        put("view_mode", mode.name.lowercase()); viewMode.value = mode
    }

    override suspend fun setSkin(name: String) {
        put("skin", name); skin.value = name
    }

    override suspend fun setReminders(on: Boolean) {
        put("reminders", on); reminders.value = on
    }

    override suspend fun setScreensaver(on: Boolean) {
        put("screensaver", on); screensaver.value = on
    }

    override suspend fun setSsInterval(seconds: Int) {
        put("ss_interval", seconds); ssInterval.value = seconds
    }

    override suspend fun setSsIdleMin(minutes: Int) {
        put("ss_idle", minutes); ssIdleMin.value = minutes
    }

    override suspend fun setSsMode(mode: String) {
        put("ss_mode", mode); ssMode.value = mode
    }

    // ---- display and localisation ------------------------------------------

    override val fontScaleFlow: Flow<String> get() = fontScale.asStateFlow()
    override val uiScaleFlow: Flow<String> get() = uiScale.asStateFlow()
    override val languageFlow: Flow<String> get() = language.asStateFlow()
    override val timezoneFlow: Flow<String> get() = timezone.asStateFlow()
    override val clock24Flow: Flow<Boolean> get() = clock24.asStateFlow()
    override val weekStartFlow: Flow<String> get() = weekStart.asStateFlow()
    override val tempUnitFlow: Flow<String> get() = tempUnit.asStateFlow()
    override val motionModeFlow: Flow<String> get() = motionMode.asStateFlow()

    override suspend fun setFontScale(scale: String) {
        put("font_scale", scale); fontScale.value = scale
    }

    override suspend fun setUiScale(scale: String) {
        put("ui_scale", scale); uiScale.value = scale
    }

    override suspend fun setLanguage(tag: String) {
        put("language", tag); language.value = tag
    }

    override suspend fun setTimezone(zoneId: String) {
        put("timezone", zoneId); timezone.value = zoneId
    }

    override suspend fun setClock24(on: Boolean) {
        put("clock_24", on); clock24.value = on
    }

    override suspend fun setWeekStart(day: String) {
        put("week_start", day); weekStart.value = day
    }

    override suspend fun setTempUnit(unit: String) {
        put("temp_unit", unit); tempUnit.value = unit
    }

    override suspend fun setMotionMode(mode: String) {
        put("motion", mode); motionMode.value = mode
    }

    override val edgeInsetsFlow: Flow<List<Int>> get() = edgeInsets.asStateFlow()

    override suspend fun setEdgeInsets(insets: List<Int>) {
        // Empty clears the key rather than writing a sentinel, so an
        // unconfigured wall has no stored value at all.
        put("edge_insets", EdgeInsetCodec.encode(insets))
        edgeInsets.value = insets
    }

    // ---- message board ------------------------------------------------------

    override suspend fun addMessage(text: String, at: Long) = synchronized(lock) {
        val arr = array("messages")
        arr.put(JSONObject().put("text", text).put("at", at))
        // Keep the newest twenty, like the app does.
        while (arr.length() > 20) arr.remove(0)
        persist()
    }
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
