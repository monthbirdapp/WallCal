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
import androidx.compose.foundation.layout.wrapContentHeight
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import com.monthbird.app.skin.clay.R.drawable
import com.monthbird.app.hub.lan.ViewMode
import com.monthbird.app.data.WeatherStore
import com.monthbird.app.ui.theme.AppType
import com.monthbird.app.ui.theme.LocalFontScale
import com.monthbird.app.ui.theme.Spacing
import com.monthbird.app.ui.theme.Touch
import com.monthbird.app.ui.theme.designPx
import com.monthbird.app.ui.theme.LocalMotion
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
    // MODULE_SYSTEM: one window, no dialogs — the user panel is a Z-layer
    // overlay composed in the shell's overlay host; the avatar only raises it.
    onEditUser: () -> Unit = {},
    // ASSISTANT_IDENTITY §5/§7: the orb's clicks jump to the assistant page.
    onOpenAssistantSettings: () -> Unit = {},
) {
    val prefs by vm.displayPrefs.collectAsState()
    // BAR_HEIGHT_MODES §1/§2.3: the status bar's own tier (56/72/96) drives
    // every element; text rides fontScale linearly, hit boxes stay ≥48dp.
    val statusTier = com.monthbird.app.hub.settings.BarTiers.nearestIndex(
        vm.statusBarHeight.collectAsState().value,
        com.monthbird.app.hub.settings.BarTiers.STATUS,
    )
    val viewMode = displayMode
    // ASSISTANT_IDENTITY §8 capability chain, in order: entry switch first
    // (no orb at all), then configured (grey bird), then state.
    val orbVisible by vm.assistantEntry.collectAsState()
    val orbConfigured by vm.assistantConfigured.collectAsState()
    val orbAsking by vm.asking.collectAsState()
    // ASSISTANT_VOICE ch.2: the six-segment axis drives the orb's live states
    // (listening ring, thinking drift, speaking ring); the settings-page chat
    // still shows through as thinking while it asks.
    val voiceTurn by vm.voiceTurn.collectAsState()
    val orbState = when {
        !orbConfigured -> OrbState.OFF
        voiceTurn.phase == MonthbirdViewModel.VoicePhase.LISTENING ||
            voiceTurn.phase == MonthbirdViewModel.VoicePhase.ECHO -> OrbState.LISTENING
        voiceTurn.phase == MonthbirdViewModel.VoicePhase.SPEAKING -> OrbState.SPEAKING
        voiceTurn.phase == MonthbirdViewModel.VoicePhase.THINKING ||
            orbAsking -> OrbState.THINKING
        else -> OrbState.STANDBY
    }
    var orbMenuOpen by remember { androidx.compose.runtime.mutableStateOf(false) }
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
    val barHeight = designPx(com.monthbird.app.hub.settings.BarTiers.STATUS[statusTier])
    Box(modifier.fillMaxWidth()) {
    // v1.1 #15/16: the orb lives OUTSIDE the padded row/col — D=H means it
    // fills the bar's full height, and the row's vertical padding squashed
    // it into a 72x57 ellipse. It is overlaid at the §6 baseline x=24;
    // the row's start padding then places the avatar at 24+D+12 = 108
    // (visible) or back at 24 (hidden) — two exclusive layouts.
    // It draws AFTER the Column below: the bar's 72% translucent wash
    // otherwise bleaches the circle into the background (v1.1 review).
    val orbLead = if (orbVisible) designPx(24f) + barHeight + designPx(12f) else designPx(24f)
    Column(
        Modifier.fillMaxWidth()
            // BARS_SPEC §1: fixed 72 design px, never content-driven; the
            // four fontScale tiers only scale the glyphs inside (DESIGN_BASE
            // LINE §3: no reflow). Compact/stacked keeps its own two-row flow.
            .height(barHeight)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)),
        verticalArrangement = Arrangement.Center,
    ) {
        if (stacked) {
            // Row one: the clock alone, with the whole width. The date and the
            // time are what a wall calendar is for; they get the space first
            // and the controls take what is left.
            // STATUSBAR_CONTENT v1.1: avatar | time capsule | action slots.
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = orbLead, end = Spacing.s, top = Spacing.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AvatarChip(vm, onEditUser)
                Spacer(Modifier.weight(1f))
                DynamicIsland(now = now, message = islandMessage)
                Spacer(Modifier.weight(1f))
                ActionSlots(actions, actionEntries, onRunAction, onEditActions)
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
        } else {

        // Three sections (产品决定 2026-12-06): clock + mode controls in the
        // left half, the island dead-centre on the screen, status + quick
        // slots in the right half. Equal weights around the island keep the
        // capsule on the screen's centre line without any overlap.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(
                    start = orbLead,
                    end = Spacing.s,
                    // A short panel cannot pay 8 dp above and below for one row
                    // of chrome. The bar is 100 px of a 480 px screen; halving
                    // that padding buys 40 px back for the calendar.
                    top = designPx(com.monthbird.app.hub.settings.BarTiers.STATUS_PAD_V[statusTier]),
                    bottom = designPx(com.monthbird.app.hub.settings.BarTiers.STATUS_PAD_V[statusTier]),
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left half (STATUSBAR_CONTENT v1.1): the avatar anchor, then
            // status display slots (connectivity) and — until the week view
            // grows its own content-area pager — the week/timeline paging
            // arrows, the one content control still living here.
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // §6: the bird leads (x=24 side) because it acts FOR the
                // person the avatar names; hiding the orb restores the
                // avatar to x=24 — two exclusive layouts, no empty slot.
                // The orb itself is overlaid at the Box level (v1.1 #15).
                AvatarChip(vm, onEditUser)
                if (!compact) {
                    Spacer(Modifier.width(Spacing.s))
                    ConnectivityBadge()
                }
                Spacer(Modifier.weight(1f))

                // A table has no dates: paging a week or a month makes no
                // sense on content the household typed in. The month's
                // pager moved into the content switcher bar (DESIGN §6/§9.2),
                // so MONTH shows neither arrows nor title here.
                // WEEK/TIMELINE grew their own strip B (WEEK_VIEW_DESIGN
                // §2, 周视图合并 2026-12-07) — the bar keeps only the clock
                // for them, same as MONTH/YEAR.
                val dateMode = viewMode != ViewMode.TABLE && viewMode != ViewMode.CHECKLIST &&
                    viewMode != ViewMode.MONTH && viewMode != ViewMode.YEAR &&
                    viewMode != ViewMode.WEEK && viewMode != ViewMode.TIMELINE &&
                        viewMode != ViewMode.DAY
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

            // Centre: the time capsule, exactly on the screen's centre line
            // (STATUSBAR_CONTENT §3: time ONLY — date and weather live in the
            // nav bar's corner anchor now).
            DynamicIsland(now = now, message = islandMessage)

            // Right half: sync/weather state, connectivity, quick-control
            // slots, settings — all end-aligned.
            Row(
                Modifier.weight(1f),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Syncing is a status display (v1.1 §4.1): transient text,
                // read-only, no press feedback.
                if (refreshing) {
                    Text(
                        stringResource(R.string.sync_in_progress),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(Spacing.s))
                }
                // The settings gear is GONE (v1.1, 产品 2026-12-07): settings
                // lives in the app list / pinned slots; the bar's right group
                // is the household's action slots only.
                ActionSlots(actions, actionEntries, onRunAction, onEditActions)
            }
        }
        Hairline()
    }
    }

    if (orbVisible) {
        AssistantOrb(
            state = orbState,
            barHeight = barHeight,
            // ASSISTANT_VOICE §1/§6: click = start a round; any segment's
            // click = cancel (zero delay). Unconfigured keeps the ch.1 path:
            // grey bird goes to settings.
            onClick = {
                if (voiceTurn.phase != MonthbirdViewModel.VoicePhase.IDLE) {
                    vm.cancelVoice()
                } else if (orbConfigured) {
                    vm.startVoiceSession()
                } else {
                    onOpenAssistantSettings()
                }
            },
            onLongPress = { orbMenuOpen = !orbMenuOpen },
            contentDescription = stringResource(R.string.orb_cd),
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset(x = designPx(24)),
        )
    }

    // ASSISTANT_IDENTITY §7: the long-press menu, an anchored panel inside
    // this Box (MODULE_SYSTEM: no popups). Anchored at the orb's bottom-left
    // (24, H + 8); the scrim gap is the tap-out zone.
    if (orbMenuOpen) {
        Box(
            Modifier
                .matchParentSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { orbMenuOpen = false },
        )
        androidx.compose.material3.Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(designPx(12)),
            shadowElevation = designPx(2),
            border = androidx.compose.foundation.BorderStroke(
                1.dp, MaterialTheme.colorScheme.outline,
            ),
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset(x = designPx(24), y = barHeight + designPx(8))
                .width(designPx(200)),
        ) {
            Column {
                // ASSISTANT_INPUT §3 ②: typing is a FUNCTION, the other two
                // rows are settings — so it takes the first row (menu 3 rows).
                OrbMenuRow(stringResource(R.string.orb_menu_type)) {
                    orbMenuOpen = false
                    vm.openInput()
                }
                OrbMenuRow(stringResource(R.string.orb_menu_settings)) {
                    orbMenuOpen = false
                    onOpenAssistantSettings()
                }
                OrbMenuRow(stringResource(R.string.orb_menu_hide)) {
                    orbMenuOpen = false
                    vm.setAssistantEntry(false)
                }
                Text(
                    stringResource(R.string.orb_menu_hint),
                    fontSize = designPx(12 * fontScale).toSp(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(
                        start = designPx(16), end = designPx(16), bottom = designPx(8),
                    ),
                )
            }
        }
    }
}
}

