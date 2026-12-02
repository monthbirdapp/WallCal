package io.github.monthbirdapp.monthbird.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Current weather via Open-Meteo (free, no API key, worldwide) with the
 * companion geocoding API for city search. Result cached in memory; refetched
 * at most every 30 minutes — good enough for a wall display.
 */
class WeatherStore private constructor(private val context: Context) {

    companion object {
        private const val FORECAST = "https://api.open-meteo.com/v1/forecast"
        private const val GEOCODE = "https://geocoding-api.open-meteo.com/v1/search"
        private const val STALE_MS = 30L * 60 * 1000

        @Volatile
        private var instance: WeatherStore? = null

        fun get(context: Context): WeatherStore =
            instance ?: synchronized(this) {
                instance ?: WeatherStore(context.applicationContext).also { instance = it }
            }

        /** WMO weather code → compact glyph for the wall display. */
        fun glyphFor(code: Int): String = when (code) {
            0 -> "☀"
            1, 2 -> "🌤"
            3 -> "☁"
            45, 48 -> "🌫"
            in 51..57 -> "🌦"
            in 61..67, in 80..82 -> "🌧"
            in 71..77, in 85..86 -> "🌨"
            in 95..99 -> "⛈"
            else -> "·"
        }
    }

    data class Weather(
        val temperature: Int,
        val glyph: String,
        val max: Int,
        val min: Int,
    )

    data class CityHit(val name: String, val region: String, val lat: Double, val lon: Double)

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val _current = MutableStateFlow<Weather?>(null)
    val current: StateFlow<Weather?> = _current.asStateFlow()

    private val settings = SettingsStore.get(context)

    @Volatile
    private var lastFetch = 0L

    /** Returns cached weather; fetches from the network only when stale. */
    suspend fun refreshIfNeeded(force: Boolean = false): Weather? = withContext(Dispatchers.IO) {
        val lat = settings.weatherLatFlow.first()
        val lon = settings.weatherLonFlow.first()
        if (lat == 0.0 && lon == 0.0) return@withContext null
        val cached = _current.value
        if (!force && cached != null && System.currentTimeMillis() - lastFetch < STALE_MS) {
            return@withContext cached
        }
        runCatching {
            val url = "$FORECAST?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,weather_code" +
                "&daily=temperature_2m_max,temperature_2m_min&forecast_days=1&timezone=auto"
            val body = get(url)
            val current = body.getJSONObject("current")
            val daily = body.optJSONObject("daily")
            val weather = Weather(
                temperature = current.getDouble("temperature_2m").toInt(),
                glyph = glyphFor(current.optInt("weather_code", -1)),
                max = daily?.getJSONArray("temperature_2m_max")?.optDouble(0, 0.0)?.toInt() ?: 0,
                min = daily?.getJSONArray("temperature_2m_min")?.optDouble(0, 0.0)?.toInt() ?: 0,
            )
            _current.value = weather
            lastFetch = System.currentTimeMillis()
            weather
        }.getOrNull() ?: cached
    }

    /** City search for the settings screen; empty list = no results. */
    suspend fun searchCity(query: String): List<CityHit> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        runCatching {
            val url = "$GEOCODE?name=${java.net.URLEncoder.encode(query.trim(), "UTF-8")}&count=5"
            val body = get(url)
            val results = body.optJSONArray("results") ?: return@runCatching emptyList()
            (0 until results.length()).map { i ->
                val o = results.getJSONObject(i)
                CityHit(
                    name = o.getString("name"),
                    region = o.optString("admin1", "") + if (o.has("country")) ", " + o.getString("country") else "",
                    lat = o.getDouble("latitude"),
                    lon = o.getDouble("longitude"),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun get(url: String): JSONObject {
        val request = Request.Builder().url(url).build()
        client.newCall(request).execute().use { resp ->
            check(resp.isSuccessful) { "HTTP ${resp.code}" }
            return JSONObject(resp.body?.string() ?: "{}")
        }
    }
}
