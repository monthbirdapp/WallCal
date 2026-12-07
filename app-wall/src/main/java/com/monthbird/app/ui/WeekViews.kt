package com.monthbird.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.monthbird.app.R
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.ui.theme.LocalAppPalette
import com.monthbird.app.ui.theme.LocalFontScale
import com.monthbird.app.ui.theme.LocalUiScale
import com.monthbird.app.ui.theme.gridPaletteOf
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/**
 * WEEK_VIEW_DESIGN v1.0 (周视图合并 2026-12-07) — wrappers that turn the
 * ViewModel's week occurrences into the two classic-View snapshots. Both
 * modes answer "这一周" on ONE page; the segmented toggle in strip B picks
 * the reading (§2).
 */

/** §4: the LIST mode snapshot — 7 date groups, vertical. */
@Composable
fun WeekListPage(
    weekStart: LocalDate,
    occurrences: List<Occurrence>,
    selected: LocalDate,
    today: LocalDate,
    onSelectDay: (LocalDate) -> Unit,
    onSelectEvent: (Occurrence) -> Unit,
    onSwipe: (Int) -> Unit,
    prefs: com.monthbird.app.data.DisplayPrefs,
    modifier: Modifier = Modifier,
) {
    val palette = gridPaletteOf(LocalAppPalette.current)
    val fontScale = LocalFontScale.current
    val uiScale = LocalUiScale.current
    val remindMark = stringResource(R.string.checklist_remind_mark)
    val todayLabel = stringResource(R.string.today)
    val noneLabel = stringResource(R.string.week_no_events)
    val itemSuffix = stringResource(R.string.week_item_suffix)
    val allDayLabel = stringResource(R.string.agenda_all_day)

    val groups = remember(weekStart, occurrences, prefs, remindMark, selected, today) {
        val byDay = occurrences.groupBy { it.day }
        (0 until 7).map { offset ->
            val day = weekStart.plusDays(offset.toLong())
            val all = byDay[day].orEmpty()
            val shown = all.take(60)
            WeekListView.Group(
                date = day,
                weekday = day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()),
                dateText = "${day.monthValue}月${day.dayOfMonth}日",
                isToday = day == today,
                isSelected = day == selected,
                count = all.size,
                rows = shown.map {
                    WeekListView.Row(
                        time = OccurrenceText.time(it, prefs).ifEmpty { allDayLabel },
                        title = it.title,
                        tail = durationLabel(it),
                        feedIndex = it.feedIndex,
                        occurrence = it,
                    )
                },
            )
        }
    }
    AndroidView(
        modifier = modifier,
        factory = { context -> WeekListView(context) },
        update = { view ->
            view.setPalette(palette)
            view.listener = object : WeekListView.Listener {
                override fun onDaySelected(day: LocalDate) = onSelectDay(day)
                override fun onEventSelected(occurrence: Occurrence) = onSelectEvent(occurrence)
                override fun onSwipe(direction: Int) = onSwipe(direction)
            }
            view.setModel(
                WeekListView.Model(
                    groups = groups,
                    fontScale = fontScale,
                    uiScale = uiScale,
                    todayLabel = todayLabel,
                    noneLabel = noneLabel,
                    itemSuffix = itemSuffix,
                ),
            )
        },
    )
}

/** §4.1 right tail: duration when timed, else the place, else nothing. */
private fun durationLabel(o: Occurrence): String {
    if (o.allDay || o.startInstant == null || o.endInstant == null) return o.location
    val minutes = java.time.Duration.between(o.startInstant, o.endInstant).toMinutes()
    return if (minutes in 1..600) "$minutes 分钟" else o.location
}

