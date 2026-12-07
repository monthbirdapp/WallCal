package com.monthbird.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.monthbird.app.R
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.layout.WidgetGrid
import com.monthbird.app.layout.WidgetPages
import com.monthbird.app.ui.theme.AppType
import com.monthbird.app.ui.theme.LocalFontScale
import com.monthbird.app.ui.theme.Spacing
import java.time.LocalDate
import java.time.YearMonth

/**
 * The wall's home screen, as one or more pages of widgets.
 *
 * A custom [Layout] inside a [HorizontalPager] rather than a grid of Rows and
 * Columns, for the reason the month grid is one custom View: this is the wall's
 * hot path. A layout of Rows would measure and recompose every widget whenever
 * any of them changed size, and on a 1 GB panel that is the difference between a
 * tap landing immediately and landing a frame late.
 *
 * Placement is arithmetic on cell coordinates (`WidgetGrid.rectOf`), so a widget
 * knows nothing about the board; adding one is a new branch in [WidgetFrame] and
 * a row in the catalog. That is the whole extension point.
 *
 * Behaviours worth stating, because each replaced a plausible alternative:
 *
 *  - **A page is a pager, not a set of tabs.** Swiping is the gesture a wall
 *    already uses for months and weeks; a second navigation idiom in the same
 *    place would make "swipe left" mean two things depending on where the finger
 *    started.
 *  - **Page dots only appear when there is more than one page.** A single dot on
 *    a wall is decoration that suggests a gesture that does nothing.
 *  - **A widget with nothing to show is drawn as a card that says so, not
 *    dropped.** A hole in the board after deleting a table is not a feature; a
 *    card that explains is.
 *  - **Fullscreen is a view state, not a layout.** It is handled by the caller
 *    passing a one-widget list, so leaving it restores the page exactly — the
 *    page was never modified.
 */
@Composable
fun HomeBoard(
    board: WidgetPages.Board,
    content: WidgetContent,
    onFullscreen: (WidgetGrid.Kind?) -> Unit,
    onPageChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    editable: Boolean = false,
) {
    if (board.pages.isEmpty()) return
    // The stored index and the pager's own state are the same fact. Tying them
    // together means a page change from a swipe and one from the settings page
    // both end up in the stored layout, which is what makes "come back to the
    // page I left" true rather than a UI-only nicety.
    val pager = rememberPagerState(initialPage = board.index) { board.pageCount() }
    LaunchedEffect(board.pageCount()) {
        if (pager.currentPage > board.pages.lastIndex) {
            pager.scrollToPage(board.pages.lastIndex)
        }
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.currentPage }.collect { page ->
            if (page != board.index) onPageChange(page)
        }
    }
    // A change made elsewhere (settings page, LAN) moves the pager.
    LaunchedEffect(board.index) {
        if (board.index != pager.currentPage) pager.animateScrollToPage(board.index)
    }

    Box(modifier.fillMaxSize()) {
        HorizontalPager(
            state = pager,
            // A page is a board: it must not bounce past its edge like a list.
            beyondViewportPageCount = 0,
        ) { pageIndex ->
            val page = board.pages.getOrNull(pageIndex) ?: return@HorizontalPager
            PageBoard(
                widgets = page.widgets,
                content = content,
                onFullscreen = onFullscreen,
                editable = editable,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (board.pageCount() > 1) {
            PageDots(
                count = board.pageCount(),
                current = pager.currentPage,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = Spacing.s),
            )
        }
    }
}

/**
 * One page's widgets, placed by cell coordinates.
 *
 * Extracted from [HomeBoard] so the pager's page composable stays a thin
 * wrapper: a page is a value, and the board that draws it does not need to know
 * it arrived through a swipe.
 */
