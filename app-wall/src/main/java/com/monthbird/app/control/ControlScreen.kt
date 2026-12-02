package com.monthbird.app.control

import androidx.compose.foundation.background
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.monthbird.app.R
import com.monthbird.app.data.CrashReporter
import com.monthbird.app.data.LocalEvent
import com.monthbird.app.data.LocalEventKind
import com.monthbird.app.ui.AboutContent
import com.monthbird.app.ui.ChipOption
import com.monthbird.app.ui.SectionHint
import com.monthbird.app.ui.SettingChipRow
import com.monthbird.app.ui.SettingLabel
import com.monthbird.app.ui.SettingSwitchRow
import com.monthbird.app.ui.SettingsHeader
import com.monthbird.app.ui.SettingsSection
import com.monthbird.app.ui.minutesLabel
import com.monthbird.app.ui.intervalLabel
import com.monthbird.app.ui.theme.Spacing
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import com.monthbird.app.ui.icons.WallIcons

/**
 * Phone controller: finds wall units, drives their settings over the LAN.
 * Built from the same SettingsHeader/Section components as the wall unit's
 * own settings screen, so both roles share one visual language.
 */
@Composable
internal fun ControlScreen(vm: ControlViewModel = viewModel()) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { vm.startDiscovery(context) }

    val devices by vm.devices.collectAsState()
    val boundDevices by vm.boundDevices.collectAsState()
    val selected by vm.selected.collectAsState()
    val status by vm.status.collectAsState()
    val message by vm.message.collectAsState()
    val notice by vm.notice.collectAsState()
    val online by vm.online.collectAsState()
    val endpoint by vm.endpoint.collectAsState()
    var newUrl by remember { mutableStateOf("") }
    var manualHost by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }

    // QR pairing: scan the code shown on the wall unit's Settings tab.
    val scanPrompt = stringResource(R.string.scan_prompt)
    val scanLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        com.journeyapps.barcodescanner.ScanContract()
    ) { result ->
        val raw = result.contents
        if (raw != null) {
            val secure = com.monthbird.app.pairing.PairingPayload.parse(raw)
            if (secure != null) {
                vm.pairAndBind(secure)
            } else {
                // Legacy codes carry an address but no identity; keep them
                // working so existing installs can still connect.
                PairInfo.parse(raw)?.let { vm.bind(it.host, it.port) }
            }
        }
    }

    // BACK from a device page returns to the device list instead of closing
    // the app (the header arrow did this; system BACK did not).
    BackHandler(enabled = selected != null) { vm.clearSelection() }

    Column(Modifier.fillMaxSize()) {
        // Header lives outside the scroll container: BACK must never scroll
        // off the screen (DESIGN §4).
        val current = selected
        if (current == null) {
            SettingsHeader(stringResource(R.string.control_title)) {
                ConnectionChip(online, connected = false)
                TextButton(onClick = { vm.clearRole() }) {
                    Text(stringResource(R.string.change_role))
                }
            }
        } else {
            SettingsHeader(title = current.name, onBack = { vm.clearSelection() }) {
                if (online) {
                    endpoint?.let { ep ->
                        Text(
                            stringResource(
                                if (ep.kind == EndpointKind.TUNNEL) R.string.via_tunnel
                                else R.string.via_lan
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = Spacing.xs),
                        )
                    }
                }
                ConnectionChip(online, connected = true)
                // Offline, the header action is a reconnect, not a device
                // refresh: a refresh POST would be refused by the guard.
                TextButton(onClick = { if (online) vm.triggerRefresh() else vm.refreshStatus() }) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        stringResource(
                            if (online) R.string.refresh_now else R.string.reconnect
                        )
                    )
                }
            }
        }
        // Readable measure: rows stretched across a 1280dp tablet read as an
        // empty page, so the content column is capped and centred. A connected
        // wall has two columns' worth of sections, so tablets get a wider cap.
        val wide = com.monthbird.app.ui.theme.uiScreenWidthDp() >= 960
        androidx.compose.foundation.layout.Box(
            Modifier.weight(1f).fillMaxWidth().imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
        Column(
            Modifier
                .widthIn(max = if (wide && current != null) 1160.dp else 720.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(vertical = Spacing.s)
        ) {
            message?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.xs),
                )
            }
            notice?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.xs),
                )
            }

            if (current == null) {
                ConnectionsSection(
                    boundDevices = boundDevices,
                    devices = devices,
                    manualHost = manualHost,
                    onManualHost = { manualHost = it },
                    onScan = {
                        scanLauncher.launch(
                            com.journeyapps.barcodescanner.ScanOptions().apply {
                                setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
                                setPrompt(scanPrompt)
                                setBeepEnabled(false)
                            }
                        )
                    },
                    onSelect = vm::select,
                    onUnbind = vm::unbind,
                    onBind = { vm.bind(it.host, it.port, it.name) },
                    onConnectManual = { vm.connectTo(manualHost, ControlViewModel.DEFAULT_PORT) },
                    onPairCode = { vm.pairWithCode(it) },
                )
            } else {
                // Stale but cached: tell the user the values are old instead
                // of leaving editable-looking controls on screen.
                if (status != null && !online) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.l, vertical = Spacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.stale_banner),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { vm.refreshStatus() }) {
                            Text(stringResource(R.string.reconnect))
                        }
                    }
                }
                val st = status
                if (st == null) {
                    Column(
                        Modifier.fillMaxWidth().padding(Spacing.xl),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            WallIcons.Device,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(24.dp),
                        )
                        Spacer(Modifier.height(Spacing.m))
                        Text(
                            stringResource(
                                if (online) R.string.loading_status else R.string.status_failed
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                        Spacer(Modifier.height(Spacing.m))
                        TextButton(onClick = { vm.refreshStatus() }) {
                            Text(stringResource(R.string.reconnect))
                        }
                    }
                } else {
                    PublishedDeviceSections(
                        st = st,
                        vm = vm,
                        newUrl = newUrl,
                        onNewUrl = { newUrl = it },
                        note = note,
                        onNote = { note = it },
                    )
                }
            }
            Spacer(Modifier.height(Spacing.l))
        }
        }
    }
}

