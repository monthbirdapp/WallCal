package com.monthbird.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.border
import com.monthbird.app.R
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import com.monthbird.app.skin.clay.R.drawable
import com.monthbird.app.hub.lan.ViewMode
import com.monthbird.app.data.WeatherStore
import com.monthbird.app.ui.theme.AppType
import com.monthbird.app.ui.theme.LocalFontScale
import com.monthbird.app.ui.theme.Spacing
import com.monthbird.app.ui.theme.Touch
import com.monthbird.app.ui.theme.designPx
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * The wall calendar's custom status bar — replaces the old bottom-tab
 * chrome. Left: live date + time (display timezone, 12/24h aware). Middle:
 * current weather glyph + temperature. Right: month/week toggle and the
 * settings entry. Everything here is display-only state from the same
 * DisplayPrefs path the rest of the app uses.
 */
@Composable
fun WallStatusBar(
    vm: MonthbirdViewModel,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    // The view this bar talks to: Home's fixed view on home, the opened
    // view on a calendar page (产品决定 2026-12-06). The bar no longer
    // switches views — the app list owns that.
    displayMode: ViewMode,
    // Non-null while an action has lifted the island out of the bar.
    islandMessage: String? = null,
    // Status-bar action slots (产品决定 2026-12-06): the immediate triggers
    // (screensaver / sleep / refresh / briefing) live here, positions fixed,
    // editable by long-press like the nav bar's pinned slots.
    actions: List<String> = emptyList(),
    actionEntries: List<com.monthbird.app.ui.shell.ResolvedEntry> = emptyList(),
    onRunAction: (com.monthbird.app.ui.shell.ResolvedEntry) -> Unit = {},
    onEditActions: () -> Unit = {},
) {
    val prefs by vm.displayPrefs.collectAsState()
    val viewMode = displayMode
    val refreshing by vm.refreshing.collectAsState()
    val month by vm.month.collectAsState()
    val selected by vm.selectedDay.collectAsState()
    val fontScale = LocalFontScale.current
    val context = LocalContext.current
    val weather = remember(context) { WeatherStore.get(context) }
    val currentWeather by weather.current.collectAsState()

    val now = rememberNow(prefs.zone)
    LaunchedEffect(prefs) { weather.refreshIfNeeded() }

    // A phone-turned-wall has ~390dp: the fixed weather slot and long date
    // left the date Text zero width, so it wrapped one character per line and
    // grew the bar to half the screen. Below 600dp the bar keeps only what it
    // needs: short date, clock, mode switch, icons.
    val widthDp = com.monthbird.app.ui.theme.uiScreenWidthDp()
    val compact = widthDp < 600

    /**
     * Narrow enough that the clock and the controls cannot share a line.
     *
     * On the LX04 (800x480 at 240 dpi = 533x320 dp) portrait is 320 dp across:
     * four mode labels plus two icons take the whole width. The clock Column
     * held `weight(1f)`, was measured to zero, and Compose drew nothing at all —
     * so the wall showed a mode switch and no time. Two rows instead of one.
     */
    val stacked = widthDp < 420

    /**
     * A panel too short to spend two text lines on the clock.
     *
     * On 480 px of height the status bar was 100 px — 21% of the panel for the
     * date and time — before the month title and the weekday strip took their
     * share, which left the calendar itself with 56% of the screen. Below 420 dp
     * tall the date moves beside the clock instead of above it.
     */
    val short = com.monthbird.app.ui.theme.uiScreenHeightDp() < 420

    // Navigation lives in the bar rather than in a row of its own.
    //
    // The month header used to be a second row: "‹ 十二月 2026 › 今天". On the
    // LX04 that row plus the mode-switch row was 130 px of a 480 px screen for
    // two lines that both said where you are. With the modes behind a dropdown
    // and the arrows here, the wall spends one row where it used to spend two,
    // and the calendar gets the rest.
    val weekStart = remember(selected, prefs.firstDayOfWeek) {
        selected.minusDays(
            ((selected.dayOfWeek.value - prefs.firstDayOfWeek.value) % 7L + 7) % 7L
        )
    }
    val title = when (viewMode) {
        ViewMode.MONTH -> month.atDay(1).format(
            java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())
        )
        else -> {
            val end = weekStart.plusDays(6)
            "${weekStart.monthValue}/${weekStart.dayOfMonth} – ${end.monthValue}/${end.dayOfMonth}"
        }
    }
    // 年视图 (2026-12-06) has its own switcher bar, like the month: the status
    // bar keeps only the clock, and the arrows stay week-only.
    val switcherInContent = viewMode == ViewMode.MONTH || viewMode == ViewMode.YEAR
    val onPrev = { if (switcherInContent) vm.prevMonth() else vm.prevWeek() }
    val onNext = { if (switcherInContent) vm.nextMonth() else vm.nextWeek() }

    // Immersive (产品决定 2026-12-06): the bar is a translucent glass layer
    // the calendar scrolls behind, not a solid strip pushing content down.
    Box(modifier.fillMaxWidth()) {
    Column(
        Modifier.fillMaxWidth()
            // BARS_SPEC §1: fixed 72 design px, never content-driven; the
            // four fontScale tiers only scale the glyphs inside (DESIGN_BASE
            // LINE §3: no reflow). Compact/stacked keeps its own two-row flow.
            .height(designPx(72))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)),
        verticalArrangement = Arrangement.Center,
    ) {
        if (stacked) {
            // Row one: the clock alone, with the whole width. The date and the
            // time are what a wall calendar is for; they get the space first
            // and the controls take what is left.
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = Spacing.xl, end = Spacing.s, top = Spacing.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ClockBlock(now = now, prefs = prefs, compact = compact, fontScale = fontScale)
                Spacer(Modifier.weight(1f))
                if (!compact) ConnectivityBadge()
                CurrentUserChip(vm)
                ActionSlots(actions, actionEntries, onRunAction, onEditActions)
            SettingsButton(onOpenSettings)
            }
            Row(
                Modifier.fillMaxWidth().padding(start = Spacing.s, end = Spacing.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (viewMode != ViewMode.TABLE && viewMode != ViewMode.CHECKLIST &&
                    // DESIGN §9.2: the month switcher moved into the content
                    // area; the status band no longer repeats it. The year's
                    // own switcher bar likewise (2026-12-06).
                    viewMode != ViewMode.MONTH && viewMode != ViewMode.YEAR
                ) {
                    NavArrow(onPrev, R.string.prev_cd, painterResource(drawable.linear_nav_chevron_left))
                    NavArrow(onNext, R.string.next_cd, painterResource(drawable.linear_nav_chevron_right))
                }
            }
            Hairline()
            return
        }

        // Three sections (产品决定 2026-12-06): clock + mode controls in the
        // left half, the island dead-centre on the screen, status + quick
        // slots in the right half. Equal weights around the island keep the
        // capsule on the screen's centre line without any overlap.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(
                    start = Spacing.xl,
                    end = Spacing.s,
                    // A short panel cannot pay 8 dp above and below for one row
                    // of chrome. The bar is 100 px of a 480 px screen; halving
                    // that padding buys 40 px back for the calendar.
                    top = Spacing.xs,
                    bottom = Spacing.xs,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left half: clock at the far left, the view controls packed
            // against the centre line (the island sits right of them).
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ClockBlock(
                    now = now, prefs = prefs, compact = compact,
                    fontScale = fontScale, inline = short,
                )
                // No view switcher here (产品决定 2026-12-06): views are
                // independent pages opened from the app list; the bar only
                // pages the view it is showing.
                Spacer(Modifier.weight(1f))

                // A table has no dates: paging a week or a month makes no
                // sense on content the household typed in. The month's
                // pager moved into the content switcher bar (DESIGN §6/§9.2),
                // so MONTH shows neither arrows nor title here.
                val dateMode = viewMode != ViewMode.TABLE && viewMode != ViewMode.CHECKLIST &&
                    viewMode != ViewMode.MONTH && viewMode != ViewMode.YEAR
                if (dateMode) {
                    NavArrow(onPrev, R.string.prev_cd, painterResource(drawable.linear_nav_chevron_left))
                }
                if (dateMode) {
                    Text(
                        title,
                        style = if (compact) MaterialTheme.typography.titleSmall
                        else MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.widthIn(min = if (compact) 84.dp else 132.dp),
                    )
                }
                if (dateMode) {
                    NavArrow(onNext, R.string.next_cd, painterResource(drawable.linear_nav_chevron_right))
                }
            }

            // Centre: the island, exactly on the screen's centre line.
            DynamicIsland(
                now = now,
                temp = currentWeather?.temperature,
                compact = compact,
                message = islandMessage,
            )

            // Right half: sync/weather state, connectivity, quick-control
            // slots, settings — all end-aligned.
            Row(
                Modifier.weight(1f),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Fixed slot: without a city the bar must not collapse and
                // pull the mode switch and icons sideways.
                if (!compact) {
                    Box(Modifier.widthIn(min = 96.dp), contentAlignment = Alignment.CenterStart) {
                        if (refreshing) {
                            // First load and manual refreshes both land here;
                            // the grid keeps its previous content while this
                            // shows.
                            Text(
                                stringResource(R.string.sync_in_progress),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            WeatherText(
                                prefs = prefs,
                                weather = currentWeather,
                                fontSize = (AppType.DISPLAY * fontScale).sp,
                            )
                        }
                    }
                }
                if (!compact) {
                    Spacer(Modifier.width(Spacing.s))
                    ConnectivityBadge()
                }
                // The settings baseline starts at finger-down, not onClick:
                // the press part of the gesture is time the user feels too.
                ActionSlots(actions, actionEntries, onRunAction, onEditActions)
                SettingsButton(onOpenSettings)
            }
        }
        Hairline()
    }

}
}

