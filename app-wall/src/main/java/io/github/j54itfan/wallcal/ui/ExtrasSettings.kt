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
import androidx.compose.ui.unit.dp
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
            Text("Weather", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(Spacing.s))
            if (city.isBlank()) {
                Text(
                    "Search a city for the screensaver's weather line (Open-Meteo, free).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    "Showing weather for $city",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { vm.setWeatherLocation("", 0.0, 0.0) }) { Text("Clear") }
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
                    label = { Text("City name") },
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
            Text("Photo screensaver", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(Spacing.s))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (photoCount.value == 0) "No photos yet" else "${photoCount.value} photo(s)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = {
                    picker.launch(arrayOf("image/*"))
                }) { Text("Choose photos") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Show photos with clock and weather instead of the calendar",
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
            Text("Message board", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(Spacing.s))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("Write a note for the wall") },
                )
                TextButton(
                    onClick = { vm.postMessage(text); text = "" },
                    enabled = text.isNotBlank(),
                ) { Text("Post") }
            }
            if (messages.isEmpty()) {
                Text(
                    "Notes from phone controllers appear here and on the screensaver.",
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
