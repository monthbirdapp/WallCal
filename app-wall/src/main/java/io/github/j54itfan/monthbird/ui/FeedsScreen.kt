package io.github.monthbirdapp.monthbird.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.monthbirdapp.monthbird.R
import io.github.monthbirdapp.monthbird.ui.theme.Spacing
import io.github.monthbirdapp.monthbird.data.SettingsStore
import io.github.monthbirdapp.monthbird.ui.theme.Skin
import java.time.Instant
import java.time.format.DateTimeFormatter
import io.github.monthbirdapp.monthbird.ui.icons.WallIcons

/** Calendar subscriptions + sync status. */
@Composable
fun FeedsScreen(vm: MonthbirdViewModel) {
    val feeds by vm.feeds.collectAsState()
    val feedErrors by vm.feedErrors.collectAsState()
    val lastSync by vm.lastSync.collectAsState()
    val refreshing by vm.refreshing.collectAsState()
    val displayZone by vm.displayPrefs.collectAsState()
    var newUrl by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<String?>(null) }

    SettingsSection(title = stringResource(R.string.feeds_title), icon = WallIcons.Calendar) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (lastSync == 0L) stringResource(R.string.feeds_never_synced) else
                    stringResource(
                        R.string.feeds_last_sync,
                        DateTimeFormatter.ofPattern("yyyy-MM-dd ").withZone(displayZone.zone)
                            .format(Instant.ofEpochMilli(lastSync)) + displayZone.timeText(
                            java.time.LocalDateTime.ofInstant(Instant.ofEpochMilli(lastSync), displayZone.zone))
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { vm.refresh() }, enabled = !refreshing) {
                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (refreshing) stringResource(R.string.refreshing) else stringResource(R.string.refresh_now))
            }
        }
        if (feedErrors.isNotEmpty()) {
            Text(
                stringResource(
                    if (feedErrors.size > 1) R.string.feeds_sync_problem_many
                    else R.string.feeds_sync_problem_one
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = newUrl,
                onValueChange = { newUrl = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text(stringResource(R.string.ics_url_label)) },
            )
            IconButton(
                onClick = {
                    if (newUrl.isNotBlank()) {
                        vm.addFeed(newUrl)
                        newUrl = ""
                    }
                }
            ) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.add_feed_cd))
            }
        }
        if (feeds.isEmpty()) {
            SectionHint(stringResource(R.string.feeds_no_feeds))
        } else {
            // Plain column: the page already scrolls, and a fixed-height
            // LazyColumn clipped the last subscription.
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                feeds.forEachIndexed { index, feed ->
                    Column(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .size(8.dp)
                                    .background(feedColor(index), CircleShape)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                feed,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                            )
                            IconButton(onClick = { pendingDelete = feed }) {
                                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.remove_feed_cd))
                            }
                        }
                        feedErrors[feed]?.let { error ->
                            Text(
                                error,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }
    }

    // A secret ICS address cannot be recovered once removed — confirm first.
    pendingDelete?.let { url ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.remove_feed_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.remove_feed_body))
                    Spacer(Modifier.height(Spacing.s))
                    Text(url, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.removeFeed(url)
                    pendingDelete = null
                }) { Text(stringResource(R.string.remove)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/** Device controls: screen behaviour, brightness, skin. */
@Composable
fun DeviceSection(vm: MonthbirdViewModel) {
    val keepScreenOn by vm.keepScreenOn.collectAsState()
    val brightness by vm.brightness.collectAsState()
    val skin by vm.skin.collectAsState()

    SettingsSection(title = stringResource(R.string.device_section), icon = WallIcons.Device) {
        SettingSwitchRow(
            title = stringResource(R.string.keep_screen_on),
            checked = keepScreenOn,
            onChange = { vm.setKeepScreenOn(it) },
        )
        SettingLabel(stringResource(R.string.brightness))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Slider(
                value = brightness.toFloat(),
                onValueChange = { vm.setBrightness(it.toInt()) },
                valueRange = SettingsStore.MIN_BRIGHTNESS.toFloat()..SettingsStore.MAX_BRIGHTNESS.toFloat(),
                modifier = Modifier.weight(1f),
            )
            Text(
                "$brightness%",
                modifier = Modifier.width(48.dp),
                textAlign = TextAlign.End,
            )
        }
        SettingLabel(stringResource(R.string.skin))
        SettingChipRow(
            options = listOf(
                ChipOption(Skin.CLASSIC, stringResource(R.string.skin_classic)),
                ChipOption(Skin.MONO, stringResource(R.string.skin_mono)),
            ),
            selected = Skin.entries.firstOrNull { it.name.equals(skin, true) } ?: Skin.CLASSIC,
            onSelect = { vm.setSkin(it.name.lowercase()) },
        )
    }
}
