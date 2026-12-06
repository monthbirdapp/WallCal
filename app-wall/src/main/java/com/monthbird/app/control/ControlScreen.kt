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
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import dcc.v0.HubApi
import com.monthbird.app.R
import com.monthbird.app.data.CrashReporter
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.model.LocalEventKind
import com.monthbird.app.data.DisplayPrefs
import com.monthbird.app.ui.AboutContent
import com.monthbird.app.ui.ChipOption
import com.monthbird.app.ui.MonthGrid
import com.monthbird.app.ui.SectionHint
import com.monthbird.app.ui.WeekdaysHeader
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
import java.time.YearMonth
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
    var manualHost by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    // A separate screen rather than one more settings card: the frame is the
    // whole wall at its own aspect ratio, and squeezing it between two cards
    // would make it too small to judge or to tap accurately.
    var showingPreview by rememberSaveable { mutableStateOf(false) }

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
    BackHandler(enabled = showingPreview) { showingPreview = false }

    if (showingPreview) {
        PreviewScreen(vm) { showingPreview = false }
        return
    }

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
                    status?.role?.let { role ->
                        Text(
                            stringResource(
                                when (role) {
                                    "owner" -> R.string.role_owner
                                    "admin" -> R.string.role_admin
                                    "editor" -> R.string.role_editor
                                    else -> R.string.role_viewer
                                }
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = Spacing.xs),
                        )
                    }
                }
                ConnectionChip(online, connected = true)
                // The wall's own screen. Placed in the header rather than as a
                // section because it is a thing to look at, not a field to set;
                // it is also the only entry that can be disabled by the wall
                // (a hub with no renderer answers "unavailable"), so it stays
                // out of the form where a tap would otherwise look destructive.
                if (online) {
                    IconButton(onClick = { showingPreview = true }) {
                        Icon(
                            WallIcons.Device,
                            contentDescription = stringResource(R.string.preview_wall_cd),
                        )
                    }
                }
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
                GlobalProfileSection(vm)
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
private fun GlobalProfileSection(vm: ControlViewModel) {
    var name by remember { mutableStateOf(vm.globalProfileName()) }
    var avatar by remember { mutableStateOf(vm.globalProfileAvatar()) }
    SettingsSection(title = stringResource(R.string.my_profile_global_title), icon = WallIcons.Device) {
        SectionHint(stringResource(R.string.my_profile_global_hint))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(32) },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text(stringResource(R.string.profile_name_label)) },
            )
            Spacer(Modifier.width(Spacing.s))
            OutlinedTextField(
                value = avatar,
                onValueChange = { avatar = it.take(8) },
                modifier = Modifier.width(110.dp),
                singleLine = true,
                label = { Text(stringResource(R.string.profile_avatar_label)) },
            )
            TextButton(onClick = { vm.setGlobalProfile(name, avatar) }) {
                Text(stringResource(R.string.save))
            }
        }
    }
}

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
                ProfileSection(st, vm)
                ChecklistsSection(st, vm)
                MonthPreviewSection(st, vm)
                CalendarSection(st, vm)
                DeviceSection(st, vm)
                DisplaySection(st, vm)
                ExtrasSection(st, vm)
                AlarmSection(st, vm)
                VoiceAssistantSection(st, vm)
                ScreensSection(st, vm)
            }
            Column(Modifier.weight(1f)) {
                ScreensaverSection(st, vm)
                PhotoSection(st, vm)
                EventsSection(st, vm)
                FeedsSection(st, vm)
                MessageSection(st, note, onNote, vm)
                AboutForController(st, hasCrash)
            }
        }
    } else {
        ProfileSection(st, vm)
        ChecklistsSection(st, vm)
        MonthPreviewSection(st, vm)
        CalendarSection(st, vm)
        DeviceSection(st, vm)
        DisplaySection(st, vm)
        ExtrasSection(st, vm)
        AlarmSection(st, vm)
        VoiceAssistantSection(st, vm)
        ScreensSection(st, vm)
        ScreensaverSection(st, vm)
        PhotoSection(st, vm)
        EventsSection(st, vm)
        FeedsSection(st, vm)
        MessageSection(st, note, onNote, vm)
        AboutForController(st, hasCrash)
    }
    RevisionFooter(st.revision)
}

/**
 * The wall's checklists, from the phone.
 *
 * The point of this section is the one thing a wall cannot do: a shopping list
 * you cannot tick from the aisle is a list you copy onto paper. So ticking is
 * the first control on every row, and it is a single tap — the same tap the
 * wall registers, through the same route.
 *
 * Grouping is by owner, because "what is mine" is the question someone opening
 * this on a phone is asking. "Household" (unassigned) sits between mine and
 * other people's: it is work anyone could pick up, which is different from work
 * that is somebody else's.
 */