/** §5: the TIMELINE mode snapshot — 7 day columns over the adaptive axis. */
@Composable
fun WeekTimelinePage(
    weekStart: LocalDate,
    occurrences: List<Occurrence>,
    selected: LocalDate,
    today: LocalDate,
    onSelectDay: (LocalDate) -> Unit,
    onSelectEvent: (Occurrence) -> Unit,
    onSwipe: (Int) -> Unit,
    perfTier: Int,
    prefs: com.monthbird.app.data.DisplayPrefs,
    modifier: Modifier = Modifier,
) {
    val palette = gridPaletteOf(LocalAppPalette.current)
    val fontScale = LocalFontScale.current
    val uiScale = LocalUiScale.current
    val emptyLabel = stringResource(R.string.timeline_empty)
    val overflowLabel = stringResource(R.string.week_overflow)
    val allowLanes = perfTier < 2

    val snapshot = remember(
        weekStart, occurrences, selected, today, perfTier, fontScale, uiScale,
        emptyLabel, overflowLabel,
    ) {
        val days = (0 until 7).map { offset ->
            val date = weekStart.plusDays(offset.toLong())
            WeekTimelineView.DayColumn(
                date = date,
                weekday = date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
                    .uppercase(),
                dateText = date.dayOfMonth.toString(),
                isToday = date == today,
                isWeekend = date.dayOfWeek == java.time.DayOfWeek.SATURDAY ||
                    date.dayOfWeek == java.time.DayOfWeek.SUNDAY,
            )
        }
        val inWeek = occurrences.filter { it.day >= weekStart && it.day <= weekStart.plusDays(6) }
        val zone = prefs.zone
        fun minutesOf(o: Occurrence, end: Boolean): Float {
            val instant = if (end) o.endInstant ?: o.startInstant else o.startInstant
                ?: return if (end) 24f else 0f
            val t = java.time.LocalDateTime.ofInstant(instant, zone)
            return t.hour + t.minute / 60f
        }
        val timed = inWeek.filter { !it.allDay && it.startInstant != null }
        val (axisStart, axisEnd) = weekAxisRange(
            timed.map { minutesOf(it, false) to minutesOf(it, true) },
        )

        // §5.2 (v1.1): the chip shows the FIRST all-day event at a pinned
        // column width; the rest ride the chip tail as "+N" (silently
        // dropping entries is data loss, but the band is only one row tall).
        val allDay = inWeek.filter { it.allDay || it.startInstant == null }
            .groupBy { it.day }
            .map { (day, occs) ->
                WeekTimelineView.AllDayChip(
                    dayIndex = days.indexOfFirst { d -> d.date == day },
                    title = occs.first().title,
                    occurrence = occs.first(),
                    feedIndex = occs.first().feedIndex,
                    extraCount = occs.size - 1,
                )
            }

        // §5.5 (v1.1): lanes are the SOLUTION to overlap, not a default
        // width. Chain same-day events (start order) into overlapping
        // clusters; a cluster's width = colW / its max parallelism. A lonely
        // cluster therefore fills the WHOLE column — the v1.0 unconditional
        // half-width turned every quiet day into narrow strips with dead
        // right halves (design review, 严重). Performance tier §6 keeps the
        // no-split rule: first two events paint over each other, rest → ⋯N.
        data class ColLanes(
            val blocks: List<WeekTimelineView.Block>,
            val overflow: WeekTimelineView.Overflow?,
        )

        fun blockOf(o: Occurrence, s: Float, e: Float, lane: Int, laneCount: Int) =
            WeekTimelineView.Block(
                occurrence = o,
                startH = s, endH = e,
                title = o.title,
                timeLabel = OccurrenceText.time(o, prefs),
                feedIndex = o.feedIndex,
                lane = lane, laneCount = laneCount,
            )

        fun buildColumn(col: Int): ColLanes {
            val date = weekStart.plusDays(col.toLong())
            val dayEvents = timed.filter { it.day == date }
                .sortedBy { minutesOf(it, false) }
                .map { o ->
                    val s = minutesOf(o, false)
                    Triple(o, s, minutesOf(o, true).coerceAtLeast(s + 0.25f))
                }
            val blocks = mutableListOf<WeekTimelineView.Block>()
            val hidden = mutableListOf<Occurrence>()
            var hiddenEnd = 0f

            if (!allowLanes) {
                dayEvents.take(2).forEach { (o, s, e) -> blocks += blockOf(o, s, e, 0, 1) }
                dayEvents.drop(2).forEach { (o, s, e) ->
                    hidden += o
                    hiddenEnd = hiddenEnd.coerceAtLeast(e)
                }
            } else {
                // 1) chain clusters: a run of events where each event starts
                //    before the running cluster's end.
                var cluster = mutableListOf<Triple<Occurrence, Float, Float>>()
                var clusterEnd = Float.NEGATIVE_INFINITY
                val clusters = mutableListOf<List<Triple<Occurrence, Float, Float>>>()
                for (item in dayEvents) {
                    val (_, s, e) = item
                    if (cluster.isNotEmpty() && s >= clusterEnd) {
                        clusters += cluster
                        cluster = mutableListOf()
                        clusterEnd = Float.NEGATIVE_INFINITY
                    }
                    cluster += item
                    clusterEnd = clusterEnd.coerceAtLeast(e)
                }
                if (cluster.isNotEmpty()) clusters += cluster

                // 2) per cluster: singleton → full width; else 2 lanes
                //    (greedy), the rest of a ≥3 cluster joins ⋯N.
                for (c in clusters) {
                    if (c.size == 1) {
                        val (o, s, e) = c[0]
                        blocks += blockOf(o, s, e, 0, 1)
                        continue
                    }
                    val laneEnd = FloatArray(2) { Float.NEGATIVE_INFINITY }
                    for ((o, s, e) in c) {
                        val lane = (0 until 2).firstOrNull { laneEnd[it] <= s }
                        if (lane != null) {
                            laneEnd[lane] = e
                            blocks += blockOf(o, s, e, lane, 2)
                        } else {
                            hidden += o
                            hiddenEnd = hiddenEnd.coerceAtLeast(e)
                        }
                    }
                }
            }
            val overflow = if (hidden.isEmpty()) null else WeekTimelineView.Overflow(
                dayIndex = col, endH = hiddenEnd, count = hidden.size,
                firstHidden = hidden.take(5),
            )
            return ColLanes(blocks, overflow)
        }

        val columns = (0 until 7).map(::buildColumn)

        WeekTimelineView.Model(
            days = days,
            axisStart = axisStart,
            axisEnd = axisEnd,
            lanes = columns.map { it.blocks },
            overflows = columns.mapNotNull { it.overflow },
            allDay = allDay,
            selected = selected,
            nowHour = if (days.any { it.isToday }) {
                val t = java.time.LocalTime.now(prefs.zone)
                t.hour + t.minute / 60f
            } else null,
            perfTier = perfTier,
            fontScale = fontScale,
            uiScale = uiScale,
            emptyLabel = emptyLabel,
            overflowLabel = overflowLabel,
        )
    }
    AndroidView(
        modifier = modifier,
        factory = { context -> WeekTimelineView(context) },
        update = { view ->
            view.setPalette(palette)
            view.listener = object : WeekTimelineView.Listener {
                override fun onDaySelected(day: LocalDate) = onSelectDay(day)
                override fun onEventSelected(occurrence: Occurrence) = onSelectEvent(occurrence)
                override fun onSwipe(direction: Int) = onSwipe(direction)
            }
            view.setModel(snapshot)
        },
    )
}

