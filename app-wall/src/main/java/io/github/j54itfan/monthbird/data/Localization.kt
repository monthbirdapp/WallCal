package io.github.monthbirdapp.monthbird.data

import java.time.DayOfWeek
import java.time.ZoneId
import java.util.Locale

/**
 * Single source of truth for every localization/display knob: timezone,
 * 12/24-hour clock, week start, temperature unit (plus language and font
 * size, which live in their own settings flows). One [DisplayPrefs] value
 * flows from the ViewModel into every screen and renderer, so formatting
 * never scatters per-screen.
 */
data class DisplayPrefs(
    /** Wall display timezone (user override or the device's). */
    val zone: ZoneId,
    /** true = 24-hour clock ("14:05"), false = 12-hour ("2:05 PM"). */
    val clock24: Boolean,
    /** First day of the week for grids and week view. */
    val firstDayOfWeek: DayOfWeek,
    /** "C" or "F". */
    val tempUnit: String,
) {
    companion object {
        val DEFAULT = DisplayPrefs(
            zone = ZoneId.systemDefault(),
            clock24 = true,
            firstDayOfWeek = DayOfWeek.MONDAY,
            tempUnit = "C",
        )

        /** Week-start setting string ("", "monday", "sunday") → DayOfWeek. */
        fun firstDay(raw: String?, locale: Locale = Locale.getDefault()): DayOfWeek =
            when (raw?.lowercase()) {
                "monday" -> DayOfWeek.MONDAY
                "sunday" -> DayOfWeek.SUNDAY
                else ->
                    // Follow the locale's convention when unset.
                    java.time.temporal.WeekFields.of(locale).firstDayOfWeek
            }
    }

    /** Wall-clock time text honoring the 24h/12h setting. */
    fun timeText(hour: Int, minute: Int): String {
        if (clock24) return String.format("%02d:%02d", hour, minute)
        val h12 = ((hour + 11) % 12) + 1
        return String.format("%d:%02d %s", h12, minute, if (hour < 12) "AM" else "PM")
    }

    /** LocalDateTime → "14:05" / "2:05 PM". */
    fun timeText(at: java.time.LocalDateTime): String = timeText(at.hour, at.minute)

    /** Temperature in the user's unit, e.g. "7°" / "45°". */
    fun tempText(celsius: Int): String =
        if (tempUnit == "F") "${Math.round(celsius * 9.0 / 5.0 + 32)}°" else "$celsius°"

    /** Range like "↑7° ↓1°" honoring the unit. */
    fun tempRangeText(maxC: Int, minC: Int): String =
        "↑${tempText(maxC)} ↓${tempText(minC)}"
}