/** Pairing/binding surface shown when no wall unit is selected. */
@Composable
private fun ConnectionsSection(
    boundDevices: List<WallDevice>,
    devices: List<WallDevice>,
    manualHost: String,
    onManualHost: (String) -> Unit,
    onScan: () -> Unit,
    onSelect: (WallDevice) -> Unit,
    onUnbind: (WallDevice) -> Unit,
    onBind: (WallDevice) -> Unit,
    onConnectManual: () -> Unit,
    onPairCode: (String) -> Unit,
) {
    var pendingUnbind by remember { mutableStateOf<WallDevice?>(null) }
    var showManualEntry by remember { mutableStateOf(false) }
    var showCodeEntry by remember { mutableStateOf(false) }
    var pairCode by remember { mutableStateOf("") }

    SettingsSection(title = stringResource(R.string.your_units), icon = WallIcons.Device) {
        if (boundDevices.isEmpty()) {
            SectionHint(stringResource(R.string.scan_prompt))
        } else {
            boundDevices.forEach { device ->
                DeviceRow(device, onClick = { onSelect(device) }, trailing = {
                    IconButton(onClick = { pendingUnbind = device }) {
                        Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.unbind_cd))
                    }
                })
            }
        }
        // The QR scan is the primary path; manual IP is an escape hatch.
        TextButton(
            onClick = onScan,
            colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                contentColor = MaterialTheme.colorScheme.primary
            ),
        ) { Text(stringResource(R.string.scan_qr)) }
        if (!showCodeEntry) {
            TextButton(onClick = { showCodeEntry = true }) {
                Text(stringResource(R.string.pair_with_code))
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = pairCode,
                    onValueChange = { pairCode = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text(stringResource(R.string.pairing_code_label)) },
                )
                Spacer(Modifier.width(Spacing.s))
                TextButton(onClick = {
                    onPairCode(pairCode)
                    pairCode = ""
                    showCodeEntry = false
                }) { Text(stringResource(R.string.pair)) }
            }
        }
        if (!showManualEntry) {
            TextButton(onClick = { showManualEntry = true }) {
                Text(stringResource(R.string.connect_by_ip))
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = manualHost,
                    onValueChange = onManualHost,
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text(stringResource(R.string.manual_ip)) },
                )
                Spacer(Modifier.width(Spacing.s))
                TextButton(onClick = onConnectManual) { Text(stringResource(R.string.connect)) }
            }
        }
    }

    val discoveredOnly = devices.filter { d -> boundDevices.none { it.host == d.host && it.port == d.port } }
    if (discoveredOnly.isNotEmpty()) {
        SettingsSection(title = stringResource(R.string.discovered_on_network)) {
            discoveredOnly.forEach { device ->
                DeviceRow(
                    device,
                    subtitle = "${device.host}:${device.port}",
                    onClick = { onBind(device) },
                    trailing = {
                        TextButton(onClick = { onBind(device) }) {
                            Text(stringResource(R.string.add))
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun DeviceRow(
    device: WallDevice,
    onClick: () -> Unit,
    subtitle: String? = null,
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .padding(vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(device.name, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        trailing?.invoke()
    }
}

/** Everything the wall unit publishes, grouped into the same sections as its own settings. */
@Composable
private fun PublishedDeviceSections(
    st: DeviceStatus,
    vm: ControlViewModel,
    newUrl: String,
    onNewUrl: (String) -> Unit,
    note: String,
    onNote: (String) -> Unit,
) {
    // Tablets get two columns, split by meaning rather than by list order:
    // left is how the wall behaves (device + display), right is what it shows
    // (screensaver + subscriptions + notes). Both columns also end up close
    // to the same height, which the earlier device|screensaver split did not.
    val wide = com.monthbird.app.ui.theme.uiScreenWidthDp() >= 960
    val context = LocalContext.current
    val hasCrash = remember { CrashReporter.latest(context) != null }
    if (wide) {
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                DeviceSection(st, vm)
                DisplaySection(st, vm)
            }
            Column(Modifier.weight(1f)) {
                ScreensaverSection(st, vm)
                PhotoSection(st, vm)
                EventsSection(st, vm)
                FeedsSection(st, newUrl, onNewUrl, vm)
                MessageSection(note, onNote, vm)
                AboutForController(st, hasCrash)
            }
        }
    } else {
        DeviceSection(st, vm)
        DisplaySection(st, vm)
        ScreensaverSection(st, vm)
        PhotoSection(st, vm)
        EventsSection(st, vm)
        FeedsSection(st, newUrl, onNewUrl, vm)
        MessageSection(note, onNote, vm)
        AboutForController(st, hasCrash)
    }
    RevisionFooter(st.revision)
}

/** The phone has no feeds of its own, so its diagnostics describe the wall it drives. */
@Composable
private fun AboutForController(st: DeviceStatus, hasCrash: Boolean) {
    AboutContent(
        role = com.monthbird.app.MonthbirdApp.ROLE_CONTROL,
        feeds = st.feeds.size,
        lastSync = st.lastSync,
        skin = "n/a",
        uiScale = st.display?.uiScale ?: "1.0",
        fontScale = st.display?.fontScale ?: "1.0",
        hasCrash = hasCrash,
    )
}

@Composable
private fun DeviceSection(st: DeviceStatus, vm: ControlViewModel) {
    SettingsSection(title = stringResource(R.string.device_section), icon = WallIcons.Device) {
        SettingSwitchRow(
            title = stringResource(R.string.keep_screen_on),
            checked = st.keepScreenOn,
            onChange = { vm.setKeepScreenOn(it) },
        )
        SettingLabel(stringResource(R.string.brightness))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Slider(
                value = st.brightness.toFloat(),
                onValueChange = { vm.setBrightness(it.toInt()) },
                valueRange = 10f..100f,
                modifier = Modifier.weight(1f),
            )
            Text("${st.brightness}%", modifier = Modifier.width(48.dp), textAlign = TextAlign.End)
        }
        SettingSwitchRow(
            title = stringResource(R.string.reminders),
            checked = st.remindersEnabled,
            onChange = { vm.setReminders(it) },
        )
        SettingLabel(stringResource(R.string.view))
        SettingChipRow(
            options = listOf(
                ChipOption("month", stringResource(R.string.view_month)),
                ChipOption("week", stringResource(R.string.view_week)),
            ),
            selected = st.viewMode,
            onSelect = { vm.setViewMode(it) },
        )
    }
}

@Composable
private fun ScreensaverSection(st: DeviceStatus, vm: ControlViewModel) {
    SettingsSection(title = stringResource(R.string.screensaver_title), icon = WallIcons.Photos) {
        SettingSwitchRow(
            title = stringResource(R.string.screensaver_desc),
            checked = st.screensaver,
            onChange = { vm.setScreensaver(it) },
        )
        if (st.screensaver) {
            SectionHint(androidx.compose.ui.res.pluralStringResource(
                R.plurals.photo_count, st.screensaverPhotos, st.screensaverPhotos
            ))
            SettingLabel(stringResource(R.string.ss_idle))
            SettingChipRow(
                options = listOf(1, 3, 5, 10, 15).map { ChipOption(it, minutesLabel(it)) },
                selected = st.screensaverIdleMin,
                onSelect = { vm.setScreensaverIdle(it) },
            )
            SettingLabel(stringResource(R.string.ss_interval))
            SettingChipRow(
                options = listOf(30, 60, 300, 600, 1800).map {
                    ChipOption(it, intervalLabel(it))
                },
                selected = st.screensaverIntervalS,
                onSelect = { vm.setScreensaverInterval(it) },
            )
            SettingLabel(stringResource(R.string.ss_mode))
            SettingChipRow(
                options = listOf(
                    ChipOption("sequence", stringResource(R.string.ss_sequence)),
                    ChipOption("shuffle", stringResource(R.string.ss_shuffle)),
                ),
                selected = st.screensaverMode,
                onSelect = { vm.setScreensaverMode(it) },
            )
        }
    }
}

@Composable
private fun DisplaySection(st: DeviceStatus, vm: ControlViewModel) {
    st.display?.let { d ->
        SettingsSection(title = stringResource(R.string.display_language), icon = WallIcons.Sliders) {
            if (d.panelW > 0 && d.panelH > 0) {
                // Same ratio-locked mode list the wall shows, built from the
                // panel size it reports — the phone can resize the wall too.
                com.monthbird.app.ui.DisplaySizeChips(
                    panelWidthDp = d.panelW,
                    panelHeightDp = d.panelH,
                    uiScale = d.uiScale,
                    onChange = { vm.setDisplay("ui_scale" to it) },
                )
            }
            SettingLabel(stringResource(R.string.clock))
            SettingChipRow(
                options = listOf(
                    ChipOption(true, stringResource(R.string.clock_24)),
                    ChipOption(false, stringResource(R.string.clock_12)),
                ),
                selected = d.clock24,
                onSelect = { vm.setDisplay("clock_24" to it) },
            )
            SettingLabel(stringResource(R.string.week_starts_on))
            SettingChipRow(
                options = listOf(
                    ChipOption("", stringResource(R.string.week_locale)),
                    ChipOption("monday", stringResource(R.string.week_monday)),
                    ChipOption("sunday", stringResource(R.string.week_sunday)),
                ),
                selected = d.weekStart,
                onSelect = { vm.setDisplay("week_start" to it) },
            )
            SettingLabel(stringResource(R.string.temperature))
            SettingChipRow(
                options = listOf(
                    ChipOption("C", stringResource(R.string.unit_c)),
                    ChipOption("F", stringResource(R.string.unit_f)),
                ),
                selected = d.tempUnit,
                onSelect = { vm.setDisplay("temp_unit" to it) },
            )
            SettingLabel(stringResource(R.string.font_size))
            SettingChipRow(
                options = listOf(
                    ChipOption("0.85", stringResource(R.string.font_small)),
                    ChipOption("1.0", stringResource(R.string.font_standard)),
                    ChipOption("1.15", stringResource(R.string.font_large)),
                    ChipOption("1.3", stringResource(R.string.font_xl)),
                ),
                selected = d.fontScale,
                onSelect = { vm.setDisplay("font_scale" to it) },
            )
            SettingLabel(stringResource(R.string.language))
            SettingChipRow(
                options = listOf(
                    ChipOption("", stringResource(R.string.lang_system)),
                    ChipOption("en", stringResource(R.string.lang_en)),
                    ChipOption("zh-CN", stringResource(R.string.lang_zh)),
                ),
                selected = d.language,
                onSelect = { vm.setDisplay("language" to it) },
            )
            var tz by remember(d.timezone) { mutableStateOf(d.timezone) }
            SettingLabel(stringResource(R.string.timezone_label))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = tz,
                    onValueChange = { tz = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text(stringResource(R.string.timezone_hint)) },
                )
                TextButton(onClick = { vm.setDisplay("timezone" to tz.trim()) }) {
                    Text(stringResource(R.string.save))
                }
            }
        }
    }
}

@Composable
private fun FeedsSection(
    st: DeviceStatus,
    newUrl: String,
    onNewUrl: (String) -> Unit,
    vm: ControlViewModel,
) {
    SettingsSection(title = stringResource(R.string.feeds_title), icon = WallIcons.Calendar) {
        Text(
            if (st.lastSync == 0L) stringResource(R.string.feeds_never_synced)
            else stringResource(
                R.string.feeds_last_sync,
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                    .withZone(ZoneId.systemDefault())
                    .format(Instant.ofEpochMilli(st.lastSync)),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        st.feeds.forEach { feed ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    feed,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                )
                IconButton(onClick = { vm.removeFeed(feed) }) {
                    Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.remove_feed_cd))
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = newUrl,
                onValueChange = onNewUrl,
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text(stringResource(R.string.ics_url_label)) },
            )
            IconButton(onClick = { vm.addFeed(newUrl); onNewUrl("") }) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.add_feed_cd))
            }
        }
    }
}

