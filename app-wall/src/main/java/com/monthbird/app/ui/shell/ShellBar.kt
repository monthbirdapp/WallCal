package com.monthbird.app.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.monthbird.app.ui.theme.Spacing
import com.monthbird.app.ui.theme.designPx
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.monthbird.app.R
import androidx.compose.ui.res.painterResource
import com.monthbird.app.skin.clay.R.drawable
import com.monthbird.app.ui.icons.WallIcons
import com.monthbird.app.ui.theme.LocalFontScale
import kotlinx.coroutines.delay

/**
 * The wall's own navigation bar (SHELL_NAV §1), the app-list panel (§3) and
 * the pinned-slot editor (§1.3).
 *
 * The wall is a kiosk with no system navigation; this bar is the only way
 * around, so it never auto-hides (§1.4) and its *minimum* height is a
 * physical quantity — 7mm of finger — not a dp constant (§1.1): on a dense
 * panel 48dp can be under 3mm tall, and a bar the household cannot press is
 * not navigation.
 */
/**
 * The bar's effective height: the household's choice, never below the
 * physical floor. Public because the wall's Column must reserve exactly this
 * much for the bar's slot while the bar itself is drawn on the top layer
 * (层级 2026-12-06: bars above the overlay, scrim below them).
 */
@Composable
fun shellBarHeight(navHeightDp: Int): Dp {
    // BARS_SPEC §2 / DESIGN_BASELINE: the setting is in DESIGN PX, converted
    // by designPx so every panel gets the design's proportion regardless of
    // density. The 7mm physical floor still wins as the safety net.
    val minH = physicalMinHeightDp()
    return maxOf(designPx(navHeightDp).value, minH).dp
}

/** The standalone mode badge (clay key 的符号化缩小版 + 同色相胶囊). */
private fun badgeRes(homeMode: String, dark: Boolean): Int =
    when (homeMode) {
        "week" -> if (dark) drawable.badge_week_dark else drawable.badge_week
        "timeline" -> if (dark) drawable.badge_timeline_dark else drawable.badge_timeline
        "board" -> if (dark) drawable.badge_board_dark else drawable.badge_board
        else -> if (dark) drawable.badge_month_dark else drawable.badge_month
    }

/** Design-px sizes are dp in configuration space; text needs the density. */
@Composable
private fun androidx.compose.ui.unit.Dp.toSp() =
    with(androidx.compose.ui.platform.LocalDensity.current) { this@toSp.toSp() }

@Composable
private fun physicalMinHeightDp(): Float {
    // dp is a PHYSICAL unit: 1dp = 1/160 inch, so 7mm is 44.09dp at every
    // density — the old `mm7InDp * densityDpi / 160f` converted twice and
    // inflated the floor to 66dp on the 240dpi panel (设计抓出, 2026-12-07).
    // 48dp itself is 7.62mm, already above the 7mm floor: constant 48.
    return 48f
}

