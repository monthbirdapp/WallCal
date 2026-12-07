package com.monthbird.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.monthbird.app.R
import com.monthbird.app.data.WeatherStore
import com.monthbird.app.ui.theme.LocalFontScale
import com.monthbird.app.ui.theme.weatherColors
import com.monthbird.app.ui.theme.designPx
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * WEATHER_PAGE v1.0 (DesignKit specs/WEATHER_PAGE.md): a glance page, not a
 * weather app. Three bands by time scale — now (2 s) → 12 h (scan) → 7 days
 * (which day to go out). Everything is design px on the 1920×1080 canvas;
 * the shell owns the bars, this page owns 24..1896 × 72..992.
 *
 * Not-do (§10): radar, satellite, AQI detail, pollen, alert banners,
 * minute-level precipitation, history. 降级不弹窗 (§8) — a missing field
 * shows `--` in its own grid cell and nothing collapses.
 */
@Composable
fun WeatherPage(vm: MonthbirdViewModel) {
    val context = LocalContext.current
    val store = remember { WeatherStore.get(context) }
    val weather by store.current.collectAsState()
    val fontScale = LocalFontScale.current
    val prefs by vm.displayPrefs.collectAsState()
    val tempUnit by vm.tempUnit.collectAsState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) { store.refreshIfNeeded() }

    fun toUnit(c: Int): Int = if (tempUnit == "F") (c * 9.0 / 5.0 + 32).toInt() else c
    fun unitLabel() = if (tempUnit == "F") "°F" else "°C"
    fun wind(kmh: Double): String =
        if (tempUnit == "F") "${(kmh / 1.609).toInt()} mph" else "${kmh.toInt()} km/h"

    // §7.1: physical hues fixed, track/cloud derived from the skin outline.
    val wc = weatherColors()
    val onSurface = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val surfaceVariant = MaterialTheme.colorScheme.surfaceVariant
    val outline = MaterialTheme.colorScheme.outline
    val locale = Locale.getDefault()
    val dayFmt = DateTimeFormatter.ofPattern("EEE", locale)
    val headerDateFmt = DateTimeFormatter.ofPattern("EEE, MMM d", locale)

    val w = weather
    Column(
        Modifier
            .fillMaxSize()
            .padding(start = designPx(24f), end = designPx(24f), top = designPx(24f)),
    ) {
        if (w == null) {
            // §8: 全部无数据 — place + --, a quiet line, no broken cards.
            Text(
                (vm.weatherCity.collectAsState().value.ifBlank { "" })
                    .ifBlank { stringRes(R.string.add_a_location) },
                fontSize = designSp(20f * fontScale),
                fontWeight = FontWeight.Medium,
                color = onSurface,
            )
            Spacer(Modifier.height(designPx(16f)))
            Text("--", fontSize = designSp(132f * fontScale), color = onSurface)
            Spacer(Modifier.height(designPx(24f)))
            Text(
                stringRes(R.string.no_weather_data),
                fontSize = designSp(15f * fontScale),
                color = muted,
            )
            return@Column
        }

        Row(Modifier.fillMaxWidth().weight(1f)) {
            // ---- LEFT: now (24..616, 592 wide) --------------------------
            Column(Modifier.width(designPx(592f)).fillMaxHeight()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        w.place.ifBlank { stringRes(R.string.weather) },
                        fontSize = designSp(20f * fontScale),
                        fontWeight = FontWeight.Medium,
                        color = onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        headerDateFmt.format(LocalDate.now(prefs.zone)),
                        fontSize = designSp(13f * fontScale),
                        color = muted,
                    )
                }
                Spacer(Modifier.height(designPx(24f)))
                Row(verticalAlignment = Alignment.Bottom) {
                    // §3: 132/300 — the only number read from two metres.
                    Text(
                        "${toUnit(w.temperature)}°",
                        fontSize = designSp(132f * fontScale),
                        fontWeight = FontWeight.Light,
                        color = onSurface,
                    )
                    Spacer(Modifier.width(designPx(24f)))
                    WeatherIcon(w.code, designPx(150f))
                }
                Text(
                    codeDescription(w.code),
                    fontSize = designSp(24f * fontScale),
                    color = muted,
                )
                Spacer(Modifier.height(designPx(8f)))
                Text(
                    "H ${toUnit(w.max)}°   L ${toUnit(w.min)}°",
                    fontSize = designSp(15f * fontScale),
                    color = muted,
                )
                Spacer(Modifier.height(designPx(24f)))
                // §3.1 six tiles, 2×3, 288×128 each.
                val tiles = listOf(
                    stringRes(R.string.w_feels_like) to (w.apparent?.let { "${toUnit(it)}°" } ?: "--"),
                    stringRes(R.string.w_humidity) to (w.humidity?.let { "$it%" } ?: "--"),
                    stringRes(R.string.w_wind) to (
                        w.windSpeed?.let { kmh ->
                            (w.windDir?.let { "$it " } ?: "") + wind(kmh)
                        } ?: "--"
                        ),
                    stringRes(R.string.w_rain) to (w.precipitationChance?.let { "$it%" } ?: "--"),
                    stringRes(R.string.w_uv) to (
                        w.uvIndex?.let { u -> "${u.toInt()}  ${uvBand(u)}" } ?: "--"
                        ),
                    stringRes(R.string.w_sun) to (
                        if (w.sunrise != null && w.sunset != null) "${w.sunrise} / ${w.sunset}" else "--"
                        ),
                )
                tiles.chunked(2).forEach { rowTiles ->
                    Row(Modifier.fillMaxWidth()) {
                        rowTiles.forEach { (label, value) ->
                            Surface2(
                                Modifier
                                    .width(designPx(288f))
                                    .height(designPx(128f))
                                    .padding(end = designPx(16f)),
                            ) {
                                Column(Modifier.padding(designPx(20f))) {
                                    Text(
                                        label,
                                        fontSize = designSp(12f * fontScale),
                                        color = muted,
                                    )
                                    Spacer(Modifier.height(designPx(10f)))
                                    Text(
                                        value,
                                        fontSize = designSp(28f * fontScale),
                                        color = onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        if (rowTiles.size == 1) Spacer(Modifier.width(designPx(288f)))
                    }
                    Spacer(Modifier.height(designPx(16f)))
                }
            }

            Spacer(Modifier.width(designPx(24f)))

            // ---- RIGHT: hourly + 7 days (640..1896, 1256 wide) ----------
            Column(Modifier.width(designPx(1256f)).fillMaxHeight()) {
                Surface2(Modifier.fillMaxWidth().height(designPx(400f))) {
                    Column(Modifier.padding(designPx(24f))) {
                        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                stringRes(R.string.w_hourly),
                                fontSize = designSp(17f * fontScale),
                                fontWeight = FontWeight.SemiBold,
                                color = onSurface,
                            )
                            Text(
                                stringRes(R.string.w_next_12h),
                                fontSize = designSp(12f * fontScale),
                                color = muted,
                            )
                        }
                        Spacer(Modifier.height(designPx(16f)))
                        if (w.hourly.isEmpty()) {
                            Text("--", fontSize = designSp(17f * fontScale), color = muted)
                        } else {
                            val timeFmt = DateTimeFormatter.ofPattern("HH:mm", locale)
                            val ampmFmt = DateTimeFormatter.ofPattern("h a", Locale.ENGLISH)
                            Row(Modifier.fillMaxWidth()) {
                                val cell = designPx(100.7f)
                                w.hourly.forEach { h ->
                                    Column(
                                        Modifier.width(cell),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        val t = Instant.ofEpochMilli(h.at).atZone(prefs.zone)
                                        Text(
                                            if (h.isNow) stringRes(R.string.w_now)
                                            else if (prefs.clock24) timeFmt.format(t)
                                            else ampmFmt.format(t),
                                            fontSize = designSp(12f * fontScale),
                                            color = muted,
                                        )
                                        Spacer(Modifier.height(designPx(6f)))
                                        WeatherIcon(h.code, designPx(56f))
                                        Spacer(Modifier.height(designPx(6f)))
                                        Text(
                                            "${toUnit(h.temperature)}°",
                                            fontSize = designSp(17f * fontScale),
                                            fontWeight = if (h.isNow) FontWeight.Bold else FontWeight.SemiBold,
                                            color = onSurface,
                                        )
                                        if (h.pop > 0) {
                                            Text(
                                                "${h.pop}%",
                                                fontSize = designSp(11f * fontScale),
                                                color = wc.precipText,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(designPx(24f)))
                Surface2(Modifier.fillMaxWidth().weight(1f)) {
                    Column(Modifier.padding(horizontal = designPx(24f), vertical = designPx(20f))) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringRes(R.string.w_seven_day),
                                fontSize = designSp(17f * fontScale),
                                fontWeight = FontWeight.SemiBold,
                                color = onSurface,
                            )
                            // §5.4: the toggle lives IN the page — switching
                            // units is a daily act in a bilingual household.
                            Row(
                                Modifier
                                    .background(surfaceVariant, RoundedCornerShape(designPx(16f)))
                                    .clickable {
                                        scope.launch {
                                            com.monthbird.app.data.SettingsStore.get(context)
                                                .setTempUnit(if (tempUnit == "C") "F" else "C")
                                        }
                                    }
                                    .padding(horizontal = designPx(12f), vertical = designPx(4f)),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "°C", fontSize = designSp(13f * fontScale),
                                    color = if (tempUnit == "C") onSurface else muted,
                                    fontWeight = if (tempUnit == "C") FontWeight.Bold else FontWeight.Normal,
                                )
                                Spacer(Modifier.width(designPx(8f)))
                                Text(
                                    "°F", fontSize = designSp(13f * fontScale),
                                    color = if (tempUnit == "F") onSurface else muted,
                                    fontWeight = if (tempUnit == "F") FontWeight.Bold else FontWeight.Normal,
                                )
                            }
                        }
                        Spacer(Modifier.height(designPx(12f)))
                        // §5.3: the scale is WEEK-RELATIVE (min..max of the
                        // week), not absolute — the point is comparing days.
                        val weekMin = (w.week.minOfOrNull { it.min } ?: 0).toFloat()
                        val weekMax = (w.week.maxOfOrNull { it.max } ?: 1).toFloat()
                        val span = (weekMax - weekMin).coerceAtLeast(1f)
                        w.week.forEach { day ->
                            Row(
                                Modifier.fillMaxWidth().height(designPx(54f)),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    if (day.isToday) stringRes(R.string.w_today)
                                    else dayFmt.format(day.date),
                                    fontSize = designSp(15f * fontScale),
                                    fontWeight = if (day.isToday) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (day.isToday) onSurface else muted,
                                    modifier = Modifier.width(designPx(80f)),
                                )
                                Spacer(Modifier.width(designPx(6f)))
                                Box(Modifier.width(designPx(44f)), contentAlignment = Alignment.Center) {
                                    WeatherIcon(day.code, designPx(44f))
                                }
                                Spacer(Modifier.width(designPx(12f)))
                                if (day.pop > 0) {
                                    Text(
                                        "${day.pop}%",
                                        fontSize = designSp(12f * fontScale),
                                        color = wc.precipText,
                                        modifier = Modifier.width(designPx(52f)),
                                    )
                                } else {
                                    Spacer(Modifier.width(designPx(52f)))
                                }
                                Spacer(Modifier.width(designPx(12f)))
                                // Range bar: track = the week's full span;
                                // segment = today's low..high, blue→orange.
                                val trackW = designPx(520f)
                                Box(
                                    Modifier
                                        .width(trackW)
                                        .height(designPx(8f))
                                        .background(wc.barTrack, RoundedCornerShape(designPx(4f))),
                                ) {
                                    val l = ((day.min - weekMin) / span).coerceIn(0f, 1f)
                                    val r = ((day.max - weekMin) / span).coerceIn(0f, 1f)
                                    Box(
                                        Modifier
                                            .offset(x = trackW * l)
                                            .width(trackW * (r - l).coerceAtLeast(0.04f))
                                            .fillMaxHeight()
                                            .background(
                                                androidx.compose.ui.graphics.Brush.horizontalGradient(
                                                    listOf(wc.barCold, wc.barWarm)
                                                ),
                                                RoundedCornerShape(designPx(4f)),
                                            ),
                                    )
                                }
                                Spacer(Modifier.width(designPx(22f)))
                                Text(
                                    "${toUnit(day.min)}°",
                                    fontSize = designSp(15f * fontScale),
                                    color = muted,
                                    modifier = Modifier.width(designPx(56f)),
                                )
                                Text(
                                    "${toUnit(day.max)}°",
                                    fontSize = designSp(15f * fontScale),
                                    color = onSurface,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/* ---- small local helpers ------------------------------------------------ */


@Composable
private fun stringRes(id: Int): String = androidx.compose.ui.res.stringResource(id)

/** A card: surfaceVariant + 1px outline, corner 24 (§4). */
@Composable
private fun Surface2(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    androidx.compose.material3.Surface(
        modifier = modifier,
        shape = RoundedCornerShape(designPx(24f)),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) { content() }
}

private fun uvBand(uv: Double): String = when {
    uv < 3 -> "Low"
    uv < 6 -> "Moderate"
    uv < 8 -> "High"
    uv < 11 -> "Very high"
    else -> "Extreme"
}

/** WMO code → short human phrase (§3 left column). */
private fun codeDescription(code: Int): String = when (code) {
    0 -> "Clear sky"
    1 -> "Mainly clear"
    2 -> "Partly cloudy"
    3 -> "Overcast"
    45, 48 -> "Fog"
    in 51..57 -> "Drizzle"
    in 61..67 -> "Rain"
    in 71..77, 85, 86 -> "Snow"
    in 80..82 -> "Rain showers"
    in 95..99 -> "Thunderstorm"
    else -> "--"
}

/**
 * §7: geometric icons, NOT glyphs and NOT bitmaps — glyph metrics drift with
 * the font and scale with fontScale (icons must not). Drawn in Canvas at
 * three fixed sizes (150 current / 56 hourly / 44 weekly).
 */
@Composable
fun WeatherIcon(code: Int, size: Dp) {
    val sun = MaterialTheme.colorScheme.primary
    val wci = weatherColors()
    val cloud = wci.iconCloud
    val rain = wci.iconRain
    val thunder = wci.iconThunder
    Canvas(Modifier.size(size)) {
        val s = this.size.minDimension
        val stroke = Stroke(width = s * 0.07f, cap = StrokeCap.Round)
        fun cloudPath(cx: Offset, r: Float) {
            drawCircle(cloud, radius = r, center = cx + Offset(-r * 0.8f, 0f))
            drawCircle(cloud, radius = r * 0.75f, center = cx + Offset(0f, -r * 0.35f))
            drawCircle(cloud, radius = r * 0.65f, center = cx + Offset(r * 0.8f, 0f))
            drawCircle(
                cloud, radius = r * 1.4f,
                center = cx + Offset(0f, r * 0.4f),
                style = stroke,
            )
        }
        when (code) {
            0 -> { // clear: circle + 8 rays
                val c = center
                val r = s * 0.22f
                drawCircle(sun, radius = r, center = c, style = stroke)
                for (i in 0 until 8) {
                    val a = Math.PI * 2 * i / 8
                    val dir = Offset(Math.cos(a).toFloat(), Math.sin(a).toFloat())
                    drawLine(
                        sun,
                        c + dir * (r * 1.5f), c + dir * (r * 2.1f),
                        strokeWidth = stroke.width, cap = StrokeCap.Round,
                    )
                }
            }
            1, 2 -> { // partly: sun upper right + cloud lower left
                val r = s * 0.16f
                val sc = Offset(this.size.width * 0.65f, this.size.height * 0.32f)
                drawCircle(sun, radius = r, center = sc, style = stroke)
                cloudPath(Offset(this.size.width * 0.42f, this.size.height * 0.6f), s * 0.14f)
            }
            45, 48 -> { // fog: three horizontal lines
                for (i in 0 until 3) {
                    val y = this.size.height * (0.35f + 0.18f * i)
                    drawLine(
                        cloud,
                        Offset(this.size.width * 0.18f, y),
                        Offset(this.size.width * 0.82f, y),
                        strokeWidth = stroke.width, cap = StrokeCap.Round,
                    )
                }
            }
            in 51..67, in 80..82 -> { // rain: cloud + 3 slashes
                cloudPath(Offset(this.size.width * 0.5f, this.size.height * 0.38f), s * 0.15f)
                for (i in 0 until 3) {
                    val x = this.size.width * (0.34f + 0.16f * i)
                    drawLine(
                        rain,
                        Offset(x, this.size.height * 0.62f),
                        Offset(x - s * 0.05f, this.size.height * 0.82f),
                        strokeWidth = stroke.width, cap = StrokeCap.Round,
                    )
                }
            }
            in 71..77, 85, 86 -> { // snow: cloud + 3 dots
                cloudPath(Offset(this.size.width * 0.5f, this.size.height * 0.38f), s * 0.15f)
                for (i in 0 until 3) {
                    drawCircle(
                        cloud,
                        radius = s * 0.05f,
                        center = Offset(
                            this.size.width * (0.34f + 0.16f * i),
                            this.size.height * 0.74f,
                        ),
                    )
                }
            }
            in 95..99 -> { // thunder: cloud + zigzag
                cloudPath(Offset(this.size.width * 0.5f, this.size.height * 0.36f), s * 0.15f)
                val x0 = this.size.width * 0.5f
                drawLine(thunder, Offset(x0, this.size.height * 0.58f), Offset(x0 - s * 0.08f, this.size.height * 0.72f), strokeWidth = stroke.width)
                drawLine(thunder, Offset(x0 - s * 0.08f, this.size.height * 0.72f), Offset(x0 + s * 0.05f, this.size.height * 0.8f), strokeWidth = stroke.width)
            }
            else -> cloudPath(Offset(this.size.width * 0.5f, this.size.height * 0.45f), s * 0.15f)
        }
    }
}

/** design px → sp for Text (density-converted, like ShellBar.toSp). */
@Composable
private fun designSp(n: Float): androidx.compose.ui.unit.TextUnit =
    with(androidx.compose.ui.platform.LocalDensity.current) { designPx(n).toSp() }
