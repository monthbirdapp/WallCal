package com.monthbird.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import com.monthbird.app.R
import com.monthbird.app.control.WallDevice
import com.monthbird.app.display.MirrorController
import com.monthbird.app.display.MirrorTier.Tier
import com.monthbird.app.ui.theme.Spacing
import kotlinx.coroutines.launch
import java.time.YearMonth

/**
 * A panel showing another device's calendar.
 *
 * This is a mirror, and it draws with the wall's own views when it can: the
 * occurrence pages come from the hub, and the month grid, the agenda and the
 * board are the same code the wall uses. That is what makes a mirror feel like a
 * wall rather than a remote desktop — the text is crisp at the panel's own
 * resolution and a flip does not wait for a picture.
 *
 * A panel that cannot render falls back to showing the hub's image. The tier is
 * visible in the corner, because "this screen looks slightly soft" and "this
 * screen is on the fallback path" are otherwise indistinguishable, and a
 * household deciding whether a cheap panel is good enough needs to know which.
 *
 * Touches go to the hub as coordinates against the picture the person is looking
 * at. A refused tap means the hub's picture moved; the mirror refetches rather
 * than silently swallowing the touch.
 */
@Composable
fun MirrorScreen(
    hubAddress: String,
    tier: String,
    vm: MonthbirdViewModel,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val widthPx = with(density) { configuration.screenWidthDp.dp.toPx() }.toInt()
    val heightPx = with(density) { configuration.screenHeightDp.dp.toPx() }.toInt()

    // The controller outlives recomposition but not the screen; a mirror with no
    // screen has nothing to show and no reason to hold a connection.
    val scope = rememberCoroutineScope()
    val controller = remember { MirrorController(context, scope) }
    val view by controller.view.collectAsState()

    LaunchedEffect(hubAddress, tier, widthPx, heightPx) {
        if (hubAddress.isBlank()) {
            controller.detach()
            return@LaunchedEffect
        }
        val device = parseHub(hubAddress) ?: return@LaunchedEffect
        controller.attach(
            target = device,
            panelWidthPx = widthPx,
            panelHeightPx = heightPx,
            canRender = tier != "frame",
            month = YearMonth.now(),
        )
    }
    DisposableEffect(Unit) { onDispose { controller.detach() } }

    // The month being shown is the mirror's own navigation state; a flip asks the
    // hub for that page and the loop fetches it if it is outside what is cached.
    val month by vm.month.collectAsState()
    LaunchedEffect(month) { controller.showMonth(month) }

    Box(modifier.fillMaxSize()) {
        when {
            hubAddress.isBlank() -> MirrorMessage(stringResource(R.string.mirror_no_hub))
            view.state == MirrorController.State.REJECTED ->
                MirrorMessage(stringResource(R.string.mirror_rejected))
            view.tier == Tier.FRAME && view.frame != null -> {
                val bitmap = view.frame!!
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(view.sceneGen) {
                            detectTapGestures { offset ->
                                // Scale the touch from the drawn size back into the
                                // frame the hub rendered, which is what the
                                // coordinates mean.
                                val sx = (bitmap.width / size.width.toFloat())
                                val sy = (bitmap.height / size.height.toFloat())
                                scope.launch {
                                    controller.tap(
                                        (offset.x * sx).toInt(),
                                        (offset.y * sy).toInt(),
                                    )
                                }
                            }
                        },
                )
            }
            view.tier == Tier.DATA && view.occurrences.isNotEmpty() -> {
                // The mirror draws with the wall's own board: same widgets, same
                // gestures, same performance characteristics. Taps navigate the
                // mirror's own month locally, which is what makes a flip instant
                // and only the *data* remote.
                val board by vm.homeBoard.collectAsState()
                // The hub's formatting, then this panel's own. A mirror shows the
                // household's calendar but its own clock and week start: two
                // panels in one house can legitimately differ, and neither
                // difference is a change to the calendar.
                val prefs = com.monthbird.app.data.DisplayPrefs.withOverrides(
                    vm.displayPrefs.collectAsState().value,
                    view.overrides,
                )
                com.monthbird.app.ui.HomeBoard(
                    board = board,
                    content = WidgetContent(
                        month = month,
                        selected = vm.selectedDay.collectAsState().value,
                        occurrences = view.occurrences,
                        prefs = prefs,
                        onSelect = vm::select,
                        onPrevMonth = vm::prevMonth,
                        onNextMonth = vm::nextMonth,
                        onOpenDetail = {},
                        weather = null,
                        note = null,
                    ),
                    onFullscreen = { vm.toggleFullscreen(it) },
                    onPageChange = { vm.goToPage(it) },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            view.state == MirrorController.State.CONNECTING ->
                MirrorMessage(stringResource(R.string.mirror_connecting, view.hubName))
            view.state == MirrorController.State.OFFLINE ->
                MirrorMessage(stringResource(R.string.mirror_offline, view.hubName))
            else -> MirrorMessage(stringResource(R.string.mirror_no_data))
        }
        MirrorBadge(view.state, view.tier, Modifier.align(Alignment.BottomEnd))
    }
}

/**
 * The tier and connection state, in the corner.
 *
 * Always visible rather than only on error: a mirror on the fallback path is
 * working as designed, and saying so is what lets a household decide whether the
 * cheap panel is good enough. A state badge that only appears when something is
 * wrong trains people to read it as an alarm.
 */
@Composable
private fun MirrorBadge(state: MirrorController.State, tier: Tier, modifier: Modifier) {
    val label = when {
        state == MirrorController.State.REJECTED -> stringResource(R.string.mirror_badge_rejected)
        state == MirrorController.State.OFFLINE -> stringResource(R.string.mirror_badge_offline)
        tier == Tier.FRAME -> stringResource(R.string.mirror_badge_frame)
        else -> stringResource(R.string.mirror_badge_data)
    }
    Canvas(modifier.padding(Spacing.s).size(6.dp)) {
        drawCircle(
            color = when (state) {
                MirrorController.State.LIVE -> androidx.compose.ui.graphics.Color(0xFF2E7D32)
                MirrorController.State.OFFLINE,
                MirrorController.State.REJECTED -> androidx.compose.ui.graphics.Color(0xFFC62828)
                else -> androidx.compose.ui.graphics.Color(0xFF9E9E9E)
            },
        )
    }
    // The text is a separate node so a screen reader announces it; a bare dot is
    // not information.
    Text(
        label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(end = Spacing.m, bottom = Spacing.s),
    )
}

@Composable
private fun MirrorMessage(text: String) {
    Box(Modifier.fillMaxSize().padding(Spacing.xl), contentAlignment = Alignment.Center) {
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * `host` or `host:port` into a [WallDevice].
 *
 * No keys: a mirror pairs the same way a controller does, so a device that has
 * already paired resolves them from storage. An unpaired one talks to the hub
 * unauthenticated, which the hub refuses for anything but `/status` — the mirror
 * shows "rejected" and the household pairs it, rather than the screen pretending
 * the address was wrong.
 */
private fun parseHub(address: String): WallDevice? {
    val trimmed = address.trim()
    if (trimmed.isEmpty()) return null
    val host: String
    val port: Int
    val colon = trimmed.lastIndexOf(':')
    if (colon > 0 && trimmed.indexOf(':') == colon) {
        host = trimmed.substring(0, colon)
        port = trimmed.substring(colon + 1).toIntOrNull() ?: 8734
    } else {
        host = trimmed
        port = 8734
    }
    if (host.isBlank()) return null
    return WallDevice(name = host, host = host, port = port)
}

/**
 * The mirror's only setup: which hub, and how much of the drawing it does.
 *
 * Deliberately a page and not a settings tree. A mirror has no calendars, no
 * feeds, no weather and no voice — those belong to the hub it points at — so
 * giving it the wall's settings page would offer a dozen controls that either do
 * nothing or, worse, look like they changed something on the hub.
 *
 * "Open" is a separate tap from "save" for a reason: a mirror that has no hub
 * address yet would otherwise open onto an empty screen with no way back, and a
 * person needs to be able to try an address before committing to it.
 */
@Composable
fun MirrorSetup(vm: MonthbirdViewModel, onOpen: () -> Unit, onChangeRole: () -> Unit) {
    val hub by vm.mirrorHub.collectAsState()
    val tier by vm.mirrorTier.collectAsState()
    var draft by remember(hub) { mutableStateOf(hub) }

    Column(
        Modifier
            .fillMaxSize()
            .padding(Spacing.xl),
    ) {
        Text(stringResource(R.string.mirror_title), style = MaterialTheme.typography.headlineSmall)
        Text(
            stringResource(R.string.mirror_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Spacing.s),
        )

        SettingLabel(stringResource(R.string.mirror_hub))
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            singleLine = true,
            placeholder = { Text(stringResource(R.string.mirror_hub_hint)) },
            modifier = Modifier.fillMaxWidth(),
        )

        SettingLabel(stringResource(R.string.mirror_tier))
        SettingChipRow(
            options = listOf(
                ChipOption("data", stringResource(R.string.mirror_tier_data)),
                ChipOption("frame", stringResource(R.string.mirror_tier_frame)),
            ),
            selected = tier,
            onSelect = { vm.setMirrorTier(it) },
        )
        Text(
            stringResource(
                if (tier == "frame") R.string.mirror_tier_frame_desc
                else R.string.mirror_tier_data_desc,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Spacing.xs),
        )

        Column(Modifier.padding(top = Spacing.l)) {
            androidx.compose.material3.Button(
                onClick = {
                    vm.setMirrorHub(draft)
                    onOpen()
                },
                enabled = draft.isNotBlank(),
            ) { Text(stringResource(R.string.mirror_open)) }
            androidx.compose.material3.TextButton(onClick = onChangeRole) {
                Text(stringResource(R.string.change_role))
            }
        }
    }
}
