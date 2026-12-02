package io.github.monthbirdapp.monthbird.ui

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.monthbirdapp.monthbird.R
import io.github.monthbirdapp.monthbird.ui.theme.Spacing
import io.github.monthbirdapp.monthbird.ics.Occurrence
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/**
 * Week view: 7 day columns side by side, each listing its occurrences.
 * This is the wall unit's at-a-glance view (landscape). Event lists change
 * rarely — left in Compose; the month grid stays the classic-View hot path.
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
    prefs: io.github.monthbirdapp.monthbird.data.DisplayPrefs = io.github.monthbirdapp.monthbird.data.DisplayPrefs.DEFAULT,
    onSwipe: (Int) -> Unit = {},
) {
    Row(
        modifier
            .fillMaxSize()
            // Horizontal drag = slide the 7-day window; taps stay with the chips.
            .pointerInput(Unit) {
                var accumulated = 0f
                detectHorizontalDragGestures(
                    onDragStart = { accumulated = 0f },
                    onDragEnd = {
                        if (accumulated < -140f) onSwipe(1)
                        else if (accumulated > 140f) onSwipe(-1)
                    },
                ) { _, dragAmount ->
                    accumulated += dragAmount
                }
            },
    ) {
        val days = (0 until 7).map { weekStart.plusDays(it.toLong()) }
        days.forEachIndexed { index, day ->
            if (index > 0) {
                androidx.compose.foundation.layout.Box(
                    Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                )
            }
            val dayOccs = occurrences.filter { it.day == day }
            DayColumn(
                day = day,
                occurrences = dayOccs,
                isSelected = day == selected,
                isToday = day == today,
                modifier = Modifier.weight(1f),
                onClick = { onSelect(day) },
                onSelectEvent = onSelectEvent,
                prefs = prefs,
            )
        }
    }
}

@Composable
private fun DayColumn(
    day: LocalDate,
    occurrences: List<Occurrence>,
    isSelected: Boolean,
    isToday: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
    onSelectEvent: (Occurrence) -> Unit,
    prefs: io.github.monthbirdapp.monthbird.data.DisplayPrefs,
) {
    Column(
        modifier
            .fillMaxHeight()
            // Selection is an accent rule under the day header — a column
            // fill reads as a loading placeholder, not a selection.
            .clickable(onClick = onClick)
            .padding(horizontal = Spacing.m, vertical = Spacing.s),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()).uppercase(),
                style = MaterialTheme.typography.labelSmall,
                letterSpacing = 1.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                day.dayOfMonth.toString(),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isToday) FontWeight.Bold else FontWeight.Medium,
                color = if (isToday) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(Modifier.height(6.dp))
        if (isSelected) {
            androidx.compose.foundation.layout.Box(
                Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(MaterialTheme.colorScheme.primary)
            )
        } else {
            Spacer(Modifier.height(2.dp))
        }
        Spacer(Modifier.height(6.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .padding(top = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            occurrences.forEach { occ ->
                // Flat agenda rows, not mini cards: seven columns of bordered
                // tiles read as a demo, and the border is pure noise here.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 34.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onSelectEvent(occ) }
                        .padding(horizontal = Spacing.xs, vertical = Spacing.xs),
                ) {
                    Box(
                        Modifier
                            .size(6.dp)
                            .background(feedColor(occ.feedIndex), CircleShape)
                    )
                    Spacer(Modifier.width(Spacing.xs))
                    Text(
                        timePrefix(occ, prefs) + occ.title,
                        style = MaterialTheme.typography.bodyMedium,
                        // One line keeps thirty rows scannable on a wall;
                        // the agenda beside the month grid shows the rest.
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            // Only the selected column explains itself; seven "No events"
            // labels would read as noise.
            if (occurrences.isEmpty() && isSelected) {
                Text(
                    stringResource(R.string.no_events),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
            }
        }
    }
}

private fun timePrefix(occ: Occurrence, prefs: io.github.monthbirdapp.monthbird.data.DisplayPrefs): String {
    if (occ.allDay) return ""
    val start = occ.startInstant ?: return ""
    val zone = occ.zone ?: prefs.zone
    val time = java.time.LocalDateTime.ofInstant(start, zone)
    return prefs.timeText(time) + " "
}
