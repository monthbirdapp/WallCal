package com.monthbird.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.monthbird.app.crypto.DeviceIdentity
import com.monthbird.app.pairing.PairedController
import com.monthbird.app.pairing.PairingPayload
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "monthbird")

/** Wall display view mode; every value here is also settable over the LAN protocol. */
enum class ViewMode { MONTH, WEEK;

    companion object {
        fun from(raw: String?): ViewMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: MONTH
    }
}

class SettingsStore private constructor(private val context: Context) {

    companion object {
        private val KEY_FEEDS = stringPreferencesKey("feeds")
        private val KEY_KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        private val KEY_LAST_SYNC = longPreferencesKey("last_sync")
        private val KEY_BRIGHTNESS = intPreferencesKey("brightness")
        private val KEY_VIEW_MODE = stringPreferencesKey("view_mode")
        private val KEY_SKIN = stringPreferencesKey("skin")
        private val KEY_ROLE = stringPreferencesKey("role")
        private val KEY_REMINDERS = booleanPreferencesKey("reminders")
        private val KEY_WIZARD_DONE = booleanPreferencesKey("wizard_done")
        private val KEY_SCREENSAVER = booleanPreferencesKey("screensaver")
        private val KEY_WEATHER_CITY = stringPreferencesKey("weather_city")
        private val KEY_WEATHER_LAT = stringPreferencesKey("weather_lat")
        private val KEY_WEATHER_LON = stringPreferencesKey("weather_lon")
        private val KEY_MESSAGES = stringPreferencesKey("messages")
        private val KEY_FONT_SCALE = stringPreferencesKey("font_scale")
        private val KEY_UI_SCALE = stringPreferencesKey("ui_scale")
        private val KEY_LANGUAGE = stringPreferencesKey("language")
        private val KEY_TIMEZONE = stringPreferencesKey("timezone")
        private val KEY_CLOCK_24 = booleanPreferencesKey("clock_24")
        private val KEY_WEEK_START = stringPreferencesKey("week_start")
        private val KEY_TEMP_UNIT = stringPreferencesKey("temp_unit")
        private val KEY_SS_INTERVAL = intPreferencesKey("ss_interval_s")
        private val KEY_SS_MODE = stringPreferencesKey("ss_mode")
        private val KEY_SS_IDLE_MIN = intPreferencesKey("ss_idle_min")
        private val KEY_LOCAL_EVENTS = stringPreferencesKey("local_events")
        private val KEY_UNIT_ID = stringPreferencesKey("unit_id")
        private val KEY_IDENTITY_SIGN = stringPreferencesKey("identity_sign")
        private val KEY_IDENTITY_SEAL = stringPreferencesKey("identity_seal")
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

    /** Feed URLs, newline-joined (URLs cannot contain newlines). */
    val feedsFlow: Flow<List<String>> = context.dataStore.data.map { prefs ->
        prefs[KEY_FEEDS]?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()
    }

    val keepScreenOnFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_KEEP_SCREEN_ON] ?: true
    }

    val lastSyncFlow: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[KEY_LAST_SYNC] ?: 0L
    }

    /** Screen brightness percent [MIN_BRIGHTNESS, MAX_BRIGHTNESS]; applied to the window. */
    val brightnessFlow: Flow<Int> = context.dataStore.data.map { prefs ->
        (prefs[KEY_BRIGHTNESS] ?: DEFAULT_BRIGHTNESS).coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
    }

    val viewModeFlow: Flow<ViewMode> = context.dataStore.data.map { prefs ->
        ViewMode.from(prefs[KEY_VIEW_MODE])
    }

    /** Skin id; unknown values fall back to CLASSIC. */
    val skinFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_SKIN] ?: "classic"
    }

    /** Device role chosen at first run: "wall" | "control" | null (not chosen). */
    val roleFlow: Flow<String?> = context.dataStore.data.map { prefs ->
        prefs[KEY_ROLE]
    }

    /** Event reminders (VALARM-driven notifications); also settable over the LAN protocol. */
    val remindersFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_REMINDERS] ?: true
    }

    /** First-run wizard completed (only the wall role shows one). */
    val wizardDoneFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_WIZARD_DONE] ?: false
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

    /** Locally-created events, birthdays and anniversaries (JSON array). */
    val localEventsFlow: Flow<List<LocalEvent>> = context.dataStore.data.map { prefs ->
        LocalEvent.listFromJson(prefs[KEY_LOCAL_EVENTS])
    }

    suspend fun addLocalEvent(event: LocalEvent) {
        context.dataStore.edit { prefs ->
            val current = LocalEvent.listFromJson(prefs[KEY_LOCAL_EVENTS])
            prefs[KEY_LOCAL_EVENTS] = LocalEvent.listToJson(current + event)
        }
    }

    suspend fun removeLocalEvent(id: String) {
        context.dataStore.edit { prefs ->
            val current = LocalEvent.listFromJson(prefs[KEY_LOCAL_EVENTS])
            prefs[KEY_LOCAL_EVENTS] = LocalEvent.listToJson(current.filterNot { it.id == id })
        }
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

    suspend fun setTimezone(id: String) {
        context.dataStore.edit { it[KEY_TIMEZONE] = id }
    }

    suspend fun setRole(role: String) {
        context.dataStore.edit { it[KEY_ROLE] = role }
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

    suspend fun setWizardDone() {
        context.dataStore.edit { it[KEY_WIZARD_DONE] = true }
    }

    suspend fun setScreensaver(on: Boolean) {
        context.dataStore.edit { it[KEY_SCREENSAVER] = on }
    }

    suspend fun setWeatherLocation(city: String, lat: Double, lon: Double) {
        context.dataStore.edit {
            it[KEY_WEATHER_CITY] = city
            it[KEY_WEATHER_LAT] = lat.toString()
            it[KEY_WEATHER_LON] = lon.toString()
        }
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

    suspend fun setFeeds(feeds: List<String>) {
        context.dataStore.edit { it[KEY_FEEDS] = feeds.joinToString("\n") }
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

    // --- Pairing / device identity -------------------------------------------

    /**
     * This device's long-lived identity, generated on first use. Stored in
     * app-private DataStore for now; wrapping these keys with an Android
     * Keystore key is the next hardening step.
     */
    suspend fun identity(): DeviceIdentity {
        val prefs = context.dataStore.data.first()
        val sign = prefs[KEY_IDENTITY_SIGN]
        val seal = prefs[KEY_IDENTITY_SEAL]
        if (!sign.isNullOrBlank() && !seal.isNullOrBlank()) {
            return runCatching { DeviceIdentity.restore(sign, seal) }.getOrElse {
                // A corrupt keyset must not brick pairing; rotate it.
                DeviceIdentity.generate().also { fresh -> storeIdentity(fresh) }
            }
        }
        return DeviceIdentity.generate().also { storeIdentity(it) }
    }

    private suspend fun storeIdentity(identity: DeviceIdentity) {
        val (sign, seal) = identity.exportPrivate()
        context.dataStore.edit {
            it[KEY_IDENTITY_SIGN] = sign
            it[KEY_IDENTITY_SEAL] = seal
        }
    }

    suspend fun pairedControllers(): List<PairedController> {
        val raw = context.dataStore.data.first()[KEY_PAIRED_CONTROLLERS] ?: return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                PairedController(
                    fingerprint = o.getString("fingerprint"),
                    signKey = o.getString("sign_key"),
                    sealKey = o.getString("seal_key"),
                    name = o.optString("name", "Phone"),
                    pairedAt = o.optLong("paired_at", 0L),
                )
            }
        }.getOrDefault(emptyList())
    }

    suspend fun addPairedController(controller: PairedController) {
        val updated = (pairedControllers().filterNot { it.fingerprint == controller.fingerprint } +
            controller)
        val arr = org.json.JSONArray()
        updated.forEach {
            arr.put(
                org.json.JSONObject()
                    .put("fingerprint", it.fingerprint)
                    .put("sign_key", it.signKey)
                    .put("seal_key", it.sealKey)
                    .put("name", it.name)
                    .put("paired_at", it.pairedAt)
            )
        }
        context.dataStore.edit { it[KEY_PAIRED_CONTROLLERS] = arr.toString() }
    }

    suspend fun removePairedController(fingerprint: String) {
        val updated = pairedControllers().filterNot { it.fingerprint == fingerprint }
        val arr = org.json.JSONArray()
        updated.forEach {
            arr.put(
                org.json.JSONObject()
                    .put("fingerprint", it.fingerprint)
                    .put("sign_key", it.signKey)
                    .put("seal_key", it.sealKey)
                    .put("name", it.name)
                    .put("paired_at", it.pairedAt)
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
        }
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