/**
 * §2: the week strip B — ‹ title › + [列表│时间轴] segmented toggle + [今天].
 * The toggle is a STATIC fill (no slider — MODULE_SYSTEM red line: a moving
 * thumb repaints the whole bar per frame on Mali-400). Title: two months are
 * both written out; no ISO week number (§3.2).
 */
@Composable
fun WeekSwitcherBar(
    weekStart: LocalDate,
    mode: String,
    selectedIsToday: Boolean,
    onModeChange: (String) -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onToday: () -> Unit,
    /** DATE_PICKER §5: the title opens the jump panel. */
    onTitleTap: (() -> Unit)? = null,
) {
    val scale = com.monthbird.app.ui.theme.uiScreenWidthDp() / 1920f
    val d = { v: Float -> (v * scale).dp }
    val hit = { v: Float -> maxOf(v * scale, 48f).dp }
    val listLabel = stringResource(R.string.week_mode_list)
    val timelineLabel = stringResource(R.string.week_mode_timeline)
    val thisWeek = stringResource(R.string.week_this_week)

    val end = weekStart.plusDays(6)
    val title = if (weekStart.monthValue == end.monthValue) {
        "${weekStart.monthValue}月${weekStart.dayOfMonth}日 – ${end.dayOfMonth}日"
    } else {
        "${weekStart.monthValue}月${weekStart.dayOfMonth}日 – ${end.monthValue}月${end.dayOfMonth}日"
    }
    Row(
        Modifier.fillMaxWidth().height(d(92f)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(hit(56f)).clickable(onClick = onPrev),
            contentAlignment = Alignment.Center,
        ) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainer) {
                Box(Modifier.size(d(42f)), contentAlignment = Alignment.Center) {
                    Text(
                        "‹", fontSize = d(24f).value.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        Spacer(Modifier.width(d(10f)))
        Row(verticalAlignment = Alignment.Bottom) {
            TitleTap(onTitleTap) {
                Text(
                    title,
                    fontSize = (44 * scale).sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
            }
            // v1.1 #3: the paging `›` rides the title, not the bar's right
            // edge — it pairs with the leading `‹` as one affordance.
            Spacer(Modifier.width(d(6f)))
            Box(
                Modifier.size(hit(48f)).clickable(onClick = onNext),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "›", fontSize = d(24f).value.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(Modifier.width(d(10f)))
            Text(
                if (selectedIsToday) thisWeek else weekStart.year.toString(),
                fontSize = (28 * scale).sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.weight(1f))
        // §2 toggle: 168×40 pill, two equal segments, static fill.
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.size(width = d(168f), height = d(40f)),
        ) {
            Row {
                SegSegment(listLabel, mode == "list", Modifier.weight(1f)) { onModeChange("list") }
                SegSegment(timelineLabel, mode == "timeline", Modifier.weight(1f)) {
                    onModeChange("timeline")
                }
            }
        }
        Spacer(Modifier.width(d(16f)))
        val ghost = selectedIsToday
        Surface(
            onClick = onToday,
            enabled = !ghost,
            shape = RoundedCornerShape(50),
            color = if (ghost) Color.Transparent else MaterialTheme.colorScheme.primary,
            contentColor = if (ghost) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onPrimary,
            border = if (ghost) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
            modifier = Modifier.size(width = d(112f), height = d(46f)),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.today),
                    fontSize = (20 * scale).sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.width(d(24f)))
    }
}

@Composable
private fun RowScope.SegSegment(
    label: String,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val scale = com.monthbird.app.ui.theme.uiScreenWidthDp() / 1920f
    Box(
        modifier
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Surface(
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                shape = RoundedCornerShape(50),
                modifier = Modifier.matchParentSize(),
            ) {}
        }
        Text(
            label,
            fontSize = (15 * scale).sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}