@Composable
fun ShellBar(
    entries: List<ResolvedEntry>,
    recents: List<String>,
    pinned: List<String>,
    navHeightDp: Int,
    // Hoisted: the shell's edge-back must close the panel before it navigates
    // (§3 — "opening the app list must not push the calendar page away").
    panelOpen: Boolean,
    onPanelOpenChange: (Boolean) -> Unit,
    editMode: Boolean,
    onEditModeChange: (Boolean) -> Unit,
    onOpen: (ResolvedEntry) -> Unit,
    // Home is not recorded into recents (产品决定): the recent slot must keep
    // showing what the household last *opened*, and going home is not
    // opening anything.
    onHome: () -> Unit,
    onPin: (String) -> Unit,
    onUnpin: (String) -> Unit,
    // Display-only corner anchor (NAVBAR_CONTENT §7): today's date + weather
    // at the bar's right edge, 176x40. Not a button, never recorded; a
    // missing reading renders `--` and keeps the block.
    navInfoDate: String? = null,
    navInfoTemp: String? = null,
    // 2026-12-07 产品补充: the anchor now OPENS the weather page (was
    // display-only in §7); still never recorded into recents.
    onOpenWeather: () -> Unit = {},
    // §15.4 (v1.9): long-press the control 400ms opens its config panel
    // (rendered by ShellPanels — a bar-anchored panel, not a dialog).
    nextUpEdit: Boolean = false,
    onNextUpEditChange: (Boolean) -> Unit = {},
    // Window x of the control's LEFT edge, so the panel's left rail aligns
    // with it (§15.4: panel left = control left, clamped to 1896).
    onNextUpAnchor: (Int) -> Unit = {},
    // Weather glyph character (v1.6 §7): an icon, so it scales with
    // sqrt(fontScale), not the text rule.
    navInfoGlyph: String? = null,
    // NAVBAR_CONTENT §14 (v1.8): the nextup control — a parameterized
    // component in the right blank zone, right edge 1696 (weather left −24),
    // max 512 wide, single line, MIDDLE-truncated, never a marquee. Null =
    // nothing renders; 留白 is the strongest "没事".
    nextUp: com.monthbird.app.ui.MonthbirdViewModel.NextUp? = null,
    // The centre group's slot gap in design px (NAVBAR_CONTENT §3.2).
    gap: Int = 20,
    // Which movable cell (0-3) AppList sits in (v1.6 §2.2: draggable,
    // never deletable).
    applistSlot: Int = 0,
    // Edit-mode drag among the four movable cells: swap (§5). Cell 0 is
    // AppList, cells 1-3 are the pinned positions.
    onSwapCell: (Int, Int) -> Unit = { _, _ -> },
    // Home's fixed view (产品决定 2026-12-06), drawn as a small badge on the
    // home icon's bottom-right corner.
    homeMode: String = "month",
    onHomeModeEdit: () -> Unit = {},
    // DESIGN §7: the home slot wears the active pill (primaryContainer,
    // radius 16) while the wall is showing home.
    atHome: Boolean = false,
    // The wall draws the bar on the top layer as a Box sibling, anchored
    // BottomCenter; the layout slot inside the Column is just a Spacer.
    modifier: Modifier = Modifier,
) {
    // BAR_HEIGHT_MODES §2.1: element bases indexed by the nav tier.
    val tier = com.monthbird.app.hub.settings.BarTiers
        .nearestIndex(navHeightDp, com.monthbird.app.hub.settings.BarTiers.NAV)
    // §2.3: icons ride the SQUARE ROOT of the font tier (linear would push
    // Home past the bar at fontScale 1.30); text rides it linearly.
    val barIconScale = kotlin.math.sqrt(LocalFontScale.current)
    val barHeight = shellBarHeight(navHeightDp)
    val isNight = (LocalConfiguration.current.uiMode and
        android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES
    val byId = remember(entries) { entries.associateBy { it.def.id } }
    val home = byId["page.calendar"]
    val recentId = ShellLogic.recentSlot(
        pinned = pinned,
        recents = recents,
    )
    // Actions live on the status bar now (产品决定 2026-12-06): the recent
    // slot skips them so the nav bar stays page-only.
    val recent = recentId?.let { byId[it] }
        ?.takeIf { it.def.kind != com.monthbird.app.ui.shell.EntryKind.ACTION }
    val emptyLabel = stringResource(R.string.shell_slot_empty)
    val recentEmptyLabel = stringResource(R.string.shell_recent_empty)

    Box(modifier.fillMaxWidth()) {
        Surface(
            // DESIGN §7 参数（布局不按设计坐标重排）: bar ground =
            // surfaceContainer with a 1px divider on the top edge.
            color = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 0.dp,
            // Edit mode lives *in the bar itself* (产品决定 2026-12-06): the
            // × badges on the pinned slots carry the state — no bar ring
            // (the extra border read as a stray outline, 产品反馈 2026-12-06).
        ) {
        Box(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().height(1.dp)
                // outlineVariant is near-invisible on the cream ground (same
                // rule as the group dividers below).
                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)),
        )
        // Not an even tiling (产品决定): Home anchors the left edge,
        // everything else sits centred as one group.
        Box(
                Modifier.fillMaxWidth().height(barHeight)
                    // The scrim stops at the bar's top edge (层级), so a tap
                    // on bare bar with the panel open would otherwise fall
                    // through and leave the panel stuck open. The bar itself
                    // closes it; slot clicks still take their own taps.
                    .pointerInput(panelOpen) {
                        if (panelOpen) {
                            detectTapGestures(onTap = { onPanelOpenChange(false) })
                        }
                    },
            ) {
                // Home is the bar's anchor button, not a registry entry: it
                // never appears in the app list and is never recorded. The
                // glyph is bigger than the other slots and carries the fixed
                // home view as a small badge at its bottom-right (产品决定
                // 2026-12-06), so the household can see what Home opens.
                Column(
                    Modifier
                        // NAVBAR_CONTENT §3.4: Home's capsule left edge sits
                        // at design x=24, so the slot box itself is inset.
                        .padding(start = designPx(24))
                        // BARS_SPEC §2 (设计回执 2026-12-07): the 76x62 active
                        // capsule overflows the 64 press box on purpose — the
                        // SLOT must reserve 76 or the capsule hits neighbours.
                        .widthIn(min = designPx(com.monthbird.app.hub.settings.BarTiers.PILL_W[tier]))
                        .fillMaxHeight()
                        .padding(horizontal = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    // Same press language as ShellSlot: the ripple hugs the
                    // glyph in a 48dp rounded square, never floods the slot
                    // column or touches the bar's edges (产品决定 2026-12-06).
                    // Three LAYERS, found on device (反馈 2026-12-07): the
                    // pill and the corner badge used to live INSIDE the
                    // clipped press box and lost their overhang. The clip
                    // exists only to bound the ripple — chrome layers sit
                    // outside it, same grammar as PinnedSlot's × badge.
                    Box(
                        Modifier.size(
                            designPx(com.monthbird.app.hub.settings.BarTiers.HOME_PRESS[tier]),
                        ),
                        contentAlignment = Alignment.Center,
                    ) {
                        // Layer 1 (unclipped chrome, behind): the active
                        // capsule 76x62 r18 — overflows the press box by
                        // design (BARS_SPEC §2).
                        if (atHome) {
                            Box(
                                Modifier
                                    .size(
                                        width = designPx(com.monthbird.app.hub.settings.BarTiers.PILL_W[tier]),
                                        height = designPx(com.monthbird.app.hub.settings.BarTiers.PILL_H[tier]),
                                    )
                                    .background(
                                        MaterialTheme.colorScheme.primaryContainer,
                                        RoundedCornerShape(designPx(com.monthbird.app.hub.settings.BarTiers.pillRadius(tier))),
                                    ),
                            )
                        }
                        // Layer 2 (clipped): the ripple + the clay art.
                        Box(
                            Modifier
                                .size(designPx(com.monthbird.app.hub.settings.BarTiers.HOME_PRESS[tier]))
                                .clip(MaterialTheme.shapes.small)
                                .combinedClickable(
                                    // Going home is also "tapping elsewhere":
                                    // an open panel must not survive it.
                                    onClick = {
                                        if (!editMode) {
                                            if (panelOpen) onPanelOpenChange(false)
                                            onHome()
                                        }
                                    },
                                    // Long-press edits the HOME MODE (产品
                                    // 决定 2026-12-06).
                                    onLongClick = onHomeModeEdit,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painterResource(drawable.entry_home),
                                contentDescription = stringResource(R.string.shell_home),
                                tint = Color.Unspecified,
                                modifier = Modifier.size(
                                    designPx(
                                        com.monthbird.app.hub.settings.BarTiers.HOME_ICON[tier] * barIconScale,
                                    ),
                                ),
                            )
                        }
                        // Layer 3 (unclipped chrome, in front): the mode
                        // badge — the clay key 缩小版, straddling the art's
                        // bottom-end corner. Badge 18 常态 / 22 编辑态.
                        Icon(
                            painterResource(badgeRes(homeMode, isNight)),
                            contentDescription = null,
                            tint = Color.Unspecified,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .offset(x = 3.dp, y = 2.dp)
                                .size(designPx((if (editMode) com.monthbird.app.hub.settings.BarTiers.BADGE_EDIT else com.monthbird.app.hub.settings.BarTiers.BADGE)[tier])),
                        )
                    }
                }
                // Centre: apps, then (once something has been opened) the
                // recent slot, then the screensaver, then the household's
                // pinned slots. The slots keep their positions: an unfilled
                // one shows a grey bordered plus — in the normal state too
                // (产品决定), so the household can see there is room.
                // NAVBAR_CONTENT §7 (v1.6): the weather-time anchor,
                // display-only at the right edge — bar inset 24, so the block
                // spans 1720..1896. Per-tier 152/176/208. Missing data keeps
                // the block (温度 `--`) — the anchor must not collapse and
                // drag the centre group sideways. No interaction at all.
                Row(
                    Modifier.align(Alignment.CenterEnd),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // §14 (v1.8): the control first, then 24, then the
                    // weather anchor — the control's right edge lands on
                    // 1696 by construction. urgency tiers: quiet by default,
                    // primary only inside 15 minutes / ongoing.
                    if (nextUp != null) {
                        // §15.4: long-press 400ms (same档 as the bar slots'
                        // drag arm) opens the config panel. The press also
                        // reports the control's window rect so the panel can
                        // grow UP from the bar with its left rail aligned.
                        Box(
                            Modifier
                                .onGloballyPositioned { onNextUpAnchor(it.positionInWindow().x.toInt()) }
                                .pointerInput(Unit) {
                                    detectTapGestures(onLongPress = { onNextUpEditChange(true) })
                                },
                        ) {
                            NextUpControl(nextUp)
                        }
                        Spacer(Modifier.width(designPx(24)))
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        shape = RoundedCornerShape(designPx(12)),
                        // 2026-12-07: tap opens the weather page. press
                        // feedback per the interaction rule (every target
                        // responds visibly).
                        onClick = onOpenWeather,
                    ) { 
                        Row(
                            Modifier
                                .width(designPx(com.monthbird.app.hub.settings.BarTiers.NAV_INFO_W[tier]))
                                .height(designPx(com.monthbird.app.hub.settings.BarTiers.NAV_INFO_H[tier]))
                                .padding(horizontal = designPx(12)),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                navInfoDate ?: "--",
                                fontSize = designPx(15 * LocalFontScale.current).toSp(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // §7 v1.6: the glyph is an ICON — it rides
                                // sqrt(fontScale) like every other glyph, not
                                // the linear text rule, or it would outgrow
                                // its own block at fontScale 1.30.
                                if (navInfoGlyph != null) {
                                    Text(
                                        navInfoGlyph,
                                        fontSize = designPx(20 * barIconScale).toSp(),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    navInfoTemp ?: "--",
                                    fontSize = designPx(17 * LocalFontScale.current).toSp(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(designPx(24)))
                }
                // NAVBAR_CONTENT v1.5 (落地 2026-12-07): five rigid typed
                // slots — 位1 recent (locked), 位2 applist, 位3-5 page pins —
                // separated by the nav_gap setting, NOT by slot padding, so
                // the gap the household sets is the gap the eye sees.
                var dragIndex by remember { mutableStateOf(-1) }
                var dragPos by remember {
                    mutableStateOf(androidx.compose.ui.geometry.Offset.Zero)
                }
                val slotCenters = remember {
                    mutableStateMapOf<Int, androidx.compose.ui.geometry.Offset>()
                }
                val dragging = dragIndex >= 0
                val dropRange = designPx(96).value * 2
                Row(
                    Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 位1: the recent slot. LOCKED (产品决定 2026-12-07):
                    // never draggable, never removable — the divider to its
                    // right is the bar's one semantic separator (§3.3),
                    // drawn only while it has an occupant.
                    if (recent != null) {
                        ShellSlot(
                            tier = tier,
                            icon = recentEntryPainter(recent),
                            untinted = recent.iconRes != null,
                            label = recent.title,
                            enabled = !editMode && !dragging,
                            onClick = { onOpen(recent) },
                            onLongClick = { onEditModeChange(true) },
                        )
                        Box(
                            Modifier
                                .padding(horizontal = designPx(gap / 2f))
                                .width(1.dp)
                                .height(designPx(32))
                                .background(
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                        .copy(alpha = 0.35f),
                                ),
                        )
                    }
                    val drop: () -> Unit = {
                        // Swap with the nearest movable-cell centre under the
                        // finger; nothing in range means an inertial flick,
                        // so everything stays.
                        var best = -1
                        var bestD = Float.MAX_VALUE
                        slotCenters.forEach { (j, c) ->
                            val d = (dragPos - c).getDistance()
                            if (d < bestD) { bestD = d; best = j }
                        }
                        if (best >= 0 && best != dragIndex && bestD <= dropRange) {
                            onSwapCell(dragIndex, best)
                        }
                        dragIndex = -1
                    }
                    // 位2-5: the four MOVABLE cells. Cell 0 is AppList —
                    // draggable (产品 2026-12-07 原话: 只能长按调整位置不能
                    // 删除), never a picker target, no × badge. Cells 1-3 are
                    // the page pins; types never mix (§2.2), so the picker
                    // lists PAGE entries only and actions stay on the status
                    // bar (SHELL_NAV §8.19).
                    for (cell in 0 until ShellLogic.PINNED_MAX + 1) {
                        Spacer(Modifier.width(designPx(gap)))
                        val isApplist = cell == applistSlot
                        val pinIndex = cell - if (applistSlot < cell) 1 else 0
                        val entry = if (isApplist) null else pinned.getOrNull(pinIndex)?.let { byId[it] }
                        if (isApplist) {
                            ShellSlot(
                                tier = tier,
                                icon = painterResource(drawable.entry_applist),
                                untinted = true,
                                label = stringResource(R.string.shell_apps),
                                editMode = editMode,
                                enabled = !editMode && !dragging,
                                // Toggle: the bar sits above the scrim (层级),
                                // so a second tap lands here and must close the
                                // panel. Disabled in edit mode: the picker is
                                // already the app list — no second panel.
                                onClick = { onPanelOpenChange(!panelOpen) },
                                onLongClick = { onEditModeChange(true) },
                                dragging = dragIndex == cell,
                                dropTarget = dragging && dragIndex != cell,
                                onPositioned = { slotCenters[cell] = it },
                                onDragStart = { dragIndex = cell },
                                onDrag = { dragPos = it },
                                onDragEnd = drop,
                            )
                        } else if (entry != null) {
                            PinnedSlot(
                                tier = tier,
                                entry = entry,
                                editMode = editMode,
                                dragging = dragIndex == cell,
                                dropTarget = dragging && dragIndex != cell,
                                onPositioned = { slotCenters[cell] = it },
                                onDragStart = { dragIndex = cell },
                                onDrag = { dragPos = it },
                                onDragEnd = drop,
                                onOpen = { onOpen(entry) },
                                onUnpin = { onUnpin(entry.def.id) },
                                onLongClick = { onEditModeChange(true) },
                            )
                        } else if (editMode) {
                            // §4.1 (用户选 1): an empty slot occupies its S
                            // width but renders NOTHING in the normal state —
                            // a wall panel must not hang a permanent to-do
                            // hint. Edit mode draws the outlined frame + plus;
                            // it is a drop target, never a drag source.
                            EmptySlotBox(
                                tier = tier,
                                dropTarget = dragging && dragIndex != cell,
                                onPositioned = { slotCenters[cell] = it },
                            )
                        } else {
                            Spacer(
                                Modifier.width(
                                    designPx(com.monthbird.app.hub.settings.BarTiers.SLOT_W[tier]),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

}

/**
 * The shell's overlays. Composed OUTSIDE the wall's Column, in a full-screen
 * Box in the wall wrapper: an overlay that is a Column child inflates its
 * host and *pushes the bar across the screen* (found on device — the panel
 * shoving the nav bar to the top). Here the overlay measures to the screen,
 * the bar keeps its slot at the bottom, and the card sits on the bar.
 */
@Composable
fun ShellPanels(
    entries: List<ResolvedEntry>,
    recents: List<String>,
    pinned: List<String>,
    navHeightDp: Int,
    statusInset: Dp,
    panelOpen: Boolean,
    onPanelOpenChange: (Boolean) -> Unit,
    editMode: Boolean,
    onEditModeChange: (Boolean) -> Unit,
    onOpen: (ResolvedEntry) -> Unit,
    onPin: (String) -> Unit,
    onUnpin: (String) -> Unit,
    // Status-bar action-slot editor (产品决定 2026-12-06: immediate triggers
    // live on the status bar, whose slots edit with the same language).
    actionEdit: Boolean = false,
    onActionEditChange: (Boolean) -> Unit = {},
    actions: List<String> = emptyList(),
    onActionAdd: (String) -> Unit = {},
    // Home-mode overlay (产品决定 2026-12-06): long-press Home, pick a view,
    // Home switches immediately.
    homeModeEdit: Boolean = false,
    onHomeModeEditChange: (Boolean) -> Unit = {},
    homeMode: String = "month",
    onHomeModeSelect: (String) -> Unit = {},
    // STATUSBAR_CONTENT §2.4: the user panel, hanging from the status bar's
    // bottom edge, left-aligned with the avatar. MODULE_SYSTEM: no dialogs —
    // same scrim + anchored Surface grammar as the Home panel, mirrored.
    userEdit: Boolean = false,
    onUserEditChange: (Boolean) -> Unit = {},
    users: List<com.monthbird.app.hub.model.UserNode> = emptyList(),
    currentUserId: String = "",
    onSelectUser: (String) -> Unit = {},
    // §15.4 (v1.9): the nextup control's config panel.
    nextUpEdit: Boolean = false,
    onNextUpEditChange: (Boolean) -> Unit = {},
    nextUpAnchorX: Int = 0,
    nextUpChoices: List<com.monthbird.app.hub.model.LocalEvents.Countdown> = emptyList(),
    nextUpSource: String = "event",
    nextUpItem: String = "",
    onPickSource: (String) -> Unit = {},
    onPickItem: (String) -> Unit = {},
) {
    // Refusals are a sentence over the bar for a moment, not a dialog: the
    // fix ("remove one first") is obvious and the wall must not nag.
    var notice by remember { mutableStateOf<String?>(null) }
    val pinFullText = stringResource(R.string.shell_pin_full)
    LaunchedEffect(notice) {
        if (notice != null) {
            delay(2_500)
            notice = null
        }
    }
    val barHeight = shellBarHeight(navHeightDp)
    val isNight = (LocalConfiguration.current.uiMode and
        android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES

    if (panelOpen) {
        AppListPanel(
            // Immediate-trigger actions are not offered here (产品决定
            // 2026-12-06): they live on the status bar's action slots.
            entries = entries.filter { it.def.kind != EntryKind.ACTION },
            recents = recents,
            barHeight = barHeight,
            statusInset = statusInset,
            onOpen = { entry ->
                onPanelOpenChange(false)
                onOpen(entry)
            },
            onDismiss = { onPanelOpenChange(false) },
        )
    }

    if (editMode) {
        // The picker is the app list itself in its edit state: every entry
        // wears a plus, a tap pins it into the next empty slot immediately,
        // and the bar behind stays visible so the fill-in is watchable.
        // Only the pinned slots are excluded from the picker (产品决定
        // 2026-12-06 correction): the recent slot is a *transient* resident —
        // an entry sitting there must still be pinnable, and pinning it is
        // exactly how it earns a permanent seat.
        val onBar = pinned
        AppListPanel(
            entries = entries.filter {
                it.def.kind != EntryKind.ACTION && it.def.id !in onBar
            },
            recents = recents.filterNot { it in onBar },
            barHeight = barHeight,
            statusInset = statusInset,
            editMode = true,
            full = pinned.count { it.isNotBlank() } >= ShellLogic.PINNED_MAX,
            onOpen = { entry ->
                if (entry.def.id in pinned ||
                    pinned.count { it.isNotBlank() } < ShellLogic.PINNED_MAX) {
                    onPin(entry.def.id)
                } else {
                    notice = pinFullText
                }
            },
            onDismiss = { onEditModeChange(false) },
        )
    }

    if (homeModeEdit) {
        androidx.activity.compose.BackHandler(onBack = { onHomeModeEditChange(false) })
        Box(
            Modifier.fillMaxSize()
                .padding(top = statusInset, bottom = barHeight)
                .background(Color.Black.copy(alpha = 0.35f))
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { onHomeModeEditChange(false) })
                },
        ) {
            // Anchored to the bar's top-left (产品决定 2026-12-06): square
            // bottom corners, no side margins — it reads as a sheet slid out
            // from under the nav bar, not a floating dialog.
            Surface(
                tonalElevation = 4.dp,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(
                    topStart = 16.dp, topEnd = 16.dp,
                ),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    // Wrap the content, not the screen: the weight(1f) label
                    // inside would otherwise claim every dp offered.
                    .width(232.dp),
            ) {
                Column(Modifier.padding(vertical = 8.dp)) {
                    // The picker wears the standalone badges, not the big
                    // entry art (产品确认 2026-12-06) — the badge IS the
                    // mode's symbol now.
                    val options = listOf(
                        Triple("month", badgeRes("month", isNight), R.string.entry_month),
                        Triple("week", badgeRes("week", isNight), R.string.entry_week),
                        Triple("timeline", badgeRes("timeline", isNight), R.string.entry_timeline),
                        Triple("board", badgeRes("board", isNight), R.string.entry_board),
                    )
                    // The current selection is highlighted (产品决定): both
                    // glyph and label take the primary colour.
                    options.forEach { (id, icon, label) ->
                        val selected = homeMode == id
                        val tint = if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface
                        Row(
                            Modifier
                                .widthIn(min = 220.dp)
                                .heightIn(min = 52.dp)
                                .combinedClickable(onClick = { onHomeModeSelect(id) })
                                .padding(horizontal = 20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                painterResource(icon),
                                contentDescription = null,
                                tint = Color.Unspecified,
                                modifier = Modifier.size(26.dp),
                            )
                            Text(
                                stringResource(label),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (selected) FontWeight.SemiBold else null,
                                color = tint,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 14.dp),
                            )
                        }
                    }
                }
            }
        }
    }

        if (nextUpEdit) {
        NextUpConfigPanel(
            barHeight = barHeight,
            statusInset = statusInset,
            anchorX = nextUpAnchorX,
            choices = nextUpChoices,
            source = nextUpSource,
            item = nextUpItem,
            onPickSource = onPickSource,
            onPickItem = onPickItem,
            onDismiss = { onNextUpEditChange(false) },
        )
    }

    if (userEdit && users.isNotEmpty()) {
        androidx.activity.compose.BackHandler(onBack = { onUserEditChange(false) })
        Box(
            // The scrim starts BELOW the status bar: the panel grows out of
            // it, so the bar itself stays visible and touchable (层级).
            Modifier.fillMaxSize()
                .padding(top = statusInset)
                .background(Color.Black.copy(alpha = 0.35f))
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { onUserEditChange(false) })
                },
        ) {
            // §2.4: width 240, bottom corners 24, TOP edge square — it reads
            // as a sheet slid down from under the status bar, left-aligned
            // with the avatar at x=20.
            Surface(
                tonalElevation = 4.dp,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(
                    bottomStart = designPx(24), bottomEnd = designPx(24),
                ),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .width(designPx(240)),
            ) {
                Column(Modifier.padding(vertical = designPx(8))) {
                    users.forEach { user ->
                        val selected = user.id == currentUserId
                        val color = com.monthbird.app.ui.theme.avatarColor(
                            user.colorIndex.takeIf { it >= 0 } ?: user.id.hashCode(),
                        )
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = designPx(56))
                                // §2.3: switching only re-points default
                                // authorship — one tap, no confirmation.
                                .combinedClickable(onClick = { onSelectUser(user.id) })
                                .padding(horizontal = designPx(16)),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(designPx(32))
                                    .background(color, androidx.compose.foundation.shape.CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    user.name.firstOrNull()?.toString() ?: "?",
                                    color = androidx.compose.ui.graphics.Color.White,
                                    fontSize = designPx(14).toSp(),
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Text(
                                user.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else null,
                                color = if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f).padding(start = designPx(12)),
                                maxLines = 1,
                            )
                            if (selected) {
                                Text(
                                    "✓",
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (actionEdit) {
        val free = actions.count { it.isNotBlank() } < ShellLogic.ACTION_MAX
        AppListPanel(
            entries = entries.filter { it.def.kind == EntryKind.ACTION },
            recents = emptyList(),
            barHeight = barHeight,
            statusInset = statusInset,
            editMode = true,
            full = !free,
            onOpen = { entry ->
                if (entry.def.id in actions || free) {
                    onActionAdd(entry.def.id)
                }
            },
            onDismiss = { onActionEditChange(false) },
        )
    }

    notice?.let { msg ->
        Surface(
            color = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier
                .fillMaxSize()
                .wrapContentSize(Alignment.BottomCenter),
        ) {
            Text(
                msg,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}


/**
 * One bar slot. The slot's height is the bar's height, which never drops
 * below the physical floor; long-press anywhere on the bar enters the pinned
 * editor (§1.3 — no separate edit button, three slots don't need one).
 */
/** Recent slots show the clay art when the skin package has it. */
@Composable
private fun recentEntryPainter(entry: ResolvedEntry): androidx.compose.ui.graphics.painter.Painter? =
    if (entry.iconRes != null) painterResource(entry.iconRes)
    else entry.icon?.let { androidx.compose.ui.graphics.vector.rememberVectorPainter(it) }

@Composable
private fun ShellSlot(
    tier: Int = 2,
    icon: androidx.compose.ui.graphics.painter.Painter?,
    /** Clay art carries its own colour; the line vectors need the tint. */
    untinted: Boolean = false,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    // v1.6: AppList is draggable among the movable cells (§2.2) — same
    // drag state language as PinnedSlot, defaults keep other call sites flat.
    editMode: Boolean = false,
    dragging: Boolean = false,
    dropTarget: Boolean = false,
    onPositioned: (androidx.compose.ui.geometry.Offset) -> Unit = {},
    onDragStart: () -> Unit = {},
    onDrag: (androidx.compose.ui.geometry.Offset) -> Unit = {},
    onDragEnd: () -> Unit = {},
) {
    // Drag reports LOCAL position; the bar compares drop candidates in root
    // space, so carry the press box's own top-left for the conversion.
    var slotTopLeft by remember {
        mutableStateOf(androidx.compose.ui.geometry.Offset.Zero)
    }
    val tint = if (enabled) MaterialTheme.colorScheme.onSurface
    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
    // One gesture owner for tap AND long-press. Two owners do not work: a
    // clickable *plus* a detectTapGestures modifier split the events — the
    // inner detector holds the down while it classifies tap vs long-press and
    // the outer clickable never saw the up. combinedClickable is the single
    // owner, and its ripple is the visible press feedback (INTERACTION
    // AFFORDANCES: every target shows it was pressed).
    // Icon-only, by decision: the bar is read from across the room, where a
    // 10sp label under a 24dp glyph is noise, and the icon *is* the name.
    // The label stays as the content description for accessibility.
    Column(
        modifier
            .widthIn(min = designPx(com.monthbird.app.hub.settings.BarTiers.SLOT_W[tier]))
            .fillMaxHeight()
            .onGloballyPositioned { coords ->
                onPositioned(
                    coords.positionInRoot() +
                        androidx.compose.ui.geometry.Offset(
                            coords.size.width / 2f, coords.size.height / 2f,
                        ),
                )
            }
            .pointerInput(editMode) {
                if (editMode) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { onDragStart() },
                        onDrag = { change, _ ->
                            change.consume()
                            onDrag(change.position + slotTopLeft)
                        },
                        onDragEnd = { onDragEnd() },
                        onDragCancel = { onDragEnd() },
                    )
                }
            },
        // NAVBAR_CONTENT §3.2: slot-to-slot distance is the group's gap
        // (explicit Spacers in the caller), not per-slot padding — a padding
        // here would double-count against the nav_gap setting.
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        // The press feedback hugs the icon in a rounded square (产品决定
        // 2026-12-06): the ripple must not flood the slot or touch the bar's
        // top/bottom edges. 48dp keeps the hit-target floor while leaving a
        // visible gap inside the bar.
        val barIconScale = kotlin.math.sqrt(LocalFontScale.current)
        // BARS_SPEC §2 + BAR_HEIGHT_MODES §2.1: slot/icon/press are per-tier;
        // the press box never drops below the 48dp floor (§2.2 line 1).
        Box(
            Modifier
                .onGloballyPositioned {
                    slotTopLeft = it.positionInRoot()
                }
                .size(designPx(maxOf(48, com.monthbird.app.hub.settings.BarTiers.SLOT_PRESS[tier])))
                .alpha(if (dragging) 0.4f else 1f)
                .border(
                    width = 1.dp,
                    color = if (dropTarget) MaterialTheme.colorScheme.primary
                    else Color.Transparent,
                    shape = MaterialTheme.shapes.small,
                )
                .clip(MaterialTheme.shapes.small)
                .combinedClickable(
                    enabled = enabled,
                    onClick = onClick,
                    onLongClick = onLongClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon ?: androidx.compose.ui.graphics.vector.rememberVectorPainter(WallIcons.Apps),
                contentDescription = label,
                tint = if (untinted) androidx.compose.ui.graphics.Color.Unspecified else tint,
                // UNIFIED with EntryIcon: clay art bakes ~15% margins into the
                // bitmap, so it renders 1.3x to land at the vector's optical
                // size — without this the recent/applist slots read a notch
                // smaller than the three pinned slots (found on device).
                modifier = Modifier.size(
                    designPx(
                        com.monthbird.app.hub.settings.BarTiers.SLOT_ICON[tier] *
                            barIconScale * if (untinted) 1.3f else 1f,
                    ),
                ),
            )
        }
    }
}

/**
 * A filled pinned slot. In edit mode a delete badge floats at the top-right
 * corner (产品决定); in the normal state the whole slot opens the entry.
 * Long-press anywhere on the bar enters edit mode, so the slot keeps that
 * gesture in both states.
 */
@Composable
private fun PinnedSlot(
    tier: Int = 2,
    entry: ResolvedEntry,
    editMode: Boolean,
    // NAVBAR_CONTENT §5 drag state, owned by the bar: this slot is the
    // dragged one (dimmed) or a valid drop target (primary outline).
    dragging: Boolean = false,
    dropTarget: Boolean = false,
    onPositioned: (androidx.compose.ui.geometry.Offset) -> Unit = {},
    onDragStart: () -> Unit = {},
    onDrag: (androidx.compose.ui.geometry.Offset) -> Unit = {},
    onDragEnd: () -> Unit = {},
    onOpen: () -> Unit,
    onUnpin: () -> Unit,
    onLongClick: () -> Unit,
) {
    // The drag reports LOCAL position; the bar compares drop candidates in
    // root space, so carry the slot's own top-left for the conversion.
    var ownTopLeft by remember {
        mutableStateOf(androidx.compose.ui.geometry.Offset.Zero)
    }
    Box(
        Modifier
            // Fixed, not widthIn(min): a wrap-content Box lets a fillMaxSize
            // child claim the Row's whole remaining width, which pushed the
            // centre group across the screen and over the Home slot (found
            // on device — the bar looked like the sun slot had gone wide).
            .width(designPx(com.monthbird.app.hub.settings.BarTiers.SLOT_W[tier]))
            .fillMaxHeight()
            .onGloballyPositioned { coords ->
                val tl = coords.positionInRoot()
                ownTopLeft = tl
                onPositioned(
                    tl + androidx.compose.ui.geometry.Offset(
                        coords.size.width / 2f, coords.size.height / 2f,
                    ),
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val barIconScale = kotlin.math.sqrt(LocalFontScale.current)
        // Anchor WITHOUT clip: the × chip straddles the icon's corner and
        // must not be cut by the press box's rounded clip (found on device —
        // the badge lost its overhanging half).
        Box(
            Modifier.size(
                designPx(maxOf(48, com.monthbird.app.hub.settings.BarTiers.SLOT_PRESS[tier])),
            )
                // §5 drop hints, visible from the MOMENT a drag starts: a
                // valid target wears the primary outline, the dragged pin
                // dims — no waiting for the drop to find out.
                .alpha(if (dragging) 0.4f else 1f)
                .border(
                    width = 1.dp,
                    color = if (dropTarget) MaterialTheme.colorScheme.primary
                    else Color.Transparent,
                    shape = MaterialTheme.shapes.small,
                )
                .pointerInput(editMode) {
                    if (editMode) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { onDragStart() },
                            onDrag = { change, _ ->
                                change.consume()
                                onDrag(change.position + ownTopLeft)
                            },
                            onDragEnd = { onDragEnd() },
                            onDragCancel = { onDragEnd() },
                        )
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            // Same press language as every other slot: the ripple hugs the
            // glyph in a 48dp rounded square (产品决定 2026-12-06).
            Box(
                Modifier
                    .fillMaxSize()
                    .clip(MaterialTheme.shapes.small)
                    .combinedClickable(
                        // Edit mode owns the slot: a tap there must not
                        // launch the page under the editor (产品决定
                        // 2026-12-06).
                        enabled = !editMode,
                        onClick = onOpen,
                        onLongClick = onLongClick,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                EntryIcon(
                    entry,
                    size = designPx(com.monthbird.app.hub.settings.BarTiers.SLOT_ICON[tier] * barIconScale),
                    tint = MaterialTheme.colorScheme.onSurface,
                    contentDescription = entry.title,
                )
            }
            // Edit mode: the × sits ON the icon's corner, straddling half of
            // it (产品决定 2026-12-06), outside the clipped press box.
            if (editMode) {
                SlotBadge(
                    remove = true,
                    contentDescription = entry.title + " " + "×",
                    modifier = Modifier.align(Alignment.TopEnd),
                    onClick = onUnpin,
                )
            }
        }
    }
}

/**
 * An unfilled pinned slot: a grey bordered box with a plus. Visible in the
 * normal state too (产品决定 2026-12-06) — the household can see there is
 * room — and identical in edit mode, where its meaning is "tap a function
 * in the picker above and it lands here".
 */
@Composable
private fun EmptySlotBox(
    editMode: Boolean = false,
    tier: Int = 2,
    onClick: () -> Unit = {},
    // v1.6 §5: an empty movable cell is a drop TARGET (never a source).
    dropTarget: Boolean = false,
    onPositioned: (androidx.compose.ui.geometry.Offset) -> Unit = {},
) {
    Box(
        // Fixed width for the same reason as PinnedSlot above.
        Modifier.width(designPx(com.monthbird.app.hub.settings.BarTiers.SLOT_W[tier])).fillMaxHeight()
            .onGloballyPositioned { coords ->
                onPositioned(
                    coords.positionInRoot() +
                        androidx.compose.ui.geometry.Offset(
                            coords.size.width / 2f, coords.size.height / 2f,
                        ),
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        // Same press language as the filled slots: a 48dp rounded square
        // that carries the ripple (产品决定 2026-12-06: 空槽的点击效果跟有
        // 图标的槽一致), and the border is a *square* outline (等边，圆角)
        // around the plus — not a rectangle filling the slot height.
        // In edit mode the tap is a no-op (the picker is already up above);
        // in the normal state it opens the picker.
        Box(
            Modifier
                .size(designPx(maxOf(48, com.monthbird.app.hub.settings.BarTiers.SLOT_PRESS[tier])))
                .border(
                    width = 1.dp,
                    color = if (dropTarget) MaterialTheme.colorScheme.primary
                    else Color.Transparent,
                    shape = MaterialTheme.shapes.small,
                )
                .clip(MaterialTheme.shapes.small)
                .combinedClickable(enabled = !editMode, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(36.dp)
                    // Rounded square (产品决定 2026-12-06: 圆角方，不允许
                    // 直角). Same visibility rule as the dividers:
                    // outlineVariant disappears on the cream bar.
                    .border(
                        1.dp,
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                        MaterialTheme.shapes.small,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(drawable.linear_act_add),
                    contentDescription = stringResource(R.string.shell_slot_empty),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * The app-list panel (SHELL_NAV §3, as landed 2026-12-06): not a full-width
 * bottom sheet — a centred card that *sits on top of the nav bar*, its bottom
 * edge touching the bar. Left column is the fixed recent list (always shown,
 * never reordered by anything), the right side is the full registry as a
 * four-column grid, registry order, no dedup. A tap outside closes it;
 * BackHandler takes the edge/back gesture first so returning from the panel
 * never exits the page underneath.
 */
@Composable
private fun AppListPanel(
    entries: List<ResolvedEntry>,
    recents: List<String>,
    barHeight: Dp,
    // The scrim runs between the bars, not over them (层级 2026-12-06).
    statusInset: Dp,
    editMode: Boolean = false,
    full: Boolean = false,
    onOpen: (ResolvedEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    androidx.activity.compose.BackHandler(onBack = onDismiss)
    val byId = remember(entries) { entries.associateBy { it.def.id } }
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val maxPanel = screenHeight / 2
    val isNight = (LocalConfiguration.current.uiMode and
        android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES
    Box(
        Modifier.fillMaxSize()
            .padding(top = statusInset, bottom = barHeight)
            .background(Color.Black.copy(alpha = 0.35f))
            .pointerInput(Unit) { detectTapGestures(onTap = { onDismiss() }) }
    ) {
        Surface(
            tonalElevation = 4.dp,
            shape = MaterialTheme.shapes.large,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = 640.dp)
                .heightIn(max = maxPanel),
        ) {
            Row(Modifier.padding(12.dp)) {
                // Left: the recent column, fixed — always present, never
                // dynamically hidden (产品决定), never scrolled.
                Column(Modifier.width(110.dp)) {
                    Text(
                        stringResource(R.string.app_list_recent),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                    recents.mapNotNull { byId[it] }.forEach { entry ->
                        EntryRow(entry, onClick = { onOpen(entry) }, editMode = editMode)
                    }
                }
                Box(
                    Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
                // Right: the whole registry as a 4-column grid, registry
                // order, no dedup; rows scroll when a tall data set overflows.
                val gridRows = entries.chunked(4)
                Column(
                    Modifier.width(360.dp).heightIn(max = maxPanel - 24.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    gridRows.forEach { rowEntries ->
                        Row {
                            rowEntries.forEach { entry ->
                                EntryCell(
                                    entry,
                                    Modifier.weight(1f),
                                    editMode = editMode,
                                    full = full,
                                    onClick = { onOpen(entry) },
                                )
                            }
                            // Pad the trailing row so cells keep their width.
                            repeat(4 - rowEntries.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** One grid cell: icon over name, whole cell tappable (48dp-class). */
@Composable
private fun EntryCell(
    entry: ResolvedEntry,
    modifier: Modifier,
    editMode: Boolean = false,
    full: Boolean = false,
    onClick: () -> Unit,
) {
    val enabled = entry.def.available && (!editMode || !full)
    Box(modifier) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 72.dp)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            // Grid icons read at wall distance: one notch up from the old
            // 22dp (产品决定 2026-12-06 — appList 里 Icon 可以大一倍).
            Box {
                EntryIcon(
                    entry,
                    size = 44.dp,
                    tint = if (enabled) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                )
                // Edit state: the + pins this entry into the next empty
                // slot; it sits ON the icon's corner, straddling half of it
                // (产品决定 2026-12-06), inside a small chip so a linear
                // glyph stays legible on the clay art.
                if (editMode) {
                    SlotBadge(
                        remove = false,
                        contentDescription = stringResource(R.string.shell_edit_pin_cd),
                        modifier = Modifier.align(Alignment.TopEnd),
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                entry.title,
                style = MaterialTheme.typography.labelSmall,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                maxLines = 1,
            )
            when {
                entry.def.tier == EntryTier.EXPERIMENTAL && enabled -> ExperimentalBadge()
                !enabled && entry.def.reasonRes != null -> Text(
                    stringResource(entry.def.reasonRes),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * The edit badge: a **solid white disc** with a bold + (pin, success green)
 * or × (unpin, error red), parked on an icon's top-end corner straddling
 * half of it (产品决定 2026-12-06). No third colour and no hairline: white
 * disc, one glyph colour. The glyph keeps an edge ring inside the disc
 * about as thick as the glyph's own stroke — it never touches the rim.
 *
 * The glyph is drawn, not an icon asset: the 2dp-stroke linear set reads
 * skinny at this size, and the spec asks for a bold stroke.
 */
@Composable
private fun SlotBadge(
    remove: Boolean,
    contentDescription: String,
    modifier: Modifier = Modifier,
    offsetX: androidx.compose.ui.unit.Dp = 3.dp,
    offsetY: androidx.compose.ui.unit.Dp = (-3).dp,
    onClick: (() -> Unit)? = null,
) {
    // Success green echoes the tasks clay plate (#35C77A family); the error
    // red stays on the theme's error role.
    val glyphColor = if (remove) MaterialTheme.colorScheme.error
    else androidx.compose.ui.graphics.Color(0xFF2FA966)
    Box(
        modifier
            .offset(x = offsetX, y = offsetY)
            .size(20.dp)
            // Pure white solid disc, no hairline (产品决定 2026-12-06).
            .background(androidx.compose.ui.graphics.Color.White, androidx.compose.foundation.shape.CircleShape)
            .semantics { this.contentDescription = contentDescription }
            .then(
                if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
            ),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.Canvas(
            // (20-13)/2 = 3.5dp white rim ≈ the 2.5dp stroke: the glyph
            // never touches the disc's edge.
            Modifier.size(13.dp)
        ) {
            val s = size.width
            val stroke = 2.5.dp.toPx()
            val inset = stroke * 0.9f
            val cap = androidx.compose.ui.graphics.StrokeCap.Round
            if (remove) {
                // 删除画减号，不是 ×（产品决定 2026-12-06）。
                drawLine(glyphColor, androidx.compose.ui.geometry.Offset(inset, s / 2),
                    androidx.compose.ui.geometry.Offset(s - inset, s / 2), stroke, cap)
            } else {
                drawLine(glyphColor, androidx.compose.ui.geometry.Offset(s / 2, inset),
                    androidx.compose.ui.geometry.Offset(s / 2, s - inset), stroke, cap)
                drawLine(glyphColor, androidx.compose.ui.geometry.Offset(inset, s / 2),
                    androidx.compose.ui.geometry.Offset(s - inset, s / 2), stroke, cap)
            }
        }
    }
}

/** One entry row in a panel: icon, name, experimental badge or disabled reason. */
@Composable
private fun EntryRow(entry: ResolvedEntry, editMode: Boolean = false, onClick: () -> Unit) {
    val enabled = entry.def.available
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 44.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EntryIcon(
            entry,
            size = 20.dp,
            tint = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            entry.title,
            style = MaterialTheme.typography.bodyMedium,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
            modifier = Modifier.weight(1f),
            maxLines = 1,
        )
        when {
            entry.def.tier == EntryTier.EXPERIMENTAL && enabled -> ExperimentalBadge()
            !enabled && entry.def.reasonRes != null -> Text(
                stringResource(entry.def.reasonRes),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            )
        }
    }
}

@Composable
private fun ExperimentalBadge() {
    Text(
        stringResource(R.string.entry_badge_experimental),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.tertiary,
        modifier = Modifier
            .background(
                MaterialTheme.colorScheme.tertiary.copy(alpha = 0.12f),
                MaterialTheme.shapes.small,
            )
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/**
 * NAVBAR_CONTENT §14 (v1.7/v1.8): the `nextup` control — one parameterized
 * component in the nav bar's right blank zone, the user binds the source.
 *
 * Layout rule (§14.9): right-aligned, max 512 (480 for birthday) design px,
 * gap 24 to the weather anchor — because it sits LEFT of the anchor in the
 * same Row, its right edge is 1696 by construction. Single line, MIDDLE
 * truncation, never a marquee (§14.3: a marquee is an attention hole and a
 * permanent redraw on the RK3126C). Urgency tiers (§14.4): quiet above 60
 * minutes, onSurface inside the hour, primary + Ø6 dot inside 15 minutes or
 * ongoing. A `birthday` source has no tiers — it never turns orange.
 */
@Composable
private fun NextUpControl(n: com.monthbird.app.ui.MonthbirdViewModel.NextUp) {
    val fontScale = com.monthbird.app.ui.theme.LocalFontScale.current
    val imminent = n.urgency == 2
    val soon = n.urgency >= 1
    val accent = MaterialTheme.colorScheme.primary
    val timeColor = when {
        imminent && n.source == "event" -> accent
        soon && n.source == "event" -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val titleColor = if (imminent && n.source == "event") {
        accent
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Row(
        Modifier
            .widthIn(max = designPx(if (n.source == "birthday") 480f else 512f))
            .heightIn(min = designPx(40f))
            .padding(horizontal = designPx(4)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
    ) {
        // §14.4: the Ø6 primary dot rides the lead only inside 15 minutes.
        if (imminent && n.source == "event") {
            androidx.compose.foundation.layout.Box(
                Modifier
                    .size(designPx(6))
                    .background(accent, androidx.compose.foundation.shape.CircleShape),
            )
            Spacer(Modifier.width(designPx(8)))
        }
        Text(
            "→",
            fontSize = designPx(15 * fontScale).toSp(),
            color = timeColor,
        )
        Spacer(Modifier.width(designPx(8)))
        // Lead text. event: "09:15" / "明天 09:00" / "进行中"; birthday:
        // "还有 N 天" / "就是今天" / "刚刚过去" — no times, there are none.
        val lead = when {
            n.source == "birthday" -> when {
                n.birthdayPast -> stringResource(R.string.nextup_just_passed)
                n.birthdayDays == 0 -> stringResource(R.string.countdown_today)
                else -> pluralStringResource(
                    R.plurals.countdown_days, n.birthdayDays, n.birthdayDays,
                )
            }
            n.ongoing -> stringResource(R.string.nextup_ongoing)
            !n.tomorrow -> "%02d:%02d".format(n.startMinute / 60, n.startMinute % 60)
            else -> stringResource(R.string.nextup_tomorrow) +
                " %02d:%02d".format(n.startMinute / 60, n.startMinute % 60)
        }
        Text(
            lead,
            fontSize = designPx(15 * fontScale).toSp(),
            fontWeight = FontWeight.SemiBold,
            color = timeColor,
        )
        Spacer(Modifier.width(designPx(8)))
        Text(
            n.title,
            fontSize = designPx(15 * fontScale).toSp(),
            fontWeight = FontWeight.Medium,
            color = titleColor,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

/**
 * NAVBAR_CONTENT §15.4/15.5 (v1.9): the nextup control's config panel.
 * Grows UP from the nav bar's top edge (the bar hugs the screen bottom —
 * there is no "down"), width 320, top corners 24 / bottom square, left rail
 * aligned with the control's left edge and clamped so the right edge stays
 * on the glass. Same scrim + anchored-Surface grammar as the Home panel —
 * never a PopupWindow (single-window layer rule). Closes on outside tap,
 * and after 5s without input.
 */
@Composable
private fun NextUpConfigPanel(
    barHeight: Dp,
    statusInset: Dp,
    anchorX: Int,
    choices: List<com.monthbird.app.hub.model.LocalEvents.Countdown>,
    source: String,
    item: String,
    onPickSource: (String) -> Unit,
    onPickItem: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    androidx.activity.compose.BackHandler(onBack = onDismiss)
    // §15.4: 5s of no input closes the panel — a wall panel must not sit
    // open forever over the calendar.
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(5_000)
        onDismiss()
    }
    val fontScale = com.monthbird.app.ui.theme.LocalFontScale.current
    val density = LocalDensity.current
    val screenW = LocalConfiguration.current.screenWidthDp
    val panelW = 320
    val densityF = density.density
    // Anchor: panel left = control left; clamp so the right edge lands at
    // most (screen - 24) design px.
    val leftPx = anchorX.coerceIn(0, ((screenW - 24 - panelW) * densityF).toInt().coerceAtLeast(0))
    Box(
        Modifier.fillMaxSize()
            .padding(top = statusInset, bottom = barHeight)
            .background(Color.Black.copy(alpha = 0.35f))
            .pointerInput(Unit) { detectTapGestures(onTap = { onDismiss() }) },
    ) {
        Surface(
            tonalElevation = 4.dp,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(
                topStart = 24.dp, topEnd = 24.dp,
            ),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .offset(x = with(density) { leftPx.toDp() })
                .width(designPx(panelW)),
        ) {
            Column(Modifier.padding(vertical = designPx(4))) {
                // Header: 44 tall, 13 onSurfaceVariant.
                Box(
                    Modifier.fillMaxWidth().height(designPx(44))
                        .padding(start = designPx(16)),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        stringResource(R.string.nextup_cfg_title),
                        fontSize = designPx(13 * fontScale).toSp(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val sources = listOf(
                    "event" to R.string.nextup_src_event,
                    "birthday" to R.string.nextup_src_birthday,
                    "countdown" to R.string.nextup_src_countdown,
                    "any" to R.string.nextup_src_any,
                )
                sources.forEach { (key, label) ->
                    val selected = key == source
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(designPx(52))
                            .background(
                                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                                else Color.Transparent,
                            )
                            .combinedClickable(onClick = { onPickSource(key) })
                            .padding(horizontal = designPx(16)),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(label),
                            fontSize = designPx(17 * fontScale).toSp(),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (selected) {
                            Text(
                                "\u2713",
                                fontSize = designPx(17 * fontScale).toSp(),
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                // §15.5: the second segment shows ONLY for birthday/countdown.
                if (source == "birthday" || source == "countdown") {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = designPx(4)),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.20f),
                    )
                    if (choices.isEmpty()) {
                        Text(
                            stringResource(R.string.nextup_no_items),
                            fontSize = designPx(13 * fontScale).toSp(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = designPx(16)),
                        )
                    } else {
                        Column(
                            Modifier.heightIn(max = designPx(8 * 52f))
                                .verticalScroll(rememberScrollState()),
                        ) {
                            // "All / everyone" row = empty binding (auto).
                            val allSelected = item.isEmpty()
                            Row(
                                Modifier.fillMaxWidth()
                                    .height(designPx(52))
                                    .background(
                                        if (allSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                                        else Color.Transparent,
                                    )
                                    .combinedClickable(onClick = { onPickItem("") })
                                    .padding(horizontal = designPx(16)),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    stringResource(R.string.nextup_item_all),
                                    fontSize = designPx(17 * fontScale).toSp(),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                                if (allSelected) {
                                    Text(
                                        "\u2713",
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                            choices.forEach { cd ->
                                val selected = cd.id == item
                                Row(
                                    Modifier.fillMaxWidth()
                                        .height(designPx(52))
                                        .background(
                                            if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                                            else Color.Transparent,
                                        )
                                        .combinedClickable(onClick = { onPickItem(cd.id) })
                                        .padding(horizontal = designPx(16)),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        cd.title,
                                        fontSize = designPx(17 * fontScale).toSp(),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        pluralStringResource(R.plurals.countdown_days, cd.days, cd.days),
                                        fontSize = designPx(13 * fontScale).toSp(),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (selected) {
                                        Text(
                                            "\u2713",
                                            fontSize = designPx(15 * fontScale).toSp(),
                                            color = MaterialTheme.colorScheme.primary,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
