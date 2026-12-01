package io.github.monthbirdapp.wallcal.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import io.github.monthbirdapp.wallcal.R
import io.github.monthbirdapp.wallcal.data.SettingsStore
import io.github.monthbirdapp.wallcal.ui.theme.Skin
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun FeedsScreen(vm: WallCalViewModel) {
    val feeds by vm.feeds.collectAsState()
    val feedErrors by vm.feedErrors.collectAsState()
    val keepScreenOn by vm.keepScreenOn.collectAsState()
    val lastSync by vm.lastSync.collectAsState()
    val refreshing by vm.refreshing.collectAsState()
    val brightness by vm.brightness.collectAsState()
    val skin by vm.skin.collectAsState()
    val displayZone by vm.displayPrefs.collectAsState()
    var newUrl by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().padding(16.dp)) {

        Text(stringResource(R.string.feeds_title), style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(4.dp))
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
        )
        if (feedErrors.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(
                    if (feedErrors.size > 1) R.string.feeds_sync_problem_many
                    else R.string.feeds_sync_problem_one
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Spacer(Modifier.height(12.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = newUrl,
                onValueChange = { newUrl = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text(stringResource(R.string.ics_url_label)) },
            )
            Spacer(Modifier.width(8.dp))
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

        Spacer(Modifier.height(12.dp))

        if (feeds.isEmpty()) {
            Text(
                stringResource(R.string.feeds_no_feeds),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LazyColumn(Modifier.weight(1f)) {
                items(feeds.size) { index ->
                    val feed = feeds[index]
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .size(8.dp)
                                    .background(feedColor(index), CircleShape)
                            )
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

        Spacer(Modifier.height(12.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.refresh() }, enabled = !refreshing) {
                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.refresh_now))
            }
            Text(
                if (refreshing) stringResource(R.string.refreshing) else stringResource(R.string.refresh_now),
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.keep_screen_on), modifier = Modifier.weight(1f))
            Switch(checked = keepScreenOn, onCheckedChange = { vm.setKeepScreenOn(it) })
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.brightness), modifier = Modifier.width(110.dp))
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

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.skin), modifier = Modifier.width(110.dp))
            listOf(
                io.github.monthbirdapp.wallcal.ui.theme.Skin.CLASSIC,
                io.github.monthbirdapp.wallcal.ui.theme.Skin.MONO,
            ).forEach { s ->
                Text(
                    stringResource(if (s == Skin.MONO) R.string.skin_mono else R.string.skin_classic),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (s.name == skin) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clickable { vm.setSkin(s.name.lowercase()) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
    }
}
