package io.github.monthbirdapp.wallcal.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "wallcal")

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

        const val MIN_BRIGHTNESS = 10
        const val MAX_BRIGHTNESS = 100
        const val DEFAULT_BRIGHTNESS = 100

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

    suspend fun setRole(role: String) {
        context.dataStore.edit { it[KEY_ROLE] = role }
    }

    suspend fun setReminders(enabled: Boolean) {
        context.dataStore.edit { it[KEY_REMINDERS] = enabled }
    }

    suspend fun setWizardDone() {
        context.dataStore.edit { it[KEY_WIZARD_DONE] = true }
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
}
