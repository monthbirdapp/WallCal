package com.monthbird.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.monthbird.app.PerfTrace
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.ui.theme.LocalAppPalette
import com.monthbird.app.ui.theme.LocalFontScale
import com.monthbird.app.ui.theme.LocalUiScale
import com.monthbird.app.ui.theme.gridPaletteOf
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/**
 * Week view: 7 day columns side by side, each listing its occurrences.
 * The wall unit's second glance view (landscape).
 *
 * Rendering is a single [WeekGridView] — a classic View — like the month
 * grid. A Compose `LazyColumn` per column spent ~830 ms per flip on the
 * RK3566 reference panel because every visible `Text` is measured on the
 * main thread; the classic View measures the same rows with one Paint in a
 * single onDraw pass. State still flows from the ViewModel; this wrapper
 * only builds the immutable snapshot.
 */
@Composable
fun WeekView(
    weekStart: LocalDate,
    occurrences: List<Occurrence>,
    selected: LocalDate,
    today: LocalDate,
    onSelect: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
    onSelectEvent: (Occurrence) -> Unit = {},
    prefs: com.monthbird.app.data.DisplayPrefs = com.monthbird.app.data.DisplayPrefs.DEFAULT,
    onSwipe: (Int) -> Unit = {},
) {
    LaunchedEffect(selected) {
        PerfTrace.end("week-draw")
        PerfTrace.mark("week-drawn")
    }

    val palette = gridPaletteOf(LocalAppPalette.current)
    val fontScale = LocalFontScale.current
    val uiScale = LocalUiScale.current

    val columns = remember(weekStart, occurrences, prefs) {
        // Group once: filtering the full list inside each of seven columns is
        // 7x the work and gets worse with every subscription.
        val byDay = occurrences.groupBy { it.day }
        (0 until 7).map { offset ->
            val day = weekStart.plusDays(offset.toLong())
            val all = byDay[day].orEmpty()
            // The wall does not scroll a column; cap what we hand the
            // renderer, the rest is a "+N" hint. 60 is well past what a
            // 1080p column can show and keeps snapshot building linear.
            val shown = all.take(MAX_ROWS_PER_DAY)
            WeekGridView.Column(
                date = day,
                weekday = day.dayOfWeek
                    .getDisplayName(TextStyle.SHORT, Locale.getDefault())
                    .uppercase(),
                dayText = day.dayOfMonth.toString(),
                rows = shown.map {
                    WeekGridView.Row(
                        label = if (it.allDay) it.title
                        else timePrefix(it, prefs) + it.title,
                        // Carried apart from `label` so a too-narrow column can
                        // fall back to the clock instead of truncating both.
                        time = if (it.allDay) "" else timePrefix(it, prefs).trim(),
                        title = it.title,
                        feedIndex = it.feedIndex,
                        occurrence = it,
                    )
                },
                total = all.size,
                more = if (all.size > shown.size) "+${all.size - shown.size}" else null,
            )
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { context -> WeekGridView(context) },
        update = { view ->
            view.setPalette(palette)
            view.listener = object : WeekGridView.Listener {
                override fun onDaySelected(day: LocalDate) = onSelect(day)
                override fun onEventSelected(occurrence: Occurrence) = onSelectEvent(occurrence)
                override fun onSwipe(direction: Int) = onSwipe(direction)
            }
            view.setModel(
                WeekGridView.Model(
                    weekStart = weekStart,
                    columns = columns,
                    selected = selected,
                    today = today,
                    fontScale = fontScale,
                    uiScale = uiScale,
                )
            )
        },
    )
}

private const val MAX_ROWS_PER_DAY = 60

private fun timePrefix(occ: Occurrence, prefs: com.monthbird.app.data.DisplayPrefs): String {
    if (occ.allDay) return ""
    val start = occ.startInstant ?: return ""
    val zone = occ.zone ?: prefs.zone
    val time = java.time.LocalDateTime.ofInstant(start, zone)
    return prefs.timeText(time) + " "
}
