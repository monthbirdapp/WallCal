package io.github.monthbirdapp.wallcal.ui

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.monthbirdapp.wallcal.R
import io.github.monthbirdapp.wallcal.data.WeatherStore
import io.github.monthbirdapp.wallcal.ui.theme.Spacing
import kotlinx.coroutines.launch
import java.io.File

/** Weather location card: city search via Open-Meteo geocoding, tap to select. */
@Composable
fun WeatherCard(vm: WallCalViewModel) {
    val city by vm.weatherCity.collectAsState()
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<WeatherStore.CityHit>>(emptyList()) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val context = LocalContext.current
    val weather = remember(context) { WeatherStore.get(context) }

    Card(Modifier.fillMaxWidth().padding(horizontal = Spacing.l)) {
        Column(Modifier.padding(Spacing.l)) {
            Text(stringResource(R.string.weather), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(Spacing.s))
            if (city.isBlank()) {
                Text(
                    stringResource(R.string.weather_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    stringResource(R.string.weather_showing, city),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { vm.setWeatherLocation("", 0.0, 0.0) }) { Text(stringResource(R.string.clear)) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        scope.launch { hits = weather.searchCity(query) }
                    },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text(stringResource(R.string.city_name)) },
                )
            }
            hits.forEach { hit ->
                TextButton(onClick = {
                    vm.setWeatherLocation(hit.name, hit.lat, hit.lon)
                    hits = emptyList(); query = ""
                }) {
                    Text("${hit.name}  (${hit.region})")
                }
            }
        }
    }
}

/** Photo screensaver card: toggle + image picker (multi-select, copied to app storage). */
@Composable
fun ScreensaverCard(vm: WallCalViewModel) {
    val context = LocalContext.current
    val enabled by vm.screensaver.collectAsState()
    val photoCount = remember { mutableStateOf(countPhotos(context)) }
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            val dir = File(context.filesDir, "screensaver").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            uris.forEachIndexed { i, uri ->
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        File(dir, "photo_%03d.jpg".format(i)).outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                }
            }
            photoCount.value = countPhotos(context)
        }
    }

    Card(Modifier.fillMaxWidth().padding(horizontal = Spacing.l)) {
        Column(Modifier.padding(Spacing.l)) {
            Text(stringResource(R.string.screensaver_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(Spacing.s))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (photoCount.value == 0) stringResource(R.string.no_photos)
                    else stringResource(R.string.photo_count, photoCount.value),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = {
                    picker.launch(arrayOf("image/*"))
                }) { Text(stringResource(R.string.choose_photos)) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.screensaver_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = { vm.setScreensaver(it) },
                )
            }
        }
    }
}

private fun countPhotos(context: Context): Int =
    File(context.filesDir, "screensaver").listFiles()?.size ?: 0

/** Message board: phone controllers post notes; they show on the screensaver. */
@Composable
fun MessagesSection(vm: WallCalViewModel) {
    val messages by vm.messages.collectAsState()
    var text by remember { mutableStateOf("") }

    Card(Modifier.fillMaxWidth().padding(horizontal = Spacing.l)) {
        Column(Modifier.padding(Spacing.l)) {
            Text(stringResource(R.string.message_board), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(Spacing.s))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text(stringResource(R.string.write_note)) },
                )
                TextButton(
                    onClick = { vm.postMessage(text); text = "" },
                    enabled = text.isNotBlank(),
                ) { Text(stringResource(R.string.post)) }
            }
            if (messages.isEmpty()) {
                Text(
                    stringResource(R.string.notes_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                messages.take(5).forEach { (msg, at) ->
                    Text(
                        "✉ $msg",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                }
            }
        }
    }
}
