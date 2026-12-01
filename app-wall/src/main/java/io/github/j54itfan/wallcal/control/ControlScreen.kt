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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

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
    val scanLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        com.journeyapps.barcodescanner.ScanContract()
    ) { result ->
        val pair = result.contents?.let { PairInfo.parse(it) }
        if (pair != null) vm.bind(pair.host, pair.port)
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {

        Text("WallCal Control", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(4.dp))
        message?.let {
            Text(it, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
        }

        if (selected == null) {
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Your wall units",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = {
                    scanLauncher.launch(
                        com.journeyapps.barcodescanner.ScanOptions().apply {
                            setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
                            setPrompt("Scan the QR code on the wall unit")
                            setBeepEnabled(false)
                        }
                    )
                }) { Text("Scan QR code") }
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
                                Icon(Icons.Filled.Delete, contentDescription = "Unbind")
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
                            "Discovered on this network",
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
                    label = { Text("Wall unit IP (manual)") },
                )
                TextButton(onClick = { vm.connectTo(manualHost, ControlViewModel.DEFAULT_PORT) }) {
                    Text("Connect")
                }
            }
        } else {
            val device = selected!!
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { vm.clearSelection() }) { Text("Devices") }
                Text(device.name, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.width(12.dp))
                TextButton(onClick = { vm.triggerRefresh() }) {
                    Icon(Icons.Filled.Refresh, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Refresh now")
                }
            }

            val st = status
            if (st == null) {
                Text("Loading status…", style = MaterialTheme.typography.bodyMedium)
            } else {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Keep screen on", modifier = Modifier.weight(1f))
                    Switch(
                        checked = st.keepScreenOn,
                        onCheckedChange = { vm.setKeepScreenOn(it) },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Brightness", modifier = Modifier.width(110.dp))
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
                    Text("Reminders", modifier = Modifier.weight(1f))
                    Switch(
                        checked = st.remindersEnabled,
                        onCheckedChange = { vm.setReminders(it) },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("View", modifier = Modifier.width(110.dp))
                    listOf("month", "week").forEach { mode ->
                        val active = st.viewMode == mode
                        TextButton(onClick = { vm.setViewMode(mode) }) {
                            Text(
                                mode.replaceFirstChar { it.uppercase() },
                                color = if (active) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))

                Text("Calendar subscriptions", style = MaterialTheme.typography.titleSmall)
                Text(
                    if (st.lastSync == 0L) "Never synced" else "Last sync: " +
                        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                            .withZone(ZoneId.systemDefault())
                            .format(Instant.ofEpochMilli(st.lastSync)),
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
                                Icon(Icons.Filled.Delete, contentDescription = "Remove feed")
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
                        label = { Text("ICS / iCal URL") },
                    )
                    IconButton(
                        onClick = { vm.addFeed(newUrl); newUrl = "" },
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "Add feed")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text("Leave a note on the wall") },
                    )
                    IconButton(
                        onClick = { vm.sendMessage(note); note = "" },
                        enabled = note.isNotBlank(),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "Send note")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "revision ${st.revision}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
