package io.github.monthbirdapp.wallcal.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "wallcal")

class SettingsStore private constructor(private val context: Context) {

    companion object {
        private val KEY_FEEDS = stringPreferencesKey("feeds")
        private val KEY_KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        private val KEY_LAST_SYNC = longPreferencesKey("last_sync")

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

    suspend fun setFeeds(feeds: List<String>) {
        context.dataStore.edit { it[KEY_FEEDS] = feeds.joinToString("\n") }
    }

    suspend fun setKeepScreenOn(enabled: Boolean) {
        context.dataStore.edit { it[KEY_KEEP_SCREEN_ON] = enabled }
    }

    suspend fun setLastSync(atMs: Long) {
        context.dataStore.edit { it[KEY_LAST_SYNC] = atMs }
    }
}