/**
 * The island capsule: a floating pill in the bar's middle. Reminders, sync
 * states and voice presentation will present through it (产品决定 2026-12-06).
 */
@Composable
private fun DynamicIsland(
    now: LocalDateTime,
    temp: Int?,
    compact: Boolean,
    modifier: Modifier = Modifier,
    /** An action's name: the island enlarges and detaches below the bar. */
    message: String? = null,
) {
    val time = remember(now) {
        now.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
    }
    // Detached state (产品决定 2026-12-06): the capsule drops below the bar,
    // grows, and names what just ran; time + weather wait underneath.
    androidx.compose.material3.Surface(
        color = if (message != null) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (message != null) MaterialTheme.colorScheme.onPrimary
        else MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(percent = 50),
        // No shadowElevation by design: on the A35 reference panels a shadow
        // is a per-frame cost, and the CLAY layer language is fill + 1dp
        // hairline, not depth (CLAY_SPEC §4.4).
        modifier = modifier
            .padding(top = 2.dp)
            .androidx_offset(message)
            .border(
                1.dp,
                if (message != null) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outline,
                RoundedCornerShape(percent = 50),
            ),
    ) {
        Row(
            Modifier.padding(
                horizontal = if (message != null) 20.dp else 14.dp,
                vertical = if (message != null) 10.dp else 4.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
        ) {
            if (message != null) {
                Text(
                    message,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            } else {
                Text(
                    time,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (!compact) {
                    temp?.let {
                        Text(
                            "%d°".format(it),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.75f),
                        )
                    }
                }
            }
        }
    }
}

/** Drops the capsule below the bar while an action is announced. */
private fun Modifier.androidx_offset(message: String?): Modifier =
    if (message != null) this.offset(y = 30.dp) else this


/** Small muted date over a solid clock, the wall's editorial time block. */
@Composable
private fun ClockBlock(
    now: java.time.LocalDateTime,
    prefs: com.monthbird.app.data.DisplayPrefs,
    compact: Boolean,
    fontScale: Float,
    modifier: Modifier = Modifier,
    /** Date beside the clock rather than above it; for short panels only. */
    inline: Boolean = false,
) {
    if (inline) {
        Row(modifier, verticalAlignment = Alignment.Bottom) {
            Text(
                prefs.timeText(now),
                // tabular figures: `09:59 -> 10:00` must not shift the line
                style = MaterialTheme.typography.headlineSmall
                    .copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold,
                fontSize = (AppType.HEAD * 1.2f * fontScale).sp,
                maxLines = 1,
            )
            Spacer(Modifier.width(Spacing.s))
            Text(
                if (compact) compactDateText(now.toLocalDate()) else dateText(now.toLocalDate()),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        return
    }
    Column(modifier) {
        // The date line moved to the bottom bar's corner slot (产品决定
        // 2026-12-06: 状态栏高度太高，把年月日星期拿掉); the bar keeps time only.
        Text(
            prefs.timeText(now),
            // tabular figures (BARS_SPEC §1) + the design's 200px time zone
            // (12:59 PM / de-DE forms must not squeeze the right half).
            style = MaterialTheme.typography.headlineSmall
                .copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
            // Title role (18-22sp): a 27sp clock competes with the month name
            // instead of leading the bar.
            fontSize = (AppType.HEAD * 1.2f * fontScale).sp,
            maxLines = 1,
            modifier = Modifier.widthIn(min = designPx(200)),
        )
    }
}

/**
 * Month / week / timeline / table, behind one control.
 *
 * Four flat labels took the whole width of a 533 dp panel, which is why the
 * clock had to move to its own row. A single label plus a chevron shows the
 * current mode at a glance and puts the other three one tap away.
 *
 * The menu itself is *not* drawn here. It is a [ModeMenu] rendered by the
 * screen over the calendar, because a menu inside this Row is clipped to the
 * bar's height and a Material `DropdownMenu` costs a second window — measured
 * at 29.95% janky frames on the LX04, the same popup penalty the detail sheet
 * had. This function owns the trigger and the state lives with the caller.
 */
@Composable
private fun ModeDropdown(
    vm: MonthbirdViewModel,
    viewMode: ViewMode,
    open: Boolean,
    onToggle: () -> Unit,
    onAnchor: (androidx.compose.ui.geometry.Offset) -> Unit,
) {
    var origin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val label = when (viewMode) {
        ViewMode.MONTH -> R.string.view_month
        ViewMode.WEEK -> R.string.view_week
        ViewMode.TIMELINE -> R.string.view_timeline
        ViewMode.TABLE -> R.string.view_table
        ViewMode.YEAR -> R.string.view_year
        else -> R.string.view_checklist
    }
    Row(
        Modifier
            .heightIn(min = Touch.minTarget)
            .clip(RoundedCornerShape(Spacing.tagRadius))
            .onGloballyPositioned { origin = it.positionInRoot() }
            .clickable {
                // Press-to-menu, measured like every other interaction so the
                // budget in PERF_TABLE covers the control and not just the mode
                // switch it replaces.
                com.monthbird.app.perf.PerfBaseline.interactionStart("mode-menu")
                onAnchor(origin)
                onToggle()
            }
            .padding(horizontal = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(label),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
        )
        Icon(
            Icons.Filled.ArrowDropDown,
            contentDescription = stringResource(R.string.view_mode_cd),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * The mode menu, drawn in the screen's own window under the trigger.
 *
 * A plain scrim + card instead of a Material popup: see [ModeDropdown]. The
 * scrim is what makes "tap anywhere else to dismiss" work without a second
 * window, and it dims nothing — a wall in a kitchen should not blink darker
 * because someone opened a four-item menu.
 */
@Composable
fun ModeMenu(
    vm: MonthbirdViewModel,
    viewMode: ViewMode,
    anchor: androidx.compose.ui.geometry.Offset = androidx.compose.ui.geometry.Offset.Zero,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
        )
        androidx.compose.material3.Surface(
            shape = RoundedCornerShape(Spacing.controlSmallRadius),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 6.dp,
            modifier = Modifier
                // Under the mode trigger, which sits at the start of the bar's
                // control cluster. 44 dp is the short-panel bar height; the card
                // hangs below it and has the whole calendar to open into.
                // Anchored to the trigger's own position in the window, not a
                // dp guess: the bar's control cluster sits at a different x on
                // a 1920-wide panel than on a 800-wide one.
                .padding(
                    start = with(LocalDensity.current) {
                        anchor.x.coerceAtLeast(0f).toDp()
                    },
                    top = with(LocalDensity.current) {
                        (anchor.y + 40f).coerceAtLeast(0f).toDp()
                    },
                )
                // A fixed width, not widthIn(min): the rows below use
                // fillMaxWidth, and inside a Box that made the card take the
                // whole panel width. Menu items are short labels.
                .width(180.dp),
        ) {
            Column(Modifier.padding(vertical = Spacing.xs)) {
                LaunchedEffect(Unit) {
                    com.monthbird.app.perf.PerfBaseline.interactionEndOnNextFrame("mode-menu")
                }
                listOf(
                    ViewMode.MONTH to R.string.view_month,
                    ViewMode.WEEK to R.string.view_week,
                    ViewMode.TIMELINE to R.string.view_timeline,
                    ViewMode.YEAR to R.string.view_year,
                    ViewMode.TABLE to R.string.view_table,
                    ViewMode.CHECKLIST to R.string.view_checklist,
                ).forEach { (mode, res) ->
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 40.dp)
                            .clickable {
                                onDismiss()
                                if (mode != viewMode) vm.setViewMode(mode)
                            }
                            .padding(horizontal = Spacing.m),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            stringResource(res),
                            fontWeight = if (mode == viewMode) FontWeight.SemiBold
                            else FontWeight.Normal,
                            color = if (mode == viewMode) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

/** A paging chevron: 32 dp box on a short panel, 48 dp otherwise. */
@Composable
private fun NavArrow(
    onClick: () -> Unit,
    description: Int,
    icon: androidx.compose.ui.graphics.painter.Painter,
) {
    val short = com.monthbird.app.ui.theme.uiScreenHeightDp() < 420
    val size = if (short) 32.dp else Touch.minTarget
    Box(
        Modifier.size(size).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = stringResource(description),
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun TodayButton(onClick: () -> Unit) {
    val short = com.monthbird.app.ui.theme.uiScreenHeightDp() < 420
    Text(
        stringResource(R.string.today),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .heightIn(min = if (short) 0.dp else Touch.minTarget)
            .clickable(onClick = onClick)
            .padding(
                horizontal = if (short) Spacing.s else Spacing.m,
                vertical = if (short) Spacing.xs else Spacing.s,
            ),
    )
}

/** The settings entry. Its timing mark starts at finger-down, not onClick. */
@Composable
private fun SettingsButton(onOpenSettings: () -> Unit) {
    Box(
        Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type == PointerEventType.Press) {
                        com.monthbird.app.perf.PerfBaseline.interactionStart("settings")
                    }
                }
            }
        }
    ) {
        IconButton(onClick = onOpenSettings) {
            Icon(
                painterResource(drawable.linear_nav_settings_sliders),
                contentDescription = stringResource(R.string.settings_cd),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Connectivity on the wall's own status bar.
 *
 * A frame has no system UI, so "is the network down or is the calendar
 * stale?" is otherwise unanswerable from the panel. Two rules follow the
 * project's permission policy: no SSID (which would drag in location) and no
 * Bluetooth pairing list (which would drag in a runtime permission). Only the
 * adapter toggle is shown, and only when it is readable.
 *
 * The badge has no tap target on purpose — it is information, not a control,
 * and a dead-looking icon is exactly the "did I tap it?" failure this feature
 * set out to remove.
 */
@Composable
private fun ConnectivityBadge() {
    val context = LocalContext.current
    // Start/stop with the composition that owns the badge, so the callback
    // lives exactly as long as the wall surface is on screen.
    androidx.compose.runtime.DisposableEffect(context) {
        com.monthbird.app.data.Connectivity.start(context)
        onDispose { com.monthbird.app.data.Connectivity.stop(context) }
    }
    val state by com.monthbird.app.data.Connectivity.state.collectAsState()

    Row(verticalAlignment = Alignment.CenterVertically) {
        // One glyph, three states by colour (VISUAL_DIRECTION §6.7): the
        // status never changes shape, only tint.
        Icon(
            painterResource(drawable.linear_status_wifi),
            contentDescription = stringResource(
                if (state.online) R.string.net_online else R.string.net_offline
            ),
            tint = if (state.online) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.error,
            modifier = Modifier.size(20.dp).padding(end = Spacing.xs),
        )
        // Bluetooth is hidden when unreadable rather than shown as "off":
        // a wrong icon is worse than a missing one.
        if (!state.bluetoothUnknown) {
            Icon(
                com.monthbird.app.ui.icons.WallIcons.Bluetooth,
                contentDescription = stringResource(
                    if (state.bluetooth) R.string.bt_on else R.string.bt_off
                ),
                tint = if (state.bluetooth) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.outline,
                modifier = Modifier.size(20.dp).padding(end = Spacing.xs),
            )
        }
    }
}

/**
 * The current user, top-right (FIRST_RUN §3 decision 4). On a shared wall
 * this picks whose name defaults onto new entries and task completions; it
 * is not a login, so the switcher is one tap and lists the household. With
 * no users yet (fresh install, no local admin) the chip is absent — an
 * empty state should not teach people a concept they have not met.
 */
@Composable
private fun CurrentUserChip(vm: MonthbirdViewModel) {
    val users by vm.users.collectAsState()
    val currentId by vm.currentUser.collectAsState()
    if (users.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    val current = users.firstOrNull { it.id == currentId }
    val color = com.monthbird.app.ui.feedColor(current?.colorIndex ?: 0)
    Row(
        Modifier
            .clickable { open = true }
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(10.dp).background(color, androidx.compose.foundation.shape.CircleShape),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            current?.name ?: stringResource(R.string.current_user_none),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
    if (open) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(stringResource(R.string.current_user_switch)) },
            text = {
                Column {
                    users.forEach { user ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    vm.setCurrentUser(user.id)
                                    open = false
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(12.dp).background(
                                    com.monthbird.app.ui.feedColor(user.colorIndex),
                                    androidx.compose.foundation.shape.CircleShape,
                                ),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                user.name,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                            )
                            if (user.id == currentId) {
                                Text(
                                    stringResource(R.string.current_user_is),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { open = false }) {
                    Text(stringResource(R.string.done))
                }
            },
        )
    }
}


/**
 * The status bar's action slots: up to [ShellLogic.ACTION_MAX] fixed
 * positions. A filled slot runs its action on tap; any slot long-presses
 * into the action editor. An unfilled slot is a small bordered plus —
 * the same grammar as the nav bar's empty pinned slots, scaled to the bar.
 */
@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun ActionSlots(
    actions: List<String>,
    actionEntries: List<com.monthbird.app.ui.shell.ResolvedEntry>,
    onRunAction: (com.monthbird.app.ui.shell.ResolvedEntry) -> Unit,
    onEditActions: () -> Unit,
) {
    val byId = remember(actionEntries) {
        actionEntries.associateBy { it.def.id }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        for (i in 0 until com.monthbird.app.ui.shell.ShellLogic.ACTION_MAX) {
            val entry = actions.getOrNull(i)?.takeIf { it.isNotBlank() }?.let { byId[it] }
            if (entry != null) {
                if (entry.iconRes != null) {
                    Icon(
                        painterResource(entry.iconRes),
                        contentDescription = entry.title,
                        tint = Color.Unspecified,
                        modifier = Modifier
                            // Full 40dp: the PNG's baked margins are the hit
                            // padding, an extra inset shrank the glyph to a dot.
                            .size(40.dp)
                            .combinedClickable(
                                onClick = { onRunAction(entry) },
                                onLongClick = onEditActions,
                            ),
                    )
                } else Icon(
                    entry.icon ?: com.monthbird.app.ui.icons.WallIcons.Apps,
                    contentDescription = entry.title,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(40.dp)
                        .combinedClickable(
                            onClick = { onRunAction(entry) },
                            onLongClick = onEditActions,
                        )
                        .padding(8.dp),
                )
            } else {
                Icon(
                    com.monthbird.app.ui.icons.WallIcons.Plus,
                    contentDescription = stringResource(R.string.shell_slot_empty),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                    modifier = Modifier
                        .size(40.dp)
                        .combinedClickable(onClick = onEditActions, onLongClick = onEditActions)
                        .padding(12.dp),
                )
            }
        }
    }
}
