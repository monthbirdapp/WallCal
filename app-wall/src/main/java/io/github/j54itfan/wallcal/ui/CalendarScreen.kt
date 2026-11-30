package io.github.monthbirdapp.wallcal.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.monthbirdapp.wallcal.ics.Occurrence
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

private val DOT_COLORS = listOf(
    Color(0xFF9A5B2B), Color(0xFF2B6C9A), Color(0xFF4C9A2B),
    Color(0xFF8A2B9A), Color(0xFF9A2B45), Color(0xFF2B9A8A),
)

fun feedColor(feedIndex: Int): Color = DOT_COLORS[feedIndex % DOT_COLORS.size]

@Composable
fun CalendarScreen(vm: WallCalViewModel) {
    val month by vm.month.collectAsState()
    val selected by vm.selectedDay.collectAsState()
    val occurrences by vm.occurrences.collectAsState()
    val refreshing by vm.refreshing.collectAsState()

    val isLandscape = LocalConfiguration.current.orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        MonthHeader(month, refreshing, vm::prevMonth, vm::nextMonth, vm::goToday)
        Spacer(Modifier.height(8.dp))
        if (isLandscape) {
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(2f)) {
                    WeekdaysHeader()
                    MonthGrid(month, occurrences, selected, Modifier.weight(1f), vm::select)
                }
                Spacer(Modifier.width(12.dp))
                DayList(
                    selected,
                    occurrences.filter { it.day == selected },
                    Modifier.weight(1f).fillMaxHeight(),
                )
            }
        } else {
            WeekdaysHeader()
            MonthGrid(month, occurrences, selected, Modifier.weight(1f), vm::select)
            Spacer(Modifier.height(8.dp))
            DayList(selected, occurrences.filter { it.day == selected }, Modifier.height(160.dp))
        }
    }
}

@Composable
private fun MonthHeader(
    month: YearMonth,
    refreshing: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onToday: () -> Unit,
) {
    val title = month.atDay(1).format(
        java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onPrev) {
            Icon(Icons.Filled.KeyboardArrowLeft, contentDescription = "Previous month")
        }
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.Center,
        )
        IconButton(onClick = onNext) {
            Icon(Icons.Filled.KeyboardArrowRight, contentDescription = "Next month")
        }
        Text(
            if (refreshing) "…" else "Today",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .clickable(onClick = onToday)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun WeekdaysHeader() {
    val firstDay = java.time.temporal.WeekFields.of(Locale.getDefault()).firstDayOfWeek
    Row(Modifier.fillMaxWidth()) {
        for (i in 0 until 7) {
            val day = firstDay.plus(i.toLong())
            Text(
                day.getDisplayName(TextStyle.SHORT, Locale.getDefault()),
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MonthGrid(
    month: YearMonth,
    occurrences: List<Occurrence>,
    selected: LocalDate,
    modifier: Modifier = Modifier,
    onSelect: (LocalDate) -> Unit,
) {
    val firstDay = java.time.temporal.WeekFields.of(Locale.getDefault()).firstDayOfWeek
    val firstOfMonth = month.atDay(1)
    val leading = (firstOfMonth.dayOfWeek.value - firstDay.value + 7) % 7
    val daysInMonth = month.lengthOfMonth()
    val totalCells = leading + daysInMonth
    val rows = (totalCells + 6) / 7

    val byDay = occurrences.groupBy { it.day }
    val today = LocalDate.now()

    Column(modifier) {
        var dayCounter = 1 - leading
        for (row in 0 until rows) {
            Row(Modifier.fillMaxWidth().weight(1f)) {
                for (col in 0 until 7) {
                    val dayNumber = dayCounter++
                    if (dayNumber < 1 || dayNumber > daysInMonth) {
                        Spacer(Modifier.weight(1f))
                        continue
                    }
                    val date = month.atDay(dayNumber)
                    DayCell(
                        date = date,
                        isToday = date == today,
                        isSelected = date == selected,
                        dots = (byDay[date] ?: emptyList()).take(3),
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f, matchHeightConstraintsFirst = false),
                        onClick = { onSelect(date) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DayCell(
    date: LocalDate,
    isToday: Boolean,
    isSelected: Boolean,
    dots: List<Occurrence>,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val bg = when {
        isSelected -> MaterialTheme.colorScheme.primaryContainer
        isToday -> MaterialTheme.colorScheme.secondaryContainer
        else -> Color.Transparent
    }
    Box(
        modifier
            .padding(1.dp)
            .background(bg, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                date.dayOfMonth.toString(),
                fontSize = 14.sp,
                fontWeight = if (isToday || isSelected) FontWeight.Bold else FontWeight.Normal,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                dots.forEachIndexed { i, occ ->
                    Box(
                        Modifier
                            .size(5.dp)
                            .background(
                                feedColor(i),
                                CircleShape,
                            )
                    )
                }
            }
        }
    }
}

@Composable
private fun DayList(day: LocalDate, occurrences: List<Occurrence>, modifier: Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(
                day.toString(),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            if (occurrences.isEmpty()) {
                Text(
                    "—",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    occurrences.forEach { occ ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .size(6.dp)
                                    .background(feedColor(0), CircleShape)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                timePrefix(occ) + occ.title,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun timePrefix(occ: Occurrence): String {
    if (occ.allDay) return ""
    val start = occ.startInstant ?: return ""
    val zone = occ.zone ?: java.time.ZoneId.systemDefault()
    val time = java.time.LocalDateTime.ofInstant(start, zone)
    return String.format("%02d:%02d ", time.hour, time.minute)
}
