package com.monthbird.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import com.monthbird.app.R
import com.monthbird.app.data.DisplayPrefs
import com.monthbird.app.hub.model.FeedSubscription
import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.ui.theme.LocalAppPalette
import com.monthbird.app.ui.theme.LocalFontScale
import com.monthbird.app.ui.theme.LocalUiScale
import com.monthbird.app.ui.theme.gridPaletteOf
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.TextStyle
import java.util.Locale

/**
 * Week timeline wrapper: turns the ViewModel's week occurrences into the flat
 * snapshot [TimelineGridView] draws. Member columns follow the source colour
 * (`Occurrence.feedIndex`), labelled from the subscription owner's member
 * profile when there is one.
 */
@Composable
fun TimelineWeekView(
    weekStart: LocalDate,
    occurrences: List<Occurrence>,
    subscriptions: List<FeedSubscription>,
    members: List<MemberProfile>,
    today: LocalDate,
    onSelectDay: (LocalDate) -> Unit,
    onSelectEvent: (Occurrence) -> Unit,
    modifier: Modifier = Modifier,
    prefs: DisplayPrefs = DisplayPrefs.DEFAULT,
) {
    val palette = gridPaletteOf(LocalAppPalette.current)
    val fontScale = LocalFontScale.current
    val uiScale = LocalUiScale.current
    val emptyText = stringResource(R.string.timeline_empty)

    val snapshot = remember(weekStart, occurrences, subscriptions, members, prefs, emptyText) {
        val weekEnd = weekStart.plusDays(6)
        val inWeek = occurrences.filter { it.day >= weekStart && it.day <= weekEnd }
        val days = (0 until 7).map { weekStart.plusDays(it.toLong()) }

        // One column per colour actually present this week: a member with no
        // events does not get an empty strip on the wall.
        val colorIndexes = inWeek.map { it.feedIndex }.distinct().sorted()
        val memberIndex = HashMap<Int, Int>(colorIndexes.size * 2)
        val columns = colorIndexes.mapIndexed { i, color ->
            memberIndex[color] = i
            val sub = subscriptions.firstOrNull { it.colorIndex == color }
            val profile = sub?.ownerFingerprint?.let { fp ->
                members.firstOrNull { it.fingerprint == fp }
            }
            val label = profile?.displayName?.takeIf { it.isNotBlank() }
                ?: sub?.displayName
                ?: "Member"
            TimelineGridView.Member(
                colorIndex = color,
                label = label,
                color = palette.dots.getOrNull(color.mod(palette.dots.size.coerceAtLeast(1)))
                    ?: palette.accent,
            )
        }

        val events = ArrayList<TimelineGridView.Event>(inWeek.size.coerceAtMost(MAX_EVENTS))
        val zone = prefs.zone
        for (occ in inWeek) {
            if (events.size >= MAX_EVENTS) break
            val member = memberIndex[occ.feedIndex] ?: continue
            val dayIndex = occ.day.toEpochDay().minus(weekStart.toEpochDay()).toInt()
            if (occ.allDay) {
                events.add(
                    TimelineGridView.Event(
                        dayIndex = dayIndex,
                        memberIndex = member,
                        startMin = 0,
                        endMin = 0,
                        allDay = true,
                        title = occ.title,
                        timeLabel = "",
                        occurrence = occ,
                    )
                )
                continue
            }
            val start = occ.startInstant ?: continue
            val startTime = LocalDateTime.ofInstant(start, occ.zone ?: zone)
            val startMin = startTime.hour * 60 + startTime.minute
            val endTime = occ.endInstant?.let { LocalDateTime.ofInstant(it, occ.zone ?: zone) }
            val rawEnd = when {
                endTime == null -> startMin + 30
                endTime.toLocalDate() > occ.day -> 24 * 60
                else -> endTime.hour * 60 + endTime.minute
            }
            events.add(
                TimelineGridView.Event(
                    dayIndex = dayIndex,
                    memberIndex = member,
                    startMin = startMin,
                    endMin = rawEnd.coerceAtLeast(startMin + MIN_BLOCK_MIN),
                    allDay = false,
                    title = occ.title,
                    timeLabel = prefs.timeText(startTime.hour, startTime.minute),
                    occurrence = occ,
                )
            )
        }

        TimelineGridView.Model(
            weekStart = weekStart,
            days = days,
            members = columns,
            events = events,
            dayLabels = days.map {
                it.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()).uppercase()
            },
            today = today,
            emptyText = emptyText,
            fontScale = fontScale,
            uiScale = uiScale,
        )
    }

    AndroidView(
        modifier = modifier,
        factory = { context -> TimelineGridView(context) },
        update = { view ->
            view.setPalette(palette)
            view.listener = object : TimelineGridView.Listener {
                override fun onEventSelected(occurrence: Occurrence) = onSelectEvent(occurrence)
                override fun onDaySelected(day: LocalDate) = onSelectDay(day)
            }
            view.setModel(snapshot)
        },
    )
}

private const val MAX_EVENTS = 1500

/** Minimum drawn duration so a 5-minute event stays tappable. */
private const val MIN_BLOCK_MIN = 20
