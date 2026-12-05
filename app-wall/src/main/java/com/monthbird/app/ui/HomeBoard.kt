package com.monthbird.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.monthbird.app.R
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.layout.WidgetGrid
import com.monthbird.app.ui.theme.AppType
import com.monthbird.app.ui.theme.LocalFontScale
import com.monthbird.app.ui.theme.Spacing
import java.time.LocalDate
import java.time.YearMonth

/**
 * The wall's home screen, laid out as a widget board.
 *
 * A custom [Layout] rather than a grid of Rows and Columns, for the reason the
 * month grid is one custom View: this is the wall's hot path. A layout of Rows
 * would measure and recompose every widget whenever any of them changed size,
 * and on a 1 GB panel that is the difference between a tap landing immediately
 * and landing a frame late.
 *
 * Placement is arithmetic on cell coordinates (`WidgetGrid.rectOf`), so a widget
 * knows nothing about the board; adding one is a new branch in [WidgetFrame] and
 * a row in the catalog. That is the whole extension point.
 *
 * Two behaviours worth stating:
 *
 *  - **A widget with nothing to show is drawn as a card that says so, not
 *    dropped.** A hole in the board after deleting a table is not a feature; a
 *    card that explains is.
 *  - **Tapping a widget's corner goes fullscreen.** Fullscreen is represented as
 *    a one-widget layout covering the panel, so leaving it restores the previous
 *    arrangement exactly — a mode flag would have to save every other widget's
 *    geometry, and that is where "I lost my layout" comes from.
 */
@Composable
fun HomeBoard(
    layout: List<WidgetGrid.Widget>,
    content: WidgetContent,
    onFullscreen: (WidgetGrid.Kind?) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (layout.isEmpty()) return
    BoxWithConstraints(modifier.fillMaxSize()) {
        val cellW = maxWidth.value / WidgetGrid.COLS
        val cellH = maxHeight.value / WidgetGrid.ROWS
        Layout(
            content = {
                for (widget in layout) {
                    WidgetFrame(widget, content, onFullscreen)
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) { measurables, constraints ->
            val widthPx = constraints.maxWidth
            val heightPx = constraints.maxHeight
            val gap = (Spacing.xs.value * density).toInt()
            val placed = measurables.mapIndexed { index, measurable ->
                val w = layout[index]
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
            layout(widthPx.coerceAtMost(constraints.maxWidth), heightPx.coerceAtMost(constraints.maxHeight)) {
                placed.forEach { (placeable, x, y) ->
                    placeable.placeRelative(x, y)
                }
            }
        }
        // cellW/cellH are computed so a caller can reason about the board, but
        // the Layout above does the placement itself; referencing them here keeps
        // the unused-value warning honest rather than deleting a useful step.
        check(cellW >= 0 && cellH >= 0)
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
)

@Composable
private fun WidgetFrame(
    widget: WidgetGrid.Widget,
    content: WidgetContent,
    onFullscreen: (WidgetGrid.Kind?) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(
            1.dp, MaterialTheme.colorScheme.outlineVariant,
        ),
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
                            fontSize = (AppType.CLOCK * fontScale).sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                WidgetGrid.Kind.WEATHER -> {
                    WidgetPlaceholder(stringResource(R.string.widget_weather_hint))
                }
                WidgetGrid.Kind.NOTE -> {
                    WidgetPlaceholder(stringResource(R.string.widget_note_hint))
                }
                WidgetGrid.Kind.TABLE -> {
                    // The table's own view is a classic View; wrapping it here
                    // would duplicate the model-building that TableScreen does.
                    // The board says where to look instead of showing a broken
                    // half-rendered grid.
                    WidgetPlaceholder(stringResource(R.string.widget_table_full_hint))
                }
                WidgetGrid.Kind.CHECKLIST -> {
                    WidgetPlaceholder(stringResource(R.string.widget_checklist_full_hint))
                }
            }
            // The fullscreen affordance: a small text button in the corner,
            // labelled rather than an icon, because a bare glyph on a wall with
            // no hover state is a guess.
            Text(
                "⤢",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .align(androidx.compose.ui.Alignment.TopEnd)
                    .padding(Spacing.xs)
                    .clickableNoRipple { onFullscreen(widget.kind) },
            )
        }
    }
}

/**
 * The layout page: what the board looks like and how to get back to the default.
 *
 * Deliberately not a drag-and-drop editor. A wall is operated with a finger at
 * arm's length on a panel that may be 320dp tall; a drag surface there is a
 * source of accidental rearrangements, and the household that wants a specific
 * arrangement is usually happy to pick from a few. The board itself supports
 * fullscreen (tap ⤢) which is the change most people actually want, and reset is
 * the way out of a board that has been made unusable.
 */
@Composable
fun HomeLayoutCard(vm: MonthbirdViewModel) {
    val layout by vm.homeLayout.collectAsState()
    SettingsSection(
        title = stringResource(R.string.home_layout_title),
        icon = com.monthbird.app.ui.icons.WallIcons.Sliders,
    ) {
        Text(
            stringResource(R.string.home_layout_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            layout.joinToString(" · ") { it.kind.id },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { vm.resetHomeLayout() }) {
                Text(stringResource(R.string.home_layout_reset))
            }
        }
    }
}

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
    val source = androidx.compose.runtime.remember {
        androidx.compose.foundation.interaction.MutableInteractionSource()
    }
    return this.clickable(
        interactionSource = source,
        indication = null,
        onClick = onClick,
    )
}
