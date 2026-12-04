package com.monthbird.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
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
import com.monthbird.app.R
import com.monthbird.app.hub.lan.ViewMode
import com.monthbird.app.data.WeatherStore
import com.monthbird.app.ui.theme.AppType
import com.monthbird.app.ui.theme.LocalFontScale
import com.monthbird.app.ui.theme.Spacing
import com.monthbird.app.ui.theme.Touch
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
) {
    val prefs by vm.displayPrefs.collectAsState()
    val viewMode by vm.viewMode.collectAsState()
    val refreshing by vm.refreshing.collectAsState()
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

    Column(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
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
                Spacer(Modifier.width(Spacing.xs))
                if (!compact) ConnectivityBadge()
                IconButton(onClick = { vm.refresh() }, enabled = !refreshing) {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.refresh_now),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(end = Spacing.s, bottom = Spacing.xs),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ModeSwitch(vm, viewMode, compact)
                SettingsButton(onOpenSettings)
            }
            Hairline()
            return
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = Spacing.xl, end = Spacing.s, top = Spacing.s, bottom = Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Editorial clock block: small muted date over a solid time.
            Box(Modifier.weight(1f)) {
                ClockBlock(now = now, prefs = prefs, compact = compact, fontScale = fontScale)
            }

            // Fixed slot: without a city the bar must not collapse and pull
            // the mode switch and icons sideways. Not worth the width on a phone.
            if (!compact) {
                Box(Modifier.widthIn(min = 120.dp), contentAlignment = Alignment.CenterStart) {
                    if (refreshing) {
                        // First load and manual refreshes both land here; the
                        // grid keeps its previous content while this shows.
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
                Spacer(Modifier.width(Spacing.xl))
            }

            ModeSwitch(vm, viewMode, compact)
            Spacer(Modifier.width(Spacing.s))

            // Connectivity: no system bar, so the wall states it itself.
            // Read-only, and Wi-Fi without the SSID keeps the location
            // permission out of this app entirely.
            //
            // Hidden in compact mode. A phone-turned-wall has a real status
            // bar with its own icons, and on a 360dp-wide portrait panel the
            // two extra glyphs squeezed the clock into a clipped "09:".
            if (!compact) ConnectivityBadge()

            IconButton(onClick = { vm.refresh() }, enabled = !refreshing) {
                Icon(
                    Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.refresh_now),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // The settings baseline starts at finger-down, not onClick: the
            // press part of the gesture is time the user feels too.
            SettingsButton(onOpenSettings)
        }
        Hairline()
    }
}


/** Small muted date over a solid clock, the wall's editorial time block. */
@Composable
private fun ClockBlock(
    now: java.time.LocalDateTime,
    prefs: com.monthbird.app.data.DisplayPrefs,
    compact: Boolean,
    fontScale: Float,
) {
    Column {
        Text(
            if (compact) compactDateText(now.toLocalDate()) else dateText(now.toLocalDate()),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            prefs.timeText(now),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            // Title role (18-22sp): a 27sp clock competes with the month name
            // instead of leading the bar.
            fontSize = (AppType.HEAD * 1.2f * fontScale).sp,
            maxLines = 1,
        )
    }
}

/**
 * Month / week / timeline / table, as flat text buttons.
 *
 * One row of [Touch.minTarget]-tall boxes, no pill fills: the active side is
 * accent-coloured and semibold. Extracted so the stacked (narrow) layout can
 * place it on its own line under the clock.
 */
@Composable
private fun ModeSwitch(vm: MonthbirdViewModel, viewMode: ViewMode, compact: Boolean) {
    listOf(
        ViewMode.MONTH to R.string.view_month,
        ViewMode.WEEK to R.string.view_week,
        ViewMode.TIMELINE to R.string.view_timeline,
        ViewMode.TABLE to R.string.view_table,
    ).forEach { (mode, labelRes) ->
        val active = mode == viewMode
        Box(
            Modifier
                .heightIn(min = Touch.minTarget)
                // Press-time start: the mode-switch baseline includes the
                // finger-down half of the gesture.
                .pointerInput(mode, viewMode) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.type == PointerEventType.Press && mode != viewMode) {
                                com.monthbird.app.perf.PerfBaseline.interactionStart("mode")
                            }
                        }
                    }
                }
                .clickable { vm.setViewMode(mode) }
                .padding(horizontal = if (compact) Spacing.s else Spacing.m),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                stringResource(labelRes),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                color = if (active) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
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
                com.monthbird.app.ui.icons.WallIcons.Sliders,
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
        Icon(
            if (state.online) com.monthbird.app.ui.icons.WallIcons.Wifi
            else com.monthbird.app.ui.icons.WallIcons.WifiOff,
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
