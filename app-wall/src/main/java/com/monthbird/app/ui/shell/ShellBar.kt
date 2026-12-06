package com.monthbird.app.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.monthbird.app.R
import com.monthbird.app.ui.icons.WallIcons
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
@Composable
private fun physicalMinHeightDp(): Float {
    val densityDpi = androidx.compose.ui.platform.LocalContext.current
        .resources.displayMetrics.densityDpi
    // max(48dp, 7mm at this density). 7mm is 7/25.4 inch, which is 44.1dp at
    // the reference 160dpi and scales with the density multiplier from there —
    // on the 240dpi reference panel the floor is 66dp, on a 160dpi one 48dp.
    // (SHELL_NAV §1.1; the dp value is what the bar height setting must clear.)
    val mm7InDp = 7f / 25.4f * 160f
    return maxOf(48f, mm7InDp * densityDpi / 160f)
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
    onPin: (String) -> Unit,
    onUnpin: (String) -> Unit,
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

    val minH = physicalMinHeightDp()
    val barHeight = maxOf(navHeightDp.toFloat(), minH).dp
    val byId = remember(entries) { entries.associateBy { it.def.id } }
    val home = byId["page.calendar"]
    val recentId = ShellLogic.recentSlot(pinned, recents)
    val recent = recentId?.let { byId[it] }
    val emptyLabel = stringResource(R.string.shell_slot_empty)
    val recentEmptyLabel = stringResource(R.string.shell_recent_empty)

    Box(Modifier.fillMaxWidth()) {
        Surface(tonalElevation = 2.dp) {
            // Not an even tiling (产品决定): Home anchors the left edge, the
            // working group sits centred, the user's pinned slots sit right.
            // Empty pinned slots and the recent slot take no space at all in
            // the normal state — empty chrome reads as broken chrome; the
            // editor shows the empties instead.
            Box(Modifier.fillMaxWidth().height(barHeight)) {
                val home = byId["page.calendar"]
                if (home != null) {
                    ShellSlot(
                        icon = WallIcons.Home,
                        label = stringResource(R.string.shell_home),
                        onClick = { onOpen(home) },
                        onLongClick = { onEditModeChange(true) },
                        modifier = Modifier.align(Alignment.CenterStart),
                    )
                }
                // Centre: apps, then (once something has been opened) the
                // recent slot, then the screensaver — the bar's permanent
                // quick action, divided off on both sides.
                Row(
                    Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ShellSlot(
                        icon = WallIcons.Apps,
                        label = stringResource(R.string.shell_apps),
                        onClick = { onPanelOpenChange(true) },
                        onLongClick = { onEditModeChange(true) },
                    )
                    if (recent != null) {
                        VerticalDivider()
                        ShellSlot(
                            icon = recent.icon,
                            label = recent.title,
                            onClick = { onOpen(recent) },
                            onLongClick = { onEditModeChange(true) },
                        )
                    }
                    VerticalDivider()
                    val screensaver = byId[EntryRegistry.ACTION_SCREENSAVER]
                    if (screensaver != null) {
                        ShellSlot(
                            icon = screensaver.icon,
                            label = screensaver.title,
                            onClick = { onOpen(screensaver) },
                            onLongClick = { onEditModeChange(true) },
                        )
                    }
                }
                // Right: the pinned slots, filled ones only.
                Row(
                    Modifier.align(Alignment.CenterEnd),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    pinned.forEach { id ->
                        val entry = byId[id] ?: return@forEach
                        ShellSlot(
                            icon = entry.icon,
                            label = entry.title,
                            onClick = { onOpen(entry) },
                            onLongClick = { onEditModeChange(true) },
                        )
                    }
                }
            }
        }
        notice?.let { msg ->
            Surface(
                color = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                Text(
                    msg,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }

    if (panelOpen) {
        AppListPanel(
            entries = entries,
            recents = recents,
            onOpen = { entry ->
                onPanelOpenChange(false)
                onOpen(entry)
            },
            onDismiss = { onPanelOpenChange(false) },
        )
    }

    if (editMode) {
        PinnedEditPanel(
            entries = entries,
            pinned = pinned,
            recents = recents,
            onPin = { id ->
                // Full is refused where the decision is made — here, holding
                // the localized text — never auto-replaced (§1.3).
                if (id in pinned || pinned.size < ShellLogic.PINNED_MAX) onPin(id)
                else notice = pinFullText
            },
            onUnpin = onUnpin,
            onDone = { onEditModeChange(false) },
        )
    }
}

/**
 * One bar slot. The slot's height is the bar's height, which never drops
 * below the physical floor; long-press anywhere on the bar enters the pinned
 * editor (§1.3 — no separate edit button, three slots don't need one).
 */
@Composable
private fun ShellSlot(
    icon: ImageVector?,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
            .widthIn(min = 56.dp)
            .fillMaxHeight()
            .combinedClickable(
                enabled = enabled,
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(horizontal = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            icon ?: WallIcons.Apps,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(26.dp),
        )
    }
}

/** Hairline between the bar's groups — the divider the eye groups around. */
@Composable
private fun VerticalDivider() {
    Box(
        Modifier
            .width(1.dp)
            .fillMaxHeight(0.5f)
            .background(MaterialTheme.colorScheme.outlineVariant),
    )
}

/**
 * The app-list panel (SHELL_NAV §3): bottom, never fullscreen, left column
 * recents that never scrolls (extras clip — the column never scrolls), a
 * divider, then the right column with the full fixed sort and no dedup.
 * A tap outside closes it; BackHandler takes the edge/back gesture first so
 * returning from the panel never exits the page underneath (§3, written in
 * the doc as the rule that must not regress).
 */
@Composable
private fun AppListPanel(
    entries: List<ResolvedEntry>,
    recents: List<String>,
    onOpen: (ResolvedEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    androidx.activity.compose.BackHandler(onBack = onDismiss)
    val byId = remember(entries) { entries.associateBy { it.def.id } }
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val maxPanel = screenHeight / 2
    Box(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = 0.35f))
            .pointerInput(Unit) { detectTapGestures(onTap = { onDismiss() }) }
    ) {
        Surface(
            tonalElevation = 4.dp,
            shape = MaterialTheme.shapes.large,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .heightIn(max = maxPanel)
                    .padding(vertical = 8.dp)
            ) {
                Text(
                    stringResource(R.string.app_list_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                Row(Modifier.fillMaxWidth().heightIn(max = maxPanel - 60.dp)) {
                    // Left: recents, never scrolls; hidden entirely with no
                    // history, and the divider goes with it (§3).
                    val recentsResolved = recents.mapNotNull { byId[it] }
                    if (recentsResolved.isNotEmpty()) {
                        Column(
                            Modifier.width(110.dp).padding(start = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                stringResource(R.string.app_list_recent),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            recentsResolved.forEach { entry ->
                                EntryRow(entry, onClick = { onOpen(entry) })
                            }
                        }
                        Box(
                            Modifier
                                .width(1.dp)
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.outlineVariant)
                        )
                    }
                    // Right: every entry, registry order, no dedup (§3).
                    Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        entries.forEach { entry ->
                            EntryRow(entry, onClick = { onOpen(entry) })
                        }
                    }
                }
            }
        }
    }
}

/** One entry row in a panel: icon, name, experimental badge or disabled reason. */
@Composable
private fun EntryRow(entry: ResolvedEntry, onClick: () -> Unit) {
    val enabled = entry.def.available
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 44.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        entry.icon?.let {
            Icon(
                it,
                contentDescription = null,
                tint = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
        }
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
 * The pinned-slot editor (§1.3): each pinned slot shows its delete, and the
 * add-list recomputes from the live lists on every recomposition, so an
 * entry just unpinned appears with its plus immediately (§7.4).
 */
@Composable
private fun PinnedEditPanel(
    entries: List<ResolvedEntry>,
    pinned: List<String>,
    recents: List<String>,
    onPin: (String) -> Unit,
    onUnpin: (String) -> Unit,
    onDone: () -> Unit,
) {
    androidx.activity.compose.BackHandler(onBack = onDone)
    val byId = remember(entries) { entries.associateBy { it.def.id } }
    Box(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .pointerInput(Unit) { detectTapGestures(onTap = { onDone() }) }
    ) {
        Surface(
            tonalElevation = 4.dp,
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.shell_edit_title),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        stringResource(R.string.shell_edit_done),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clickable(onClick = onDone)
                            .padding(8.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                // The pinned slots themselves, each with its delete.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (i in 0 until ShellLogic.PINNED_MAX) {
                        val entry = pinned.getOrNull(i)?.let { byId[it] }
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.weight(1f),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (entry != null) {
                                    Text(
                                        entry.title,
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        modifier = Modifier.weight(1f),
                                    )
                                } else {
                                    // An empty slot shows an empty bordered box,
                                    // not a word: the editor is the one place an
                                    // empty slot should be *seen* (产品决定).
                                    Box(
                                        Modifier.weight(1f)
                                            .height(28.dp)
                                            .border(
                                                1.dp,
                                                MaterialTheme.colorScheme.outlineVariant,
                                                MaterialTheme.shapes.small,
                                            ),
                                    )
                                }
                                if (entry != null) {
                                    Icon(
                                        WallIcons.Close,
                                        contentDescription = entry.title,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clickable { onUnpin(entry.def.id) }
                                            .padding(4.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                val pinnable = ShellLogic.pinnable(
                    // The screensaver lives on the bar permanently; it is not
                    // a slot the editor hands out.
                    entries.filterNot { it.def.id == EntryRegistry.ACTION_SCREENSAVER }
                        .map { it.def },
                    pinned, recents,
                )
                Column(
                    Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    pinnable.forEach { def ->
                        val entry = byId[def.id] ?: return@forEach
                        Row(
                            Modifier.fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .clickable { onPin(def.id) }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            entry.icon?.let {
                                Icon(
                                    it, contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.width(10.dp))
                            }
                            Text(
                                entry.title,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                            )
                            Icon(
                                WallIcons.Plus,
                                contentDescription = entry.title,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
