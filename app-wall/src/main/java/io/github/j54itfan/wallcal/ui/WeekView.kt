package io.github.monthbirdapp.wallcal.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.monthbirdapp.wallcal.ics.Occurrence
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
    prefs: io.github.monthbirdapp.wallcal.data.DisplayPrefs = io.github.monthbirdapp.wallcal.data.DisplayPrefs.DEFAULT,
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
            if (index > 0) Spacer(Modifier.width(6.dp))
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
    prefs: io.github.monthbirdapp.wallcal.data.DisplayPrefs,
) {
    Column(
        modifier
            .fillMaxHeight()            .background(
                when {
                    isSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                    isToday -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.30f)
                    else -> androidx.compose.ui.graphics.Color.Transparent
                },
                RoundedCornerShape(10.dp),
            )
            .clickable(onClick = onClick)
            .padding(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(4.dp))
            Text(
                day.dayOfMonth.toString(),
                fontSize = 16.sp,
                fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(Modifier.height(4.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .background(
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    RoundedCornerShape(8.dp),
                )
                .padding(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            occurrences.forEach { occ ->
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.clickable { onSelectEvent(occ) },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 3.dp),
                    ) {
                        Box(
                            Modifier
                                .size(6.dp)
                                .background(feedColor(occ.feedIndex), CircleShape)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            timePrefix(occ, prefs) + occ.title,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (occurrences.isEmpty()) {
                Text(
                    "—",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

private fun timePrefix(occ: Occurrence, prefs: io.github.monthbirdapp.wallcal.data.DisplayPrefs): String {
    if (occ.allDay) return ""
    val start = occ.startInstant ?: return ""
    val zone = occ.zone ?: prefs.zone
    val time = java.time.LocalDateTime.ofInstant(start, zone)
    return prefs.timeText(time) + " "
}