/** One menu line, 48 design px tall (§7). */
@Composable
private fun OrbMenuRow(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .height(designPx(48))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            label,
            fontSize = designPx(16).toSp(),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = designPx(16)),
        )
    }
}

/**
 * The time capsule (STATUSBAR_CONTENT §3): the island's IDLE form is a fixed
 * 160x44 pill, dead centre, showing the time only — tabular figures so the
 * width never breathes on a minute change. An island message grows the
 * container DOWNWARD from the capsule's bottom edge; the width never changes,
 * so neither side's slots ever re-flow. The date/weather moved to the nav
 * bar's corner anchor (产品 2026-12-07).
 */
@Composable
private fun DynamicIsland(
    now: LocalDateTime,
    modifier: Modifier = Modifier,
    /** An action's name: the capsule grows downward and names it. */
    message: String? = null,
) {
    val time = remember(now) {
        now.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
    }
    val fontScale = LocalFontScale.current
    val motion = LocalMotion.current
    val isMessage = message != null
    androidx.compose.material3.Surface(
        color = if (isMessage) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (isMessage) MaterialTheme.colorScheme.onPrimary
        else MaterialTheme.colorScheme.onSurface,
        // r22 = half of 44: the full-round capsule the spec asks for.
        shape = RoundedCornerShape(designPx(22)),
        // No shadowElevation by design: on the A35 reference panels a shadow
        // is a per-frame cost, and the CLAY layer language is fill + 1dp
        // hairline, not depth (CLAY_SPEC §4.4).
        modifier = modifier
            .width(designPx(160))
            .border(
                1.dp,
                if (isMessage) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outline,
                RoundedCornerShape(designPx(22)),
            ),
    ) {
        // The message grows the capsule downward (§3.3); the time row keeps
        // its exact size and position, so nothing sideways ever moves.
        Column(
            Modifier.padding(bottom = if (isMessage) designPx(10) else 0.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                time,
                fontSize = designPx(20 * fontScale).toSp(),
                fontWeight = FontWeight.SemiBold,
                // tabular figures: 09:59 -> 10:00 must not shift a glyph.
                style = MaterialTheme.typography.headlineSmall
                    .copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                modifier = Modifier.height(designPx(44)).wrapContentHeight(),
            )
            androidx.compose.animation.Crossfade(
                targetState = message,
                animationSpec = if (motion.transitionsEnabled)
                    androidx.compose.animation.core.tween(120)
                else androidx.compose.animation.core.snap(),
                label = "island-message",
            ) { msg ->
                if (msg != null) {
                    Text(
                        msg,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        maxLines = 2,
                        modifier = Modifier.padding(horizontal = designPx(12)),
                    )
                }
            }
        }
    }
}