@Composable
private fun ChecklistsSection(st: DeviceStatus, vm: ControlViewModel) {
    val lists by vm.checklists.collectAsState()
    if (lists.isEmpty()) {
        SettingsSection(title = stringResource(R.string.tasks_title), icon = WallIcons.Bell) {
            SectionHint(stringResource(R.string.tasks_none))
        }
        return
    }

    val myFp = st.me?.fingerprint.orEmpty()
    val open = lists.filterNot { it.done }
    val mine = open.filter { it.assignee.isNotEmpty() && it.assignee == myFp }
    val household = open.filter { it.assignee.isEmpty() }
    val others = open.filter { it.assignee.isNotEmpty() && it.assignee != myFp }
    val closed = lists.filter { it.done }

    var closing by remember { mutableStateOf<HubApi.ChecklistView?>(null) }

    SettingsSection(title = stringResource(R.string.tasks_title), icon = WallIcons.Bell) {
        if (open.isEmpty()) {
            SectionHint(stringResource(R.string.tasks_all_done))
        }
        TaskGroup(stringResource(R.string.tasks_mine), mine, st, vm) { closing = it }
        TaskGroup(stringResource(R.string.tasks_household), household, st, vm) { closing = it }
        // Other people's work is collapsed to one line each rather than hidden:
        // a wall shows the whole household, and hiding it here would make the
        // phone disagree with what is on the wall.
        if (others.isNotEmpty()) {
            Text(
                stringResource(R.string.tasks_others),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Spacing.m, bottom = Spacing.xs),
            )
            others.forEach { list ->
                TaskRow(list, st, vm, onClose = { closing = it }, muted = true)
            }
        }
        if (closed.isNotEmpty()) {
            Text(
                stringResource(R.string.tasks_closed),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Spacing.m, bottom = Spacing.xs),
            )
            closed.forEach { list ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        list.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        list.progress,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    closing?.let { list ->
        CloseTaskDialog(
            list = list,
            onDismiss = { closing = null },
            onPick = { leftover ->
                closing = null
                vm.closeChecklist(list.id, leftover)
            },
        )
    }
}

@Composable
private fun TaskGroup(
    label: String,
    lists: List<HubApi.ChecklistView>,
    st: DeviceStatus,
    vm: ControlViewModel,
    onClose: (HubApi.ChecklistView) -> Unit,
) {
    if (lists.isEmpty()) return
    Text(
        label,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = Spacing.m, bottom = Spacing.xs),
    )
    lists.forEach { list -> TaskRow(list, st, vm, onClose, muted = false) }
}

/**
 * One list: its title, its day, its lines, and a tick per line.
 *
 * The lines are shown open rather than behind a disclosure: this is the screen
 * someone holds in a shop, and an extra tap between them and "eggs" is the one
 * tap that makes them stop using it.
 */
@Composable
private fun TaskRow(
    list: HubApi.ChecklistView,
    st: DeviceStatus,
    vm: ControlViewModel,
    onClose: (HubApi.ChecklistView) -> Unit,
    muted: Boolean,
) {
    val editable = canEdit(st)
    Column(Modifier.fillMaxWidth().padding(vertical = Spacing.s)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    list.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    buildString {
                        if (list.due.isNotEmpty()) append(list.due)
                        if (list.hasStartMinute()) {
                            if (isNotEmpty()) append(" · ")
                            append(clock(list.startMinute))
                        } else if (list.hasRemindMinute()) {
                            if (isNotEmpty()) append(" · ")
                            append(stringResource(R.string.tasks_remind_at, clock(list.remindMinute)))
                        }
                        if (isNotEmpty()) append(" · ")
                        append(list.progress)
                        if (list.assignee.isNotEmpty() && !muted) {
                            st.members.firstOrNull { it.fingerprint == list.assignee }
                                ?.displayName?.let { name ->
                                    append(" · ").append(name)
                                }
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (editable) {
                TextButton(onClick = { onClose(list) }) {
                    Text(stringResource(R.string.tasks_close))
                }
            }
        }
        list.itemsList.forEach { item ->
            Row(
                Modifier.fillMaxWidth().padding(start = Spacing.s, top = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.Checkbox(
                    checked = item.done,
                    onCheckedChange = if (editable) {
                        { vm.toggleChecklistItem(list.id, item.id, it) }
                    } else null,
                )
                Text(
                    item.text,
                    style = MaterialTheme.typography.bodyMedium,
                    textDecoration = if (item.done)
                        androidx.compose.ui.text.style.TextDecoration.LineThrough
                    else null,
                    color = if (item.done) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (editable) {
                    IconButton(onClick = { vm.removeChecklistItem(list.id, item.id) }) {
                        Icon(
                            WallIcons.Close,
                            contentDescription = stringResource(R.string.remove_item_cd),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
        if (editable) {
            AddTaskItemField { text -> vm.addChecklistItem(list.id, text) }
        }
    }
}

@Composable
private fun AddTaskItemField(onAdd: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    Row(
        Modifier.fillMaxWidth().padding(start = Spacing.s, top = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            singleLine = true,
            placeholder = { Text(stringResource(R.string.tasks_add_hint)) },
            textStyle = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(Spacing.s))
        TextButton(
            onClick = {
                if (text.isNotBlank()) {
                    onAdd(text)
                    text = ""
                }
            },
            enabled = text.isNotBlank(),
        ) { Text(stringResource(R.string.tasks_add)) }
    }
}

/**
 * What happens to the lines nobody ticked.
 *
 * Three buttons rather than a default, for the reason the wall has three: they
 * are different products. "Keep" is first because it destroys nothing.
 */
@Composable
private fun CloseTaskDialog(
    list: HubApi.ChecklistView,
    onDismiss: () -> Unit,
    onPick: (HubApi.ChecklistClose.Leftover) -> Unit,
) {
    val leftover = list.itemsList.count { !it.done }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tasks_close)) },
        text = {
            if (leftover == 0) {
                Text(stringResource(R.string.tasks_close_all_done))
            } else {
                // A short panel (480dp) cannot fit three two-line choices: the
                // third was cut off with no hint it existed. Scrolling keeps all
                // three reachable instead of silently dropping one.
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.tasks_close_left, leftover))
                    Spacer(Modifier.height(Spacing.s))
                    LeftoverChoice(
                        stringResource(R.string.tasks_keep),
                        stringResource(R.string.tasks_keep_desc),
                    ) { onPick(HubApi.ChecklistClose.Leftover.LEFTOVER_KEEP) }
                    LeftoverChoice(
                        stringResource(R.string.tasks_next),
                        stringResource(R.string.tasks_next_desc),
                    ) { onPick(HubApi.ChecklistClose.Leftover.LEFTOVER_NEXT_TIME) }
                    LeftoverChoice(
                        stringResource(R.string.tasks_delete),
                        stringResource(R.string.tasks_delete_desc),
                    ) { onPick(HubApi.ChecklistClose.Leftover.LEFTOVER_DELETE) }
                }
            }
        },
        confirmButton = {
            if (leftover == 0) {
                TextButton(onClick = { onPick(HubApi.ChecklistClose.Leftover.LEFTOVER_KEEP) }) {
                    Text(stringResource(R.string.tasks_close))
                }
            } else {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

@Composable
private fun LeftoverChoice(title: String, description: String, onClick: () -> Unit) {
    androidx.compose.foundation.layout.Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = Spacing.s),
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium)
        Text(
            description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** "HH:mm", locale-free — the same clock the wall prints. */
private fun clock(minute: Int): String {
    val h = (minute / 60).coerceIn(0, 23)
    val m = (minute % 60).coerceIn(0, 59)
    return (if (h < 10) "0$h" else "$h") + ":" + (if (m < 10) "0$m" else "$m")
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
private fun roleLabel(role: String): String = stringResource(
    when (role) {
        "owner" -> R.string.role_owner
        "admin" -> R.string.role_admin
        "editor" -> R.string.role_editor
        else -> R.string.role_viewer
    }
)

/**
 * How this controller appears on this wall. Name/avatar/family role/colour are
 * per wall; the wall shows them next to events and in the member list.
 */
@Composable
private fun ProfileSection(st: DeviceStatus, vm: ControlViewModel) {
    val me = st.me ?: return
    var editing by remember { mutableStateOf(false) }
    SettingsSection(title = stringResource(R.string.my_profile_title), icon = WallIcons.Device) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.layout.Box(
                Modifier
                    .size(40.dp)
                    .background(com.monthbird.app.ui.feedColor(me.colorIndex), androidx.compose.foundation.shape.CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    me.avatar.ifBlank { me.displayName.take(1) },
                    style = MaterialTheme.typography.titleMedium,
                    color = androidx.compose.ui.graphics.Color.White,
                )
            }
            Spacer(Modifier.width(Spacing.s))
            Column(Modifier.weight(1f)) {
                Text(me.displayName, style = MaterialTheme.typography.titleSmall)
                val subtitle = listOf(me.familyRole, roleLabel(me.role))
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { editing = true }) {
                Text(stringResource(R.string.profile_edit))
            }
        }
    }
    if (editing) {
        ProfileEditDialog(
            member = me,
            usedColors = st.members
                .filter { it.fingerprint != me.fingerprint }
                .map { it.colorIndex }
                .toSet(),
            onDismiss = { editing = false },
            onSave = { name, avatar, familyRole, color ->
                vm.updateMyProfile(name, avatar, familyRole, color)
                editing = false
            },
        )
    }
}

@Composable
private fun ProfileEditDialog(
    member: WallMember,
    usedColors: Set<Int>,
    onDismiss: () -> Unit,
    onSave: (String, String, String, Int) -> Unit,
) {
    var name by remember(member) { mutableStateOf(member.displayName) }
    var avatar by remember(member) { mutableStateOf(member.avatar) }
    var familyRole by remember(member) { mutableStateOf(member.familyRole) }
    var color by remember(member) { mutableStateOf(member.colorIndex) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.my_profile_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(32) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.profile_name_label)) },
                )
                OutlinedTextField(
                    value = avatar,
                    onValueChange = { avatar = it.take(8) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.profile_avatar_label)) },
                )
                OutlinedTextField(
                    value = familyRole,
                    onValueChange = { familyRole = it.take(24) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.profile_family_role_label)) },
                )
                Spacer(Modifier.height(Spacing.s))
                Text(
                    stringResource(R.string.profile_color_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row {
                    repeat(com.monthbird.app.hub.model.MemberProfile.COLOR_COUNT) { index ->
                        // One member per colour: a taken slot stays visible but
                        // is not selectable, so two people never share a colour
                        // (and the timeline never merges their columns).
                        val taken = index in usedColors && index != color
                        androidx.compose.foundation.layout.Box(
                            Modifier
                                .padding(end = Spacing.xs)
                                .size(28.dp)
                                .alpha(if (taken) 0.3f else 1f)
                                .background(
                                    com.monthbird.app.ui.feedColor(index),
                                    androidx.compose.foundation.shape.CircleShape,
                                )
                                .clickable(enabled = !taken) { if (!taken) color = index },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (color == index) {
                                Text(
                                    "✓",
                                    color = androidx.compose.ui.graphics.Color.White,
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (name.isNotBlank()) onSave(name.trim(), avatar.trim(), familyRole.trim(), color)
                }
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** The one copy; ControlExtrasSections uses it too (was a duplicated
 *  canAdminFor, which drifted is how it would have happened). */
internal fun canAdmin(st: DeviceStatus): Boolean =
    st.role == "owner" || st.role == "admin"

private fun canEdit(st: DeviceStatus): Boolean =
    canAdmin(st) || st.role == "editor"

@Composable
private fun MonthPreviewSection(st: DeviceStatus, vm: ControlViewModel) {
    val occurrences by vm.occurrences.collectAsState()
    var monthText by rememberSaveable { mutableStateOf(YearMonth.now().toString()) }
    val month = runCatching { YearMonth.parse(monthText) }.getOrDefault(YearMonth.now())
    val display = st.display
    val zone = display?.timezone?.takeIf { it.isNotBlank() }
        ?.let { runCatching { ZoneId.of(it) }.getOrNull() }
        ?: ZoneId.systemDefault()
    val prefs = DisplayPrefs(
        zone = zone,
        clock24 = display?.clock24 ?: true,
        firstDayOfWeek = DisplayPrefs.firstDay(display?.weekStart),
        tempUnit = display?.tempUnit ?: "C",
    )

    LaunchedEffect(month, st.unitId, display?.timezone) { vm.showMonth(month) }

    SettingsSection(
        title = stringResource(R.string.calendar_preview_title),
        icon = WallIcons.Calendar,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { monthText = month.minusMonths(1).toString() }) {
                Icon(
                    Icons.Filled.KeyboardArrowLeft,
                    contentDescription = stringResource(R.string.calendar_prev_month),
                )
            }
            Text(
                month.format(DateTimeFormatter.ofPattern("yyyy-MM")),
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleMedium,
            )
            IconButton(onClick = { monthText = month.plusMonths(1).toString() }) {
                Icon(
                    Icons.Filled.KeyboardArrowRight,
                    contentDescription = stringResource(R.string.calendar_next_month),
                )
            }
        }
        WeekdaysHeader(prefs.firstDayOfWeek)
        MonthGrid(
            showEventText = true,
            month = month,
            occurrences = occurrences,
            selected = LocalDate.now(zone),
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp),
            onSelect = {},
            today = LocalDate.now(zone),
            firstDay = prefs.firstDayOfWeek,
            onPrev = { monthText = month.minusMonths(1).toString() },
            onNext = { monthText = month.plusMonths(1).toString() },
            prefs = prefs,
        )
    }
}

@Composable
private fun CalendarSection(st: DeviceStatus, vm: ControlViewModel) {
    if (st.calendars.isEmpty()) return
    var sharing by remember { mutableStateOf<WallCalendar?>(null) }
    SettingsSection(title = stringResource(R.string.calendars_title), icon = WallIcons.Calendar) {
        val root = st.calendars.firstOrNull { it.isRoot }
        st.calendars
            .sortedWith(compareBy<WallCalendar> { if (it.isRoot) 0 else 1 }.thenBy { it.name })
            .forEach { cal ->
                val ownerName = cal.ownerFingerprint
                    ?.let { fp -> st.members.firstOrNull { it.fingerprint == fp }?.displayName }
                    ?: stringResource(R.string.calendar_owner_family)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = if (cal.isRoot) 0.dp else 16.dp, top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.foundation.layout.Box(
                        Modifier
                            .size(9.dp)
                            .background(
                                com.monthbird.app.ui.feedColor(cal.colorIndex),
                                androidx.compose.foundation.shape.CircleShape,
                            )
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (cal.isRoot) stringResource(R.string.calendar_owner_family) else cal.name,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            buildString {
                                append(ownerName)
                                append(" · ")
                                append(calendarAccessLabel(cal.access))
                                append(" · ")
                                append(
                                    stringResource(
                                        if (cal.onWall) R.string.calendar_on_wall
                                        else R.string.calendar_private
                                    )
                                )
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val mine = cal.ownerFingerprint != null &&
                        cal.ownerFingerprint == st.me?.fingerprint
                    if (!cal.isRoot && cal.canToggleVisibility && (mine || cal.canManage)) {
                        Switch(
                            checked = cal.onWall,
                            onCheckedChange = { vm.setCalendarVisibility(cal.id, it) },
                        )
                    }
                    if (!cal.isRoot && cal.canManage) {
                        TextButton(onClick = { sharing = cal }) {
                            Text(stringResource(R.string.calendar_share))
                        }
                        TextButton(onClick = { vm.unbindCalendar(cal.id) }) {
                            Text(stringResource(R.string.calendar_unbind))
                        }
                    }
                }
            }
        if (root == null || st.calendars.size == 1) {
            SectionHint(stringResource(R.string.feeds_no_feeds))
        } else if (st.calendars.any {
                it.canToggleVisibility &&
                    (it.ownerFingerprint == st.me?.fingerprint || it.canManage)
            }
        ) {
            SectionHint(stringResource(R.string.calendar_visibility_hint))
        }
    }

    sharing?.let { cal ->
        ShareCalendarDialog(
            calendar = cal,
            members = st.members,
            onDismiss = { sharing = null },
            onShare = { fp, access ->
                vm.shareCalendar(cal.id, fp, access)
                sharing = null
            },
        )
    }
}

@Composable
private fun calendarAccessLabel(access: String): String = stringResource(
    when (access) {
        "owner" -> R.string.calendar_access_owner
        "admin" -> R.string.calendar_access_admin
        "edit" -> R.string.calendar_access_edit
        else -> R.string.calendar_access_read
    }
)

@Composable
private fun ShareCalendarDialog(
    calendar: WallCalendar,
    members: List<WallMember>,
    onDismiss: () -> Unit,
    onShare: (String, String) -> Unit,
) {
    val candidates = members.filter { it.fingerprint != calendar.ownerFingerprint }
    var member by remember { mutableStateOf(candidates.firstOrNull()?.fingerprint.orEmpty()) }
    var access by remember { mutableStateOf("edit") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.share_calendar_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(calendar.name, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(Spacing.s))
                Text(
                    stringResource(R.string.share_member_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SettingChipRow(
                    options = candidates.map { ChipOption(it.fingerprint, it.displayName) },
                    selected = member,
                    onSelect = { member = it },
                )
                Text(
                    stringResource(R.string.share_access_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SettingChipRow(
                    options = listOf(
                        ChipOption("edit", stringResource(R.string.calendar_access_edit)),
                        ChipOption("read", stringResource(R.string.calendar_access_read)),
                    ),
                    selected = access,
                    onSelect = { access = it },
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = member.isNotBlank(),
                onClick = { if (member.isNotBlank()) onShare(member, access) },
            ) { Text(stringResource(R.string.calendar_share)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun DeviceSection(st: DeviceStatus, vm: ControlViewModel) {
    if (!canAdmin(st)) {
        SettingsSection(title = stringResource(R.string.device_section), icon = WallIcons.Device) {
            st.deviceName?.takeIf { it.isNotBlank() }?.let {
                SettingLabel(stringResource(R.string.wall_name_label))
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
            SectionHint(stringResource(R.string.role_read_only_admin))
        }
        return
    }
    var renaming by remember { mutableStateOf(false) }
    var nameDraft by remember(st.deviceName) { mutableStateOf(st.deviceName.orEmpty()) }
    val canManage = st.role == "owner" || st.role == "admin"
    SettingsSection(title = stringResource(R.string.device_section), icon = WallIcons.Device) {
        if (!st.deviceName.isNullOrBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    SettingLabel(stringResource(R.string.wall_name_label))
                    Text(st.deviceName, style = MaterialTheme.typography.bodyMedium)
                }
                if (canManage) {
                    TextButton(onClick = { renaming = true }) {
                        Text(stringResource(R.string.rename_wall))
                    }
                }
            }
        }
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
                ChipOption("timeline", stringResource(R.string.view_timeline)),
            ),
            selected = st.viewMode,
            onSelect = { vm.setViewMode(it) },
        )

        // Away from the LAN. A URL rather than host:port because a tunnel is
        // almost always https and may sit behind a path prefix; the LAN address
        // above is still tried first, so this only matters when the wall is not
        // on this network.
        var tunnelDraft by remember { mutableStateOf(vm.tunnelUrl().orEmpty()) }
        var tunnelBad by remember { mutableStateOf(false) }
        SettingLabel(stringResource(R.string.tunnel_title))
        Text(
            stringResource(R.string.tunnel_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = tunnelDraft,
                onValueChange = { tunnelDraft = it; tunnelBad = false },
                singleLine = true,
                isError = tunnelBad,
                placeholder = { Text(stringResource(R.string.tunnel_hint)) },
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = { tunnelBad = !vm.setTunnelUrl(tunnelDraft) },
                enabled = tunnelDraft != vm.tunnelUrl().orEmpty(),
            ) { Text(stringResource(R.string.save)) }
        }
        if (tunnelBad) {
            SectionHint(stringResource(R.string.tunnel_invalid))
        } else {
            SectionHint(stringResource(R.string.tunnel_lan_first))
        }
    }
    if (renaming) {
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.wall_name_label)) },
            text = {
                OutlinedTextField(
                    value = nameDraft,
                    onValueChange = { nameDraft = it.take(32) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.device_name_label)) },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (nameDraft.isNotBlank()) vm.renameWall(nameDraft)
                        renaming = false
                    }
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { renaming = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun ScreensaverSection(st: DeviceStatus, vm: ControlViewModel) {
    // One section, gated by enabled rather than branched into a read-only
    // shell: a viewer sees the values they cannot change (FEATURE_INVENTORY
    // §4.2 — the two branches were one component wearing two hats).
    val admin = canAdmin(st)
    SettingsSection(title = stringResource(R.string.screensaver_title), icon = WallIcons.Photos) {
        if (!admin) SectionHint(stringResource(R.string.role_read_only_admin))
        SettingSwitchRow(
            title = stringResource(R.string.screensaver_desc),
            checked = st.screensaver,
            onChange = { vm.setScreensaver(it) },
            enabled = admin,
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
                enabled = admin,
            )
            SettingLabel(stringResource(R.string.ss_interval))
            SettingChipRow(
                options = listOf(30, 60, 300, 600, 1800).map {
                    ChipOption(it, intervalLabel(it))
                },
                selected = st.screensaverIntervalS,
                onSelect = { vm.setScreensaverInterval(it) },
                enabled = admin,
            )
            SettingLabel(stringResource(R.string.ss_mode))
            SettingChipRow(
                options = listOf(
                    ChipOption("sequence", stringResource(R.string.ss_sequence)),
                    ChipOption("shuffle", stringResource(R.string.ss_shuffle)),
                ),
                selected = st.screensaverMode,
                onSelect = { vm.setScreensaverMode(it) },
                enabled = admin,
            )
        }
    }
}

/** Edge field names, in the order the stepper lists them. */
private val EDGE_KEYS = listOf("edge_left", "edge_top", "edge_right", "edge_bottom")

@Composable
private fun DisplaySection(st: DeviceStatus, vm: ControlViewModel) {
    st.display?.let { d ->
        // Single section, controls enabled-gated (FEATURE_INVENTORY §4.2):
        // a viewer sees current values with a hint, not an empty shell.
        val admin = canAdmin(st)
        SettingsSection(title = stringResource(R.string.display_language), icon = WallIcons.Sliders) {
            if (!admin) SectionHint(stringResource(R.string.role_read_only_admin))
            if (d.panelW > 0 && d.panelH > 0) {
                // Same ratio-locked mode list the wall shows, built from the
                // panel size it reports — the phone can resize the wall too.
                com.monthbird.app.ui.DisplaySizeChips(
                    panelWidthDp = d.panelW,
                    panelHeightDp = d.panelH,
                    uiScale = d.uiScale,
                    onChange = { if (admin) vm.setDisplay("ui_scale" to it) },
                )
            }
            SettingLabel(stringResource(R.string.edge_insets))
            com.monthbird.app.ui.EdgeInsetSteppers(
                values = d.edgeInsets,
                // A tap changes one edge, which the route overlays on the set
                // the wall already stored; a reset sends all four at once.
                onChange = { insets ->
                    if (insets.size != 4) {
                        vm.setEdgeInsets(emptyList())
                    } else {
                        val before = d.edgeInsets.takeIf { it.size == 4 }
                            ?: listOf(0, 0, 0, 0)
                        insets.forEachIndexed { index, value ->
                            if (before.getOrElse(index) { -1 } != value) {
                                vm.setDisplay(EDGE_KEYS[index] to value)
                            }
                        }
                    }
                },
            )
            SettingLabel(stringResource(R.string.clock))
            SettingChipRow(
                options = listOf(
                    ChipOption(true, stringResource(R.string.clock_24)),
                    ChipOption(false, stringResource(R.string.clock_12)),
                ),
                selected = d.clock24,
                onSelect = { vm.setDisplay("clock_24" to it) },
                enabled = admin,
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
                enabled = admin,
            )
            SettingLabel(stringResource(R.string.temperature))
            SettingChipRow(
                options = listOf(
                    ChipOption("C", stringResource(R.string.unit_c)),
                    ChipOption("F", stringResource(R.string.unit_f)),
                ),
                selected = d.tempUnit,
                onSelect = { vm.setDisplay("temp_unit" to it) },
                enabled = admin,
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
                enabled = admin,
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
                enabled = admin,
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
                TextButton(
                    onClick = { vm.setDisplay("timezone" to tz.trim()) },
                    enabled = admin,
                ) {
                    Text(stringResource(R.string.save))
                }
            }
        }
    }
}

@Composable
private fun FeedsSection(st: DeviceStatus, vm: ControlViewModel) {
    val admin = canAdmin(st)
    var adding by remember { mutableStateOf(false) }
    var pendingRemove by remember { mutableStateOf<WallSubscription?>(null) }
    SettingsSection(title = stringResource(R.string.feeds_title), icon = WallIcons.Calendar) {
        Row(verticalAlignment = Alignment.CenterVertically) {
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
                modifier = Modifier.weight(1f),
            )
            if (admin) {
                TextButton(onClick = { adding = true }) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.add_feed_cd))
                }
            }
        }

        if (st.subscriptions.isEmpty()) {
            SectionHint(stringResource(R.string.feeds_no_feeds))
        } else {
            controllerFeedGroups(st).forEach { group ->
                Row(
                    Modifier.padding(top = Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.foundation.layout.Box(
                        Modifier
                            .size(9.dp)
                            .background(
                                com.monthbird.app.ui.feedColor(group.colorIndex),
                                androidx.compose.foundation.shape.CircleShape,
                            )
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(group.ownerName, style = MaterialTheme.typography.labelLarge)
                    if (group.familyRole.isNotBlank()) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            group.familyRole,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                group.subscriptions.forEach { sub ->
                    Row(
                        Modifier.padding(start = 17.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            sub.name.ifBlank { sub.url },
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                        )
                        if (admin) {
                            IconButton(onClick = { pendingRemove = sub }) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = stringResource(R.string.remove_feed_cd),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (adding) {
        AddFeedDialog(
            members = st.members,
            onDismiss = { adding = false },
            onAdd = { url, name, owner ->
                vm.addFeed(url, owner, name)
                adding = false
            },
        )
    }
    pendingRemove?.let { sub ->
        AlertDialog(
            onDismissRequest = { pendingRemove = null },
            title = { Text(stringResource(R.string.remove_feed_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.remove_feed_body))
                    Spacer(Modifier.height(Spacing.s))
                    Text(sub.url, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.removeFeed(sub.id)
                    pendingRemove = null
                }) { Text(stringResource(R.string.remove)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemove = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

private data class ControllerFeedGroup(
    val ownerName: String,
    val familyRole: String,
    val colorIndex: Int,
    val subscriptions: List<WallSubscription>,
)

private fun controllerFeedGroups(st: DeviceStatus): List<ControllerFeedGroup> {
    val byOwner = st.subscriptions.groupBy { it.ownerFingerprint }
    val result = mutableListOf<ControllerFeedGroup>()
    st.members.forEach { member ->
        val owned = byOwner[member.fingerprint] ?: return@forEach
        result += ControllerFeedGroup(
            member.displayName,
            member.familyRole,
            member.colorIndex,
            owned,
        )
    }
    byOwner[null]?.let {
        result += ControllerFeedGroup(
            ownerName = "—",
            familyRole = "",
            colorIndex = it.firstOrNull()?.colorIndex ?: 0,
            subscriptions = it,
        )
    }
    byOwner.filterKeys { fp -> fp != null && st.members.none { it.fingerprint == fp } }
        .forEach { (fp, owned) ->
            result += ControllerFeedGroup(
                ownerName = owned.firstOrNull()?.ownerName?.ifBlank { fp ?: "—" } ?: "—",
                familyRole = "",
                colorIndex = owned.firstOrNull()?.colorIndex ?: 0,
                subscriptions = owned,
            )
        }
    return result
}

@Composable
private fun AddFeedDialog(
    members: List<WallMember>,
    onDismiss: () -> Unit,
    onAdd: (String, String, String?) -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    // "" = family/public; otherwise the owner fingerprint.
    var owner by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.add_feed_cd)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.ics_url_label)) },
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.feed_name_label)) },
                )
                Spacer(Modifier.height(Spacing.s))
                Text(
                    stringResource(R.string.feed_owner_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SettingChipRow(
                    options = listOf(ChipOption("", stringResource(R.string.feed_owner_family))) +
                        members.map { ChipOption(it.fingerprint, it.displayName) },
                    selected = owner,
                    onSelect = { owner = it },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (url.isNotBlank()) {
                        onAdd(url.trim(), name.trim(), owner.takeIf { it.isNotBlank() })
                    }
                }
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun PhotoSection(st: DeviceStatus, vm: ControlViewModel) {
    val admin = canAdmin(st)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let(vm::uploadPhoto)
    }
    // A phone with no DocumentsUI would crash on launch; one with a picker but
    // no grant fails inside the system UI, which is the user's to fix. Only the
    // first case is ours to prevent.
    val context = androidx.compose.ui.platform.LocalContext.current
    val canPick = androidx.compose.runtime.remember(context) {
        com.monthbird.app.data.Capabilities.hasImagePicker(context)
    }
    SettingsSection(title = stringResource(R.string.photo_push_title), icon = WallIcons.Photos) {
        if (!admin) SectionHint(stringResource(R.string.role_read_only_admin))
        SectionHint(pluralStringResource(R.plurals.photo_count, st.screensaverPhotos, st.screensaverPhotos))
        TextButton(
            onClick = { picker.launch("image/*") },
            enabled = canPick && admin,
        ) {
            Text(stringResource(R.string.send_photo))
        }
        if (!canPick) SectionHint(stringResource(R.string.capability_no_image_picker))
    }
}

@Composable
private fun EventsSection(st: DeviceStatus, vm: ControlViewModel) {
    if (!canEdit(st)) {
        SettingsSection(title = stringResource(R.string.events_title), icon = WallIcons.Calendar) {
            SectionHint(stringResource(R.string.role_read_only_edit))
        }
        return
    }
    var title by remember { mutableStateOf("") }
    var dateText by remember { mutableStateOf(LocalDate.now().toString()) }
    var timeText by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(LocalEventKind.EVENT) }
    var calendarId by remember { mutableStateOf(com.monthbird.app.hub.model.CalendarNode.ROOT_ID) }

    // Only local calendars the caller may write to. This is where a private
    // calendar becomes usable: the event lands on the calendar the user picks.
    val writableCalendars = st.calendars.filter { cal ->
        cal.kind == "local" && cal.access in setOf("owner", "admin", "edit")
    }
    val selectedCalendar = writableCalendars.firstOrNull { it.id == calendarId }
        ?: writableCalendars.firstOrNull()
    val effectiveCalendarId = selectedCalendar?.id
        ?: com.monthbird.app.hub.model.CalendarNode.ROOT_ID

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
                            val cal = st.calendars.firstOrNull { it.id == event.calendarId }
                            if (cal != null && !cal.isRoot) {
                                append(" · ").append(cal.name)
                                if (!cal.onWall) {
                                    append(" · ").append(
                                        stringResource(R.string.calendar_private)
                                    )
                                }
                            }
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

        if (writableCalendars.size > 1) {
            Text(
                stringResource(R.string.event_calendar_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SettingChipRow(
                options = writableCalendars.map { cal ->
                    val name = if (cal.isRoot) {
                        stringResource(R.string.calendar_owner_family)
                    } else cal.name
                    ChipOption(
                        cal.id,
                        if (cal.onWall) name
                        else "$name · ${stringResource(R.string.calendar_private)}",
                    )
                },
                selected = effectiveCalendarId,
                onSelect = { calendarId = it },
            )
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
                        colorIndex = selectedCalendar?.colorIndex ?: kind.ordinal,
                        calendarId = effectiveCalendarId,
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
private fun MessageSection(
    st: DeviceStatus,
    note: String,
    onNote: (String) -> Unit,
    vm: ControlViewModel,
) {
    if (!canEdit(st)) {
        SettingsSection(title = stringResource(R.string.message_board), icon = WallIcons.Message) {
            SectionHint(stringResource(R.string.role_read_only_edit))
        }
        return
    }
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
