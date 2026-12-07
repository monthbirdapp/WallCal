package com.monthbird.app.data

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
        /** WMO code kept so richer surfaces can draw a real icon. */
        val code: Int = -1,
        // WEATHER_PAGE §3 (v1.0) six metrics; missing = null → that grid shows --.
        val apparent: Int? = null,
        val humidity: Int? = null,
        /** km/h; the surface converts for imperial. */
        val windSpeed: Double? = null,
        /** 16-point compass (N, NE, …) from degrees; null = calm/unknown. */
        val windDir: String? = null,
        val precipitationChance: Int? = null,
        val uvIndex: Double? = null,
        val sunrise: String? = null,
        val sunset: String? = null,
        /** City name, for the page's location line. */
        val place: String = "",
        /** Epoch ms of this reading; the page dots it when > 30 min old. */
        val at: Long = 0L,
        // WEATHER_PAGE §4: the next 12 hours.
        val hourly: List<Hour> = emptyList(),
        // WEATHER_PAGE §5: 7 days.
        val week: List<Day> = emptyList(),
    )

    data class Hour(
        /** Epoch ms, for the time label. */
        val at: Long,
        val temperature: Int,
        val code: Int,
        /** Precipitation probability %, 0-100. */
        val pop: Int,
        val isNow: Boolean = false,
    )

    data class Day(
        val date: java.time.LocalDate,
        val code: Int,
        val pop: Int,
        val max: Int,
        val min: Int,
        val isToday: Boolean = false,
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
            // WEATHER_PAGE v1.0: one request feeds the whole page — current
            // with the six metrics, the next 12 hours, and 7 days. Sunrise/
            // sunset are REQUIRED for overseas (§3.1).
            val zone = java.time.ZoneId.systemDefault()
            val now = java.time.LocalDateTime.now(zone)
            val url = "$FORECAST?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,weather_code,apparent_temperature," +
                "relative_humidity_2m,wind_speed_10m,wind_direction_10m" +
                "&hourly=temperature_2m,weather_code,precipitation_probability" +
                "&daily=temperature_2m_max,temperature_2m_min,weather_code," +
                "precipitation_probability_max,uv_index_max,sunrise,sunset" +
                "&forecast_days=8&timezone=auto&wind_speed_unit=kmh"
            val body = get(url)
            val current = body.getJSONObject("current")
            val daily = body.getJSONObject("daily")
            val hourly = body.getJSONObject("hourly")
            fun arr(o: JSONObject, k: String) = o.optJSONArray(k)
            fun dbl(o: JSONObject, k: String) = o.optDouble(k, Double.NaN)
            fun intOr(o: JSONObject, k: String) =
                o.optDouble(k, Double.NaN).takeUnless { it.isNaN() }?.toInt()
            val hTime = arr(hourly, "time")!!
            val hTemp = arr(hourly, "temperature_2m")!!
            val hCode = arr(hourly, "weather_code")!!
            val hPop = arr(hourly, "precipitation_probability")
            val dTime = arr(daily, "time")!!
            val dMax = arr(daily, "temperature_2m_max")!!
            val dMin = arr(daily, "temperature_2m_min")!!
            val dCode = arr(daily, "weather_code")!!
            val dPop = arr(daily, "precipitation_probability_max")
            val dUv = arr(daily, "uv_index_max")
            val dRise = arr(daily, "sunrise")
            val dSet = arr(daily, "sunset")
            val today = now.toLocalDate()
            // Next 12 hours: the first slot at/after now.
            val startH = (0 until hTime.length()).firstOrNull { idx ->
                java.time.LocalDateTime.parse(hTime.getString(idx), HOUR_FMT) >= now
            } ?: 0
            val hours = (startH until minOf(startH + 12, hTime.length())).map { idx ->
                val t = java.time.LocalDateTime.parse(hTime.getString(idx), HOUR_FMT)
                Hour(
                    at = t.atZone(zone).toInstant().toEpochMilli(),
                    temperature = hTemp.optDouble(idx, 0.0).toInt(),
                    code = hCode.optInt(idx, -1),
                    pop = hPop?.optInt(idx, 0) ?: 0,
                    isNow = idx == startH,
                )
            }
            val days = (0 until minOf(7, dTime.length())).map { idx ->
                val date = java.time.LocalDate.parse(dTime.getString(idx))
                Day(
                    date = date,
                    code = dCode.optInt(idx, -1),
                    pop = dPop?.optInt(idx, 0) ?: 0,
                    max = dMax.optDouble(idx, 0.0).toInt(),
                    min = dMin.optDouble(idx, 0.0).toInt(),
                    isToday = date == today,
                )
            }
            fun hhmm(a: org.json.JSONArray?, idx: Int): String? =
                a?.optString(idx, "")?.takeIf { it.length >= 16 }?.substring(11, 16)
            val windDeg = dbl(current, "wind_direction_10m")
            val weather = Weather(
                temperature = current.getDouble("temperature_2m").toInt(),
                glyph = glyphFor(current.optInt("weather_code", -1)),
                max = dMax.optDouble(0, 0.0).toInt(),
                min = dMin.optDouble(0, 0.0).toInt(),
                code = current.optInt("weather_code", -1),
                apparent = intOr(current, "apparent_temperature"),
                humidity = intOr(current, "relative_humidity_2m"),
                windSpeed = dbl(current, "wind_speed_10m").takeUnless { it.isNaN() },
                windDir = windDeg.takeUnless { it.isNaN() }?.let { compass(it) },
                precipitationChance = hPop?.optInt(startH, -1)?.takeIf { it >= 0 },
                uvIndex = dUv?.optDouble(0, Double.NaN)?.takeUnless { it.isNaN() },
                sunrise = hhmm(dRise, 0),
                sunset = hhmm(dSet, 0),
                place = settings.weatherCityFlow.first().ifBlank { "" },
                at = System.currentTimeMillis(),
                hourly = hours,
                week = days,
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

    private val HOUR_FMT = java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME

    /** Degrees → 16-point compass label. */
    private fun compass(deg: Double): String {
        val names = arrayOf(
            "N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE",
            "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW",
        )
        val idx = (((deg % 360) + 360) % 360 / 22.5).toInt()
        return names[idx % 16]
    }

    private fun get(url: String): JSONObject {
        val request = Request.Builder().url(url).build()
        client.newCall(request).execute().use { resp ->
            check(resp.isSuccessful) { "HTTP ${resp.code}" }
            return JSONObject(resp.body?.string() ?: "{}")
        }
    }
}
