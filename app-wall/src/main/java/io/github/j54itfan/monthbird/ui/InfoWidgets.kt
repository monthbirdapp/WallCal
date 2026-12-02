package io.github.monthbirdapp.monthbird.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import io.github.monthbirdapp.monthbird.data.DisplayPrefs
import io.github.monthbirdapp.monthbird.data.WeatherStore
import io.github.monthbirdapp.monthbird.ui.theme.AppType
import io.github.monthbirdapp.monthbird.ui.theme.LocalFontScale
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * Clock / date / weather display — ONE base logic, many placements.
 *
 * Formatting always goes through DisplayPrefs (timezone, 12/24h, temperature
 * unit), so the status bar, the screensaver and any future surface show the
 * same numbers; a variant only changes size, color and how the pieces are
 * stacked (font-size setting included).
 */

/** Ticking "now" in the display timezone; one ticker per composable user. */
@Composable
fun rememberNow(zone: java.time.ZoneId, intervalMs: Long = 15_000): LocalDateTime {
    var now by remember { mutableStateOf(LocalDateTime.now(zone)) }
    LaunchedEffect(zone) {
        while (true) {
            now = LocalDateTime.now(zone)
            delay(intervalMs)
        }
    }
    return now
}

/** "2026/10/17 (Friday)" — locale-aware. */
fun dateText(date: java.time.LocalDate, locale: Locale = Locale.getDefault()): String =
    date.format(DateTimeFormatter.ofPattern("yyyy/M/d (EEEE)", locale))

/** "10/17 Fri" — the status bar when the screen is too narrow for the year. */
fun compactDateText(date: java.time.LocalDate, locale: Locale = Locale.getDefault()): String =
    date.format(DateTimeFormatter.ofPattern("M/d EEE", locale))

/** "Friday, October 17" — the screensaver's longer form. */
fun longDateText(date: java.time.LocalDate, locale: Locale = Locale.getDefault()): String =
    date.dayOfWeek.getDisplayName(TextStyle.FULL, locale) + ", " +
        date.format(DateTimeFormatter.ofPattern("MMMM d", locale))

/** Time only ("14:05" / "2:05 PM"). */
@Composable
fun ClockText(
    prefs: DisplayPrefs,
    now: LocalDateTime,
    fontSize: TextUnit = (AppType.DISPLAY * LocalFontScale.current).sp,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
) {
    Text(
        prefs.timeText(now),
        color = color,
        fontSize = fontSize,
        fontWeight = fontWeight ?: FontWeight.Normal,
    )
}

/** Date + time in one line: the status bar variant. */
@Composable
fun DateTimeText(
    prefs: DisplayPrefs,
    now: LocalDateTime,
    fontSize: TextUnit = (AppType.HEAD * LocalFontScale.current).sp,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
) {
    Text(
        dateText(now.toLocalDate()) + "  " + prefs.timeText(now),
        color = color,
        fontSize = fontSize,
        fontWeight = fontWeight ?: FontWeight.SemiBold,
    )
}

/**
 * Weather line. [showRange] adds today's high/low (screensaver variant);
 * the status bar uses the compact current form.
 */
@Composable
fun WeatherText(
    prefs: DisplayPrefs,
    weather: WeatherStore.Weather?,
    fontSize: TextUnit = AppType.DISPLAY.sp,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    showRange: Boolean = false,
) {
    if (weather == null) return
    Text(
        buildString {
            append(weather.glyph).append(' ').append(prefs.tempText(weather.temperature))
            if (showRange) {
                append("  ").append(prefs.tempRangeText(weather.max, weather.min))
            }
        },
        color = color,
        fontSize = fontSize,
    )
}