@Composable
private fun PhotoSection(st: DeviceStatus, vm: ControlViewModel) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let(vm::uploadPhoto)
    }
    SettingsSection(title = stringResource(R.string.photo_push_title), icon = WallIcons.Photos) {
        SectionHint(pluralStringResource(R.plurals.photo_count, st.screensaverPhotos, st.screensaverPhotos))
        TextButton(onClick = { picker.launch("image/*") }) {
            Text(stringResource(R.string.send_photo))
        }
    }
}

@Composable
private fun EventsSection(st: DeviceStatus, vm: ControlViewModel) {
    var title by remember { mutableStateOf("") }
    var dateText by remember { mutableStateOf(LocalDate.now().toString()) }
    var timeText by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(LocalEventKind.EVENT) }

    val yearlyHint = stringResource(R.string.event_yearly_hint)
    val parsedDate = runCatching { LocalDate.parse(dateText.trim()) }.getOrNull()
    val parsedTime = if (timeText.isBlank()) null else
        runCatching { LocalTime.parse(timeText.trim()) }.getOrNull()
    val valid = title.isNotBlank() && parsedDate != null &&
        (timeText.isBlank() || parsedTime != null)

    SettingsSection(title = stringResource(R.string.events_title), icon = WallIcons.Calendar) {
        if (st.localEvents.isEmpty()) {
            SectionHint(stringResource(R.string.no_local_events))
        }
        st.localEvents.sortedBy { it.date }.forEach { event ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(event.title, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        buildString {
                            append(event.date)
                            if (event.yearly) append(" · ").append(yearlyHint)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { vm.removeLocalEvent(event.id) }) {
                    Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.remove_event_cd))
                }
            }
        }

        SettingChipRow(
            options = listOf(
                ChipOption(LocalEventKind.EVENT, stringResource(R.string.event_kind_event)),
                ChipOption(LocalEventKind.BIRTHDAY, stringResource(R.string.event_kind_birthday)),
                ChipOption(LocalEventKind.ANNIVERSARY, stringResource(R.string.event_kind_anniversary)),
            ),
            selected = kind,
            onSelect = { kind = it },
        )
        OutlinedTextField(
            value = title,
            onValueChange = { title = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(stringResource(R.string.event_title_label)) },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = dateText,
                onValueChange = { dateText = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                isError = parsedDate == null,
                label = { Text(stringResource(R.string.event_date_label)) },
            )
            Spacer(Modifier.width(Spacing.s))
            OutlinedTextField(
                value = timeText,
                onValueChange = { timeText = it },
                modifier = Modifier.width(140.dp),
                singleLine = true,
                isError = timeText.isNotBlank() && parsedTime == null,
                label = { Text(stringResource(R.string.event_time_label)) },
            )
            IconButton(
                enabled = valid,
                onClick = {
                    val event = LocalEvent(
                        id = "",
                        title = title.trim(),
                        kind = kind,
                        date = parsedDate!!,
                        allDay = parsedTime == null,
                        startMinute = parsedTime?.let { it.hour * 60 + it.minute } ?: 0,
                        yearly = kind != LocalEventKind.EVENT,
                        colorIndex = kind.ordinal,
                    )
                    vm.addLocalEvent(event)
                    title = ""
                    timeText = ""
                },
            ) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.add_event_cd))
            }
        }
    }
}

@Composable
private fun MessageSection(note: String, onNote: (String) -> Unit, vm: ControlViewModel) {
    SettingsSection(title = stringResource(R.string.message_board), icon = WallIcons.Message) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = note,
                onValueChange = onNote,
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text(stringResource(R.string.write_note)) },
            )
            IconButton(
                onClick = { vm.sendMessage(note); onNote("") },
                enabled = note.isNotBlank(),
            ) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.send_note))
            }
        }
    }
}

@Composable
private fun RevisionFooter(revision: Long) {
    Text(
        stringResource(R.string.revision, revision),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.xs),
    )
}

/** Small dot + label showing whether the wall unit answered recently. */
@Composable
private fun ConnectionChip(online: Boolean, connected: Boolean) {
    if (!connected) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.foundation.layout.Box(
            Modifier
                .size(8.dp)
                .background(
                    if (online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    androidx.compose.foundation.shape.CircleShape,
                )
        )
        Spacer(Modifier.width(6.dp))
        Text(
            stringResource(if (online) R.string.status_connected else R.string.status_offline),
            style = MaterialTheme.typography.labelSmall,
            color = if (online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.width(Spacing.s))
    }
}