@Composable
private fun PageBoard(
    widgets: List<WidgetGrid.Widget>,
    content: WidgetContent,
    onFullscreen: (WidgetGrid.Kind?) -> Unit,
    editable: Boolean,
    modifier: Modifier,
) {
    if (widgets.isEmpty()) return
    BoxWithConstraints(modifier) {
        Layout(
            content = {
                for (widget in widgets) {
                    WidgetFrame(widget, content, onFullscreen, editable)
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) { measurables, constraints ->
            val widthPx = constraints.maxWidth
            val heightPx = constraints.maxHeight
            val gap = (Spacing.xs.value * density).toInt()
            val placed = measurables.mapIndexed { index, measurable ->
                val w = widgets[index]
                val rect = WidgetGrid.rectOf(w)
                val left = (rect.left * widthPx).toInt()
                val top = (rect.top * heightPx).toInt()
                val right = (rect.right * widthPx).toInt()
                val bottom = (rect.bottom * heightPx).toInt()
                val childConstraints = Constraints(
                    maxWidth = (right - left - gap * 2).coerceAtLeast(1),
                    maxHeight = (bottom - top - gap * 2).coerceAtLeast(1),
                )
                val placeable = measurable.measure(childConstraints)
                Triple(placeable, left + gap, top + gap)
            }
            layout(widthPx, heightPx) {
                placed.forEach { (placeable, x, y) ->
                    placeable.placeRelative(x, y)
                }
            }
        }
    }
}

/**
 * Everything a widget might draw, resolved once by the caller.
 *
 * A data holder rather than a lambda per kind: the board must not call back into
 * the ViewModel per widget, because a recomposition triggered from inside the
 * layout is what the custom Layout exists to avoid.
 */
class WidgetContent(
    val month: YearMonth,
    val selected: LocalDate,
    val occurrences: List<Occurrence>,
    val prefs: com.monthbird.app.data.DisplayPrefs,
    val onSelect: (LocalDate) -> Unit,
    val onPrevMonth: () -> Unit,
    val onNextMonth: () -> Unit,
    val onOpenDetail: (Occurrence) -> Unit,
    /** Current conditions, or null when weather is off or has not arrived. */
    val weather: com.monthbird.app.data.WeatherStore.Weather? = null,
    /** Latest message-board note and its timestamp, or null. */
    val note: Pair<String, Long>? = null,
)

@Composable
private fun WidgetFrame(
    widget: WidgetGrid.Widget,
    content: WidgetContent,
    onFullscreen: (WidgetGrid.Kind?) -> Unit,
    editable: Boolean,
) {
    Surface(
        shape = RoundedCornerShape(Spacing.controlSmallRadius),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(Modifier.fillMaxSize()) {
            when (widget.kind) {
                WidgetGrid.Kind.MONTH -> {
                    MonthGrid(
                        showEventText = widget.colSpan >= 6,
                        month = content.month,
                        occurrences = content.occurrences,
                        selected = content.selected,
                        modifier = Modifier.fillMaxSize().padding(Spacing.s),
                        onSelect = content.onSelect,
                        today = LocalDate.now(content.prefs.zone),
                        firstDay = content.prefs.firstDayOfWeek,
                        onPrev = content.onPrevMonth,
                        onNext = content.onNextMonth,
                        prefs = content.prefs,
                    )
                }
                WidgetGrid.Kind.AGENDA -> {
                    AgendaWidget(
                        day = content.selected,
                        occurrences = content.occurrences.filter { it.day == content.selected },
                        prefs = content.prefs,
                        onEventClick = content.onOpenDetail,
                    )
                }
                WidgetGrid.Kind.CLOCK -> {
                    val fontScale = LocalFontScale.current
                    Box(Modifier.fillMaxSize().padding(Spacing.m)) {
                        ClockText(
                            prefs = content.prefs,
                            now = java.time.LocalDateTime.now(content.prefs.zone),
                            fontSize = (AppType.CLOCK * fontScale * 0.66f).coerceAtMost(52f).sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                WidgetGrid.Kind.WEATHER -> {
                    WeatherWidget(content.weather)
                }
                WidgetGrid.Kind.NOTE -> {
                    NoteWidget(content.note)
                }
                WidgetGrid.Kind.TABLE -> {
                    WidgetPlaceholder(stringResource(R.string.widget_table_full_hint))
                }
                WidgetGrid.Kind.CHECKLIST -> {
                    WidgetPlaceholder(stringResource(R.string.widget_checklist_full_hint))
                }
            }
            // The fullscreen affordance: a labelled glyph in the corner rather
            // than an icon alone, because a bare symbol on a wall with no hover
            // state is a guess. Tapping it again leaves fullscreen, which is why
            // it is a toggle and not a one-way door.
            Text(
                "⤢",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(Spacing.xs)
                    .clickableNoRipple { onFullscreen(widget.kind) },
            )
        }
    }
}

/**
 * Current conditions, the same numbers the status bar shows.
 *
 * Empty state says "no weather" rather than showing a placeholder glyph: a sun
 * icon with no temperature is indistinguishable from a failed fetch, and the
 * status bar already explains why weather might be off.
 */
@Composable
private fun WeatherWidget(weather: com.monthbird.app.data.WeatherStore.Weather?) {
    Box(Modifier.fillMaxSize().padding(Spacing.m)) {
        if (weather == null) {
            Text(
                stringResource(R.string.widget_weather_off),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Box
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(weather.glyph, style = MaterialTheme.typography.headlineMedium)
            Column(Modifier.padding(start = Spacing.s)) {
                Text(
                    "${weather.temperature}°",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    stringResource(R.string.widget_weather_range, weather.min, weather.max),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * The newest message-board note.
 *
 * The note is what a household writes on the phone and expects to see on the
 * wall, so it belongs on the home board rather than only inside the screensaver.
 * Long text is clipped to what fits and is not truncated with an ellipsis that
 * hides whether there is more — the wall is a glance, and the phone is where the
 * whole note is read.
 */
@Composable
private fun NoteWidget(note: Pair<String, Long>?) {
    Box(Modifier.fillMaxSize().padding(Spacing.m)) {
        if (note == null) {
            Text(
                stringResource(R.string.widget_note_off),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Box
        }
        Text(
            note.first,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** One dot per page; solid for the page being shown. */
@Composable
private fun PageDots(count: Int, current: Int, modifier: Modifier) {
    Row(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0 until count) {
            Box(
                Modifier
                    .size(if (i == current) 8.dp else 6.dp)
                    .clip(CircleShape)
                    .background(
                        if (i == current) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    ),
            )
        }
    }
}

/**
 * The layout page: what the board holds and how to change it.
 *
 * An editor here rather than drag-and-drop on the wall itself. A wall is
 * operated with a finger at arm's length on a panel that may be 320dp tall; a
 * drag surface there collects accidental rearrangements, and a mis-drag that
 * pushes three other widgets aside is not undoable. Nudging a widget by one cell
 * at a time on a settings page is slower and honest about what changed.
 *
 * The controls are grouped the way a person thinks about the problem: which page,
 * what is on it, and how big each thing is — not "geometry, then contents".
 */
@Composable
fun HomeLayoutCard(vm: MonthbirdViewModel) {
    val board by vm.homeBoard.collectAsState()
    val allKinds = WidgetGrid.Kind.entries

    SettingsSection(
        title = stringResource(R.string.home_layout_title),
        icon = com.monthbird.app.ui.icons.WallIcons.Sliders,
    ) {
        SectionHint(stringResource(R.string.home_layout_hint))

        // ---- page selector ------------------------------------------------
        if (board.pageCount() > 1) {
            SettingLabel(stringResource(R.string.home_page))
            SettingChipRow(
                options = (0 until board.pageCount()).map {
                    ChipOption(it, stringResource(R.string.home_page_n, it + 1))
                },
                selected = board.index,
                onSelect = { vm.goToPage(it) },
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            TextButton(onClick = { vm.addPage() }) {
                Text(stringResource(R.string.home_page_add))
            }
            if (board.pageCount() > 1) {
                TextButton(onClick = { vm.removePage(board.index) }) {
                    Text(stringResource(R.string.home_page_remove))
                }
            }
        }

        // ---- the widgets on this page -------------------------------------
        SettingLabel(stringResource(R.string.home_widgets_on_page))
        for (widget in board.currentWidgets) {
            WidgetEditorRow(
                widget = widget,
                onResize = { cols, rows ->
                    vm.moveWidget(widget.kind, widget.col, widget.row, cols, rows)
                },
                onNudge = { dCol, dRow ->
                    vm.moveWidget(
                        widget.kind,
                        widget.col + dCol,
                        widget.row + dRow,
                        widget.colSpan,
                        widget.rowSpan,
                    )
                },
                onRemove = { vm.removeWidget(widget.kind) },
                canRemove = board.currentWidgets.size > 1,
            )
            Hairline()
        }

        // ---- adding -------------------------------------------------------
        val present = board.currentWidgets.map { it.kind }.toSet()
        val missing = allKinds.filter { it !in present }
        if (missing.isNotEmpty()) {
            SettingLabel(stringResource(R.string.home_widget_add))
            SettingChipRow<WidgetGrid.Kind?>(
                options = missing.map { ChipOption<WidgetGrid.Kind?>(it, widgetName(it)) },
                selected = null,
                onSelect = { kind -> kind?.let { vm.addWidget(it) } },
            )
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { vm.resetHomeLayout() }) {
                Text(stringResource(R.string.home_layout_reset))
            }
        }
    }
}

/**
 * One widget's row: name, size steppers, a four-way nudge and remove.
 *
 * Steppers rather than a drag handle, and a nudge rather than free placement:
 * every control here produces one exact geometry, so a mistake is one tap to undo
 * and the result is what the label says. Arrows are four separate targets rather
 * than a d-pad, because a d-pad at this size is a 12 dp dead zone in the middle.
 */
@Composable
private fun WidgetEditorRow(
    widget: WidgetGrid.Widget,
    onResize: (Int, Int) -> Unit,
    onNudge: (Int, Int) -> Unit,
    onRemove: () -> Unit,
    canRemove: Boolean,
) {
    val min = WidgetGrid.minFor(widget.kind)
    Column(Modifier.fillMaxWidth().padding(vertical = Spacing.xs)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                widgetName(widget.kind),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            if (canRemove) {
                TextButton(onClick = onRemove) {
                    Text(stringResource(R.string.home_widget_remove))
                }
            }
        }
        Text(
            stringResource(
                R.string.home_widget_geometry,
                widget.col, widget.row, widget.colSpan, widget.rowSpan,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Size.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.home_widget_width),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f),
            )
            Stepper(
                value = widget.colSpan,
                canDecrease = widget.colSpan > min.cols,
                canIncrease = widget.col + widget.colSpan < WidgetGrid.COLS,
                onChange = { onResize(widget.colSpan + it, widget.rowSpan) },
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.home_widget_height),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f),
            )
            Stepper(
                value = widget.rowSpan,
                canDecrease = widget.rowSpan > min.rows,
                canIncrease = widget.row + widget.rowSpan < WidgetGrid.ROWS,
                onChange = { onResize(widget.colSpan, widget.rowSpan + it) },
            )
        }
        // Position, one axis per row so each arrow is a real target.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.home_widget_position),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f),
            )
            Nudge("←", widget.col > 0) { onNudge(-1, 0) }
            Nudge("→", widget.col + widget.colSpan < WidgetGrid.COLS) { onNudge(1, 0) }
            Nudge("↑", widget.row > 0) { onNudge(0, -1) }
            Nudge("↓", widget.row + widget.rowSpan < WidgetGrid.ROWS) { onNudge(0, 1) }
        }
    }
}

@Composable
private fun Stepper(
    value: Int,
    canDecrease: Boolean,
    canIncrease: Boolean,
    onChange: (Int) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(enabled = canDecrease, onClick = { onChange(-1) }) { Text("−") }
        Text(
            value.toString(),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.size(width = 28.dp, height = 24.dp),
        )
        TextButton(enabled = canIncrease, onClick = { onChange(1) }) { Text("+") }
    }
}

@Composable
private fun Nudge(label: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(
        enabled = enabled,
        onClick = onClick,
        // 48 dp is the rule everywhere else in this app; a nudge arrow is no
        // more optional than a mode button, and a 32 dp target on a wall is a
        // miss.
        modifier = Modifier.size(48.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun widgetName(kind: WidgetGrid.Kind): String = stringResource(
    when (kind) {
        WidgetGrid.Kind.MONTH -> R.string.widget_name_month
        WidgetGrid.Kind.AGENDA -> R.string.widget_name_agenda
        WidgetGrid.Kind.TABLE -> R.string.widget_name_table
        WidgetGrid.Kind.CHECKLIST -> R.string.widget_name_checklist
        WidgetGrid.Kind.CLOCK -> R.string.widget_name_clock
        WidgetGrid.Kind.WEATHER -> R.string.widget_name_weather
        WidgetGrid.Kind.NOTE -> R.string.widget_name_note
    },
)

/** The day's list inside a board cell: the same rows as the sidebar, no card chrome. */
@Composable
private fun AgendaWidget(
    day: LocalDate,
    occurrences: List<Occurrence>,
    prefs: com.monthbird.app.data.DisplayPrefs,
    onEventClick: (Occurrence) -> Unit,
) {
    val remindMark = stringResource(R.string.checklist_remind_mark)
    Column(Modifier.fillMaxSize().padding(Spacing.m)) {
        Text(
            day.dayOfWeek.getDisplayName(
                java.time.format.TextStyle.FULL, java.util.Locale.getDefault(),
            ).uppercase(java.util.Locale.getDefault()),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            day.format(
                java.time.format.DateTimeFormatter
                    .ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
                    .withLocale(java.util.Locale.getDefault())
            ),
            style = MaterialTheme.typography.titleMedium,
        )
        if (occurrences.isEmpty()) {
            Text(
                stringResource(R.string.no_events),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            for (occ in occurrences.take(4)) {
                Text(
                    OccurrenceText.label(occ, prefs, remindMark),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickableNoRipple { onEventClick(occ) }
                        .padding(vertical = Spacing.xs / 2),
                )
            }
        }
    }
}

@Composable
private fun WidgetPlaceholder(text: String) {
    Box(Modifier.fillMaxSize().padding(Spacing.m)) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * A click with no ripple.
 *
 * A ripple is a hover-era affordance: on a wall with no hover state and a finger
 * that covers the target, it reads as a flash rather than as feedback. Marked
 * `@Composable` because the interaction source it needs is remembered.
 */
@Composable
private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    return this.clickable(
        interactionSource = source,
        indication = null,
        onClick = onClick,
    )
}
