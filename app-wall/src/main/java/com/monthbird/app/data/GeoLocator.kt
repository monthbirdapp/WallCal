package com.monthbird.app.data

import android.content.Context
import com.monthbird.app.geo.GeoFix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Works out where this wall is, from the network, once in a while.
 *
 * Two things on a wall depend on location and neither needs a GPS: the clock
 * (a time zone) and the weather (a coordinate). Both used to be typed in by
 * hand on a settings page that the owner of a photo frame never opens, which is
 * how a wall ends up an hour off for months.
 *
 * Design constraints, in the order they shaped the code:
 *
 *  - **No location permission.** Reading Wi-Fi SSID or cell identity would
 *    need `ACCESS_FINE_LOCATION` on modern Android, and asking a photo frame
 *    for location would be a worse trade than being one city off. IP
 *    geolocation needs none, and a city is the right precision for a time zone.
 *  - **Several providers, none trusted.** Keyless services rate-limit, go down
 *    and change shape. Three are tried in order and the first usable answer
 *    wins; a body that parses but says "RateLimited" is a failure, not a fix at
 *    0,0 (see [GeoFix.parse]).
 *  - **Never on the hot path.** The result is cached in memory and persisted
 *    through the setting store, so a reboot shows the last known zone instantly
 *    and the refresh happens behind the first frame.
 *  - **Silent when offline.** No fix, no error dialog, no change. A wall with no
 *    internet keeps whatever zone it had.
 */
class GeoLocator private constructor(private val context: Context) {

    companion object {
        private const val IPWHO = "https://ipwho.is/"
        private const val IP_API = "http://ip-api.com/json/?fields=status,country,city,lat,lon,timezone"
        private const val IPAPI_CO = "https://ipapi.co/json/"

        /** A fix older than this is refreshed the next time the wall is used. */
        private const val STALE_MS = 24L * 60 * 60 * 1000

        @Volatile
        private var instance: GeoLocator? = null

        fun get(context: Context): GeoLocator =
            instance ?: synchronized(this) {
                instance ?: GeoLocator(context.applicationContext).also { instance = it }
            }
    }

    /** Where and when the last fix was taken, for the diagnostics page. */
    data class LastFix(val fix: GeoFix, val at: Long, val source: String)

    private val _last = MutableStateFlow<LastFix?>(null)
    val last: StateFlow<LastFix?> = _last.asStateFlow()

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    /**
     * Takes a fix if one is due, and returns it.
     *
     * "Due" means: never taken, older than [STALE_MS], or [force]. A caller that
     * just switched auto-location on passes force, because waiting a day for the
     * first result makes the switch look broken.
     */
    suspend fun refreshIfNeeded(force: Boolean = false): GeoFix? = withContext(Dispatchers.IO) {
        val previous = _last.value
        if (!force && previous != null &&
            System.currentTimeMillis() - previous.at < STALE_MS
        ) {
            return@withContext previous.fix
        }

        // A wall with the radio off, or on an isolated LAN, should not wait for
        // three timeouts before giving up silently.
        if (!Connectivity.readNow(context).online) return@withContext previous?.fix

        for ((name, url) in providers) {
            val body = runCatching {
                client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                    if (response.isSuccessful) response.body?.string() else null
                }
            }.getOrNull() ?: continue

            val fix = GeoFix.parse(body) ?: continue
            val now = System.currentTimeMillis()
            _last.value = LastFix(fix, now, name)
            return@withContext fix
        }
        // Every provider refused. Keep what we had rather than clearing it: a
        // rate-limited minute must not reset a correct zone.
        previous?.fix
    }

    /**
     * Applies a fix to the wall's settings, within the two switches that decide
     * whether automatic location may touch anything.
     *
     * Separated from [refreshIfNeeded] because taking a fix and acting on it are
     * different questions: the diagnostics page can show where the wall thinks
     * it is without moving the clock, and a controller can turn one switch off
     * without the other.
     */
    suspend fun apply(settings: SettingsStore, fix: GeoFix) {
        val switches = settings.settingsFlow.first()
        val autoZone = switches["auto_timezone"] == "true"
        val autoLoc = switches["auto_location"] == "true"

        // A zone the network wrote may be replaced by a newer fix; one a person
        // typed may not. Reading only "is it non-blank" made those the same case,
        // and the first automatic zone looked hand-picked — so it was never
        // updated again after a move. Only an explicit "manual" blocks the
        // network; a zone stored before sources were recorded is unknown, and
        // letting the network correct it is the lesser evil.
        val zoneIsManual = settings.timezoneFlow.first().isNotBlank() &&
            settings.timezoneIsManualFlow.first()
        if (autoZone && fix.zoneId.isNotBlank() && !zoneIsManual) {
            settings.setTimezone(fix.zoneId, fromNetwork = true)
        }
        // Same rule for weather: a city the user picked wins, a city the network
        // picked is just the current best answer.
        val cityIsManual = settings.weatherCityFlow.first().isNotBlank() &&
            settings.weatherIsManualFlow.first()
        if (autoLoc && fix.isUsable && !cityIsManual) {
            settings.setWeatherLocation(
                city = fix.city,
                lat = fix.latitude,
                lon = fix.longitude,
                fromNetwork = true,
            )
        }
    }

    /**
     * Providers in the order they are tried.
     *
     * Ordered by trustworthiness rather than speed: ipwho.is gives the most
     * specific answer (city plus a proper zone object), ip-api is HTTP and can
     * be blocked by TLS-only networks, ipapi.co rate-limits aggressively. The
     * first usable answer wins, so the order is a preference, not a fallback of
     * last resort.
     */
    private val providers = listOf(
        "ipwho.is" to IPWHO,
        "ip-api.com" to IP_API,
        "ipapi.co" to IPAPI_CO,
    )
}