package io.github.monthbirdapp.wallcal.control

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.monthbirdapp.wallcal.R

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun ControlScreen(vm: ControlViewModel = viewModel()) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { vm.startDiscovery(context) }

    val devices by vm.devices.collectAsState()
    val boundDevices by vm.boundDevices.collectAsState()
    val selected by vm.selected.collectAsState()
    val status by vm.status.collectAsState()
    val message by vm.message.collectAsState()
    var newUrl by remember { mutableStateOf("") }
    var manualHost by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }

    // QR pairing: scan the code shown on the wall unit's Settings tab.
    val scanPrompt = stringResource(R.string.scan_prompt)
    val scanLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        com.journeyapps.barcodescanner.ScanContract()
    ) { result ->
        val pair = result.contents?.let { PairInfo.parse(it) }
        if (pair != null) vm.bind(pair.host, pair.port)
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.control_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { vm.clearRole() }) { Text(stringResource(R.string.change_role)) }
        }
        Spacer(Modifier.height(4.dp))
        message?.let {
            Text(it, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
        }

        if (selected == null) {
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.your_units),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = {
                    scanLauncher.launch(
                        com.journeyapps.barcodescanner.ScanOptions().apply {
                            setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
                            setPrompt(scanPrompt)
                            setBeepEnabled(false)
                        }
                    )
                }) { Text(stringResource(R.string.scan_qr)) }
            }
            LazyColumn(Modifier.weight(1f)) {
                items(boundDevices) { device ->
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        onClick = { vm.select(device) },
                    ) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(device.name, style = MaterialTheme.typography.titleMedium)
                                Text("${device.host}:${device.port}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { vm.unbind(device) }) {
                                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.unbind_cd))
                            }
                        }
                    }
                }
                val discoveredOnly = devices.filter { d ->
                    boundDevices.none { it.host == d.host && it.port == d.port }
                }
                if (discoveredOnly.isNotEmpty()) {
                    item {
                        Text(
                            stringResource(R.string.discovered_on_network),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    items(discoveredOnly) { device ->
                        Card(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            onClick = { vm.bind(device.host, device.port, device.name) },
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text(device.name, style = MaterialTheme.typography.titleMedium)
                                Text("${device.host}:${device.port}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }

            // mDNS is unreliable on some devices/cloud images — manual connect fallback.
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = manualHost,
                    onValueChange = { manualHost = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text(stringResource(R.string.manual_ip)) },
                )
                TextButton(onClick = { vm.connectTo(manualHost, ControlViewModel.DEFAULT_PORT) }) {
                    Text(stringResource(R.string.connect))
                }
            }
        } else {
            val device = selected!!
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { vm.clearSelection() }) { Text(stringResource(R.string.devices)) }
                Text(device.name, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.width(12.dp))
                TextButton(onClick = { vm.triggerRefresh() }) {
                    Icon(Icons.Filled.Refresh, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.refresh_now))
                }
            }

            val st = status
            if (st == null) {
                Text(stringResource(R.string.loading_status), style = MaterialTheme.typography.bodyMedium)
            } else {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.keep_screen_on), modifier = Modifier.weight(1f))
                    Switch(
                        checked = st.keepScreenOn,
                        onCheckedChange = { vm.setKeepScreenOn(it) },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.brightness), modifier = Modifier.width(110.dp))
                    Slider(
                        value = st.brightness.toFloat(),
                        onValueChange = { vm.setBrightness(it.toInt()) },
                        valueRange = 10f..100f,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "${st.brightness}%",
                        modifier = Modifier.width(48.dp),
                        textAlign = TextAlign.End,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.reminders), modifier = Modifier.weight(1f))
                    Switch(
                        checked = st.remindersEnabled,
                        onCheckedChange = { vm.setReminders(it) },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.view), modifier = Modifier.width(110.dp))
                    listOf("month" to R.string.view_month, "week" to R.string.view_week).forEach { (mode, labelRes) ->
                        val active = st.viewMode == mode
                        TextButton(onClick = { vm.setViewMode(mode) }) {
                            Text(
                                stringResource(labelRes),
                                color = if (active) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                st.display?.let { d ->
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.display_language), style = MaterialTheme.typography.titleSmall)

                    ChipRowHorizontal {
                        listOf(true to R.string.clock_24, false to R.string.clock_12).forEach { (is24, label) ->
                            FilterChip(
                                selected = d.clock24 == is24,
                                onClick = { vm.setDisplay("clock_24" to is24) },
                                label = { Text(stringResource(label)) },
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                    }
                    ChipRowHorizontal {
                        listOf("" to R.string.week_locale, "monday" to R.string.week_monday, "sunday" to R.string.week_sunday).forEach { (tag, label) ->
                            FilterChip(
                                selected = d.weekStart == tag,
                                onClick = { vm.setDisplay("week_start" to tag) },
                                label = { Text(stringResource(label)) },
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                    }
                    ChipRowHorizontal {
                        listOf("C" to "°C", "F" to "°F").forEach { (unit, label) ->
                            FilterChip(
                                selected = d.tempUnit == unit,
                                onClick = { vm.setDisplay("temp_unit" to unit) },
                                label = { Text(label) },
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                    }
                    ChipRowHorizontal {
                        listOf("0.85" to R.string.font_small, "1.0" to R.string.font_standard,
                            "1.15" to R.string.font_large, "1.3" to R.string.font_xl).forEach { (scale, label) ->
                            FilterChip(
                                selected = d.fontScale == scale,
                                onClick = { vm.setDisplay("font_scale" to scale) },
                                label = { Text(stringResource(label)) },
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                    }
                    ChipRowHorizontal {
                        listOf("" to R.string.lang_system, "en" to R.string.lang_en, "zh-CN" to R.string.lang_zh).forEach { (tag, label) ->
                            FilterChip(
                                selected = d.language == tag,
                                onClick = { vm.setDisplay("language" to tag) },
                                label = { Text(stringResource(label)) },
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                    }
                    var tz by remember(d.timezone) { mutableStateOf(d.timezone) }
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

                Spacer(Modifier.height(12.dp))

                Text(stringResource(R.string.feeds_title), style = MaterialTheme.typography.titleSmall)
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
                Spacer(Modifier.height(8.dp))

                LazyColumn(Modifier.weight(1f)) {
                    items(st.feeds) { feed ->
                        Row(verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Text(feed, style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f), maxLines = 2)
                            IconButton(onClick = { vm.removeFeed(feed) }) {
                                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.remove_feed_cd))
                            }
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newUrl,
                        onValueChange = { newUrl = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text(stringResource(R.string.ics_url_label)) },
                    )
                    IconButton(
                        onClick = { vm.addFeed(newUrl); newUrl = "" },
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.add_feed_cd))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text(stringResource(R.string.write_note)) },
                    )
                    IconButton(
                        onClick = { vm.sendMessage(note); note = "" },
                        enabled = note.isNotBlank(),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.send_note))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.revision, st.revision),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ChipRowHorizontal(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), content = content)
}