/** Drops the capsule below the bar while an action is announced. */
private fun Modifier.androidx_offset(message: String?): Modifier =
    if (message != null) this.offset(y = 30.dp) else this


/** Design-px Dp -> TextUnit (sp) for glyph sizes driven by designPx math. */
@Composable
private fun Dp.toSp(): TextUnit = with(LocalDensity.current) { this@toSp.toSp() }

/** Paging arrows for the pages that still page from the bar (week etc.). */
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
 * The avatar anchor (STATUSBAR_CONTENT §2, replacing FIRST_RUN §3's name
 * chip): a solid 40px circle in the user's palette color with the name's
 * first character — "哪个人" reads at 2.5m, "谁" reads up close. It is the
 * DEFAULT OPERATOR, not a login: switching only re-points new entries'
 * authorship, so it is one tap with no confirmation. Absent until the
 * household has users (an empty state teaches nothing).
 */
@Composable
private fun AvatarChip(vm: MonthbirdViewModel, onEditUser: () -> Unit = {}) {
    val users by vm.users.collectAsState()
    val currentId by vm.currentUser.collectAsState()
    if (users.isEmpty()) return
    val current = users.firstOrNull { it.id == currentId } ?: users.first()
    val color = com.monthbird.app.ui.theme.avatarColor(
        current.colorIndex.takeIf { it >= 0 }
            ?: current.id.hashCode()
    )
    Box(
        Modifier
            // v1.1 #16: no internal lead pad - the ROW owns the x=24 / x=108
            // baselines now; a pad inside the chip double-counted and pushed
            // the avatar 20px right of both baselines.
            .size(designPx(40))
            .background(color, androidx.compose.foundation.shape.CircleShape)
            .clickable(onClick = onEditUser)
            .semantics { contentDescription = current.name },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            current.name.firstOrNull()?.toString() ?: "?",
            color = androidx.compose.ui.graphics.Color.White,
            fontSize = designPx(18 * LocalFontScale.current).toSp(),
            fontWeight = FontWeight.SemiBold,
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
