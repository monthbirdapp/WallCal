package com.monthbird.app.ui

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.monthbird.app.R
import com.monthbird.app.data.WeatherStore
import com.monthbird.app.ui.theme.Spacing
import kotlinx.coroutines.launch
import java.io.File
import com.monthbird.app.ui.icons.WallIcons

/** Weather location card: city search via Open-Meteo geocoding, tap to select. */
@Composable
fun WeatherCard(vm: MonthbirdViewModel) {
    val city by vm.weatherCity.collectAsState()
    val autoLocation by vm.autoLocation.collectAsState()
    val cityFromNetwork by vm.weatherFromNetwork.collectAsState()
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<WeatherStore.CityHit>>(emptyList()) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val weather = remember(context) { WeatherStore.get(context) }

    SettingsSection(title = stringResource(R.string.weather), icon = WallIcons.Weather) {
        // The switch is the alternative to the search field below it, so it
        // comes first: someone who does not want to type a city should not have
        // to read the search box to discover there is a choice.
        SettingSwitchRow(
            title = stringResource(R.string.auto_location),
            checked = autoLocation,
            onChange = { vm.setAutoLocation(it) },
            description = when {
                !autoLocation -> stringResource(R.string.auto_location_desc)
                city.isNotBlank() && !cityFromNetwork ->
                    stringResource(R.string.auto_location_manual_wins, city)
                city.isNotBlank() ->
                    stringResource(R.string.auto_location_network_set, city)
                else -> stringResource(R.string.auto_location_desc)
            },
        )
        if (city.isBlank()) {
            SectionHint(stringResource(R.string.weather_hint))
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.weather_showing, city),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { vm.setWeatherLocation("", 0.0, 0.0) }) {
                    Text(stringResource(R.string.clear))
                }
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = {
                query = it
                scope.launch { hits = weather.searchCity(query) }
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(stringResource(R.string.city_name)) },
        )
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

/** Photo screensaver: enable switch; slideshow settings unlock when enabled.
 *  Photos and interval/mode persist, so re-enabling reuses the last setup. */
@Composable
fun ScreensaverCard(vm: MonthbirdViewModel) {
    val context = LocalContext.current
    val enabled by vm.screensaver.collectAsState()
    val interval by vm.ssInterval.collectAsState()
    val mode by vm.ssMode.collectAsState()
    val idleMin by vm.ssIdleMin.collectAsState()
    var photoCount by remember { mutableIntStateOf(countPhotos(context)) }
    // A kiosk image can ship without DocumentsUI, and an unguarded launch then
    // throws ActivityNotFoundException — a crash from tapping a button that
    // looked available. Checked once per composition; the answer cannot change
    // while the app runs.
    val canPick = remember(context) { com.monthbird.app.data.Capabilities.hasDocumentPicker(context) }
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
            photoCount = countPhotos(context)
        }
    }

    SettingsSection(title = stringResource(R.string.screensaver_title), icon = WallIcons.Photos) {
        SettingSwitchRow(
            title = stringResource(R.string.screensaver_desc),
            checked = enabled,
            onChange = { vm.setScreensaver(it) },
        )
        if (enabled) {
            // Slideshow setup is editable only while the screensaver is on;
            // it is persisted and reused next time it is enabled.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (photoCount == 0) stringResource(R.string.no_photos)
                    else androidx.compose.ui.res.pluralStringResource(
                        R.plurals.photo_count, photoCount, photoCount
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { picker.launch(arrayOf("image/*")) },
                    // Disabled, not hidden: a control that vanishes looks like a
                    // bug or a different app, and the person cannot tell whether
                    // they are missing a setting.
                    enabled = canPick,
                ) {
                    Text(stringResource(R.string.choose_photos))
                }
            }
            if (!canPick) {
                // "Unsupported" is a fact about this device; nothing the user
                // can grant will change it. Saying so is the difference between
                // a deliberate limitation and a broken button.
                SectionHint(stringResource(R.string.capability_no_document_picker))
            }
            SettingLabel(stringResource(R.string.ss_idle))
            SettingChipRow(
                options = listOf(1, 3, 5, 10, 15).map { ChipOption(it, minutesLabel(it)) },
                selected = idleMin,
                onSelect = { vm.setSsIdleMin(it) },
            )
            SettingLabel(stringResource(R.string.ss_interval))
            SettingChipRow(
                options = SLIDE_INTERVALS.map { ChipOption(it, intervalLabel(it)) },
                selected = interval,
                onSelect = { vm.setSsInterval(it) },
            )
            SettingLabel(stringResource(R.string.ss_mode))
            SettingChipRow(
                options = listOf(
                    ChipOption("sequence", stringResource(R.string.ss_sequence)),
                    ChipOption("shuffle", stringResource(R.string.ss_shuffle)),
                ),
                selected = mode,
                onSelect = { vm.setSsMode(it) },
            )

            // Video, from the optional media module. A section of its own
            // because it is a different promise: photos are always available,
            // video depends on a decoder the panel may not have. Disabled with a
            // reason rather than hidden, so a missing switch never reads as a
            // missing feature.
            val hasDecoder = remember { vm.hasVideoDecoder }
            VideoScreensaverSettings(vm, hasDecoder)
        } else {
            SectionHint(stringResource(R.string.ss_disabled_hint))
        }
    }
}

/**
 * Video clips in the screensaver.
 *
 * Kept to one switch plus a count on purpose. There is no per-clip list, no
 * reordering and no thumbnails: the wall is a photo frame, and the files live in
 * a folder the controller can fill. Anything more is a media manager the product
 * is not.
 */
@Composable
private fun VideoScreensaverSettings(vm: MonthbirdViewModel, hasDecoder: Boolean) {
    val context = LocalContext.current
    val on by vm.ssVideo.collectAsState()
    var clipCount by remember {
        mutableIntStateOf(
            com.monthbird.app.media.ClipPlayer.clipsIn(
                File(context.filesDir, "screensaver/media")
            ).size
        )
    }
    val canPick = remember(context) {
        com.monthbird.app.data.Capabilities.hasDocumentPicker(context)
    }
    // A panel that cannot decode locally can still play remote frames, so the
    // switch is enabled in either case: a local decoder *or* a transcoder
    // address. Disabling it before the address is typed would make the feature
    // look impossible instead of unconfigured.
    val transcodeHost by vm.ssTranscodeFrom.collectAsState()
    val usable = hasDecoder || transcodeHost.isNotBlank()
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            val dir = File(context.filesDir, "screensaver/media").apply { mkdirs() }
            uris.forEach { uri ->
                runCatching {
                    val name = com.monthbird.app.media.ClipPlayer.nameOf(context, uri)
                    val kind = com.monthbird.app.media.Media.Admission.kindOf(name)
                    if (kind == com.monthbird.app.media.Media.Clip.Kind.UNKNOWN) return@forEach
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        File(dir, name).outputStream().use { output -> input.copyTo(output) }
                    }
                }
            }
            clipCount = com.monthbird.app.media.ClipPlayer.clipsIn(dir).size
        }
    }

    SettingSwitchRow(
        title = stringResource(R.string.ss_video),
        checked = on,
        enabled = usable,
        onChange = { vm.setSsVideo(it) },
        description = when {
            hasDecoder -> stringResource(R.string.ss_video_desc)
            transcodeHost.isNotBlank() ->
                stringResource(R.string.ss_video_desc_remote, transcodeHost)
            else -> stringResource(R.string.ss_video_no_decoder)
        },
    )
    if (on && hasDecoder) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (clipCount == 0) stringResource(R.string.ss_video_none)
                else stringResource(R.string.ss_video_count, clipCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { picker.launch(arrayOf("video/*", "image/*")) }, enabled = canPick) {
                Text(stringResource(R.string.ss_video_add))
            }
        }
    }

    // A panel with no H.264 decoder is not out of options: another machine on
    // the same network can decode and send frames. This is experimental, and
    // says so — playback depends on the transcoder, the link and the clip, and
    // promising otherwise would produce support requests the setting cannot
    // satisfy.
    if (!hasDecoder) {
        TranscodeRow(vm)
    }
}

/**
 * "Get frames from another device on this network."
 *
 * A free-text host rather than a device picker, because the capable machine is
 * whichever one is awake and running the app; a picker would have to enumerate
 * mDNS (unreliable on several panels, per AGENTS.md #8) and would break the
 * moment that device was re-paired. A host:port typed once is honest about what
 * it is.
 */
@Composable
private fun TranscodeRow(vm: MonthbirdViewModel) {
    val current by vm.ssTranscodeFrom.collectAsState()
    var editing by remember { mutableStateOf(false) }
    var draft by remember(current) { mutableStateOf(current) }

    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.ss_transcode_title),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    if (current.isBlank()) stringResource(R.string.ss_transcode_off)
                    else stringResource(R.string.ss_transcode_on, current),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { editing = !editing }) {
                Text(stringResource(if (editing) R.string.cancel else R.string.ss_transcode_edit))
            }
        }
        if (editing) {
            androidx.compose.material3.OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                singleLine = true,
                label = { Text(stringResource(R.string.ss_transcode_label)) },
                placeholder = { Text("192.168.1.20") },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { draft = ""; vm.setSsTranscodeFrom(""); editing = false }) {
                    Text(stringResource(R.string.ss_transcode_clear))
                }
                TextButton(onClick = { vm.setSsTranscodeFrom(draft); editing = false }) {
                    Text(stringResource(R.string.save))
                }
            }
            Text(
                stringResource(R.string.ss_transcode_experimental),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Slide interval choices, in seconds. Labels come from resources. */
private val SLIDE_INTERVALS = listOf(30, 60, 300, 600, 1800)

/**
 * Sleep: the wall goes dark after a long idle.
 *
 * Deliberately next to the screensaver and deliberately separate. A
 * screensaver shows photos for a room with people in it; sleep is for the hours
 * when nobody is there, so the panel stops glowing in a bedroom. It wakes on
 * touch — the only signal that someone is standing in front of it.
 */
@Composable
fun SleepCard(vm: MonthbirdViewModel) {
    val enabled by vm.sleepEnabled.collectAsState()
    val afterMin by vm.sleepAfterMin.collectAsState()
    val level by vm.sleepBrightness.collectAsState()

    SettingsSection(title = stringResource(R.string.sleep_title), icon = WallIcons.Sliders) {
        SettingSwitchRow(
            title = stringResource(R.string.sleep_desc),
            checked = enabled,
            onChange = { vm.setSleepEnabled(it) },
        )
        if (enabled) {
            SettingLabel(stringResource(R.string.sleep_after))
            SettingChipRow(
                options = listOf(5, 15, 30, 60, 120).map { ChipOption(it, minutesLabel(it)) },
                selected = afterMin,
                onSelect = { vm.setSleepAfterMin(it) },
            )
            SettingLabel(stringResource(R.string.sleep_brightness))
            SettingChipRow(
                options = listOf(0, 2, 5, 10).map { ChipOption(it, "${it * 10}%") },
                selected = level,
                // 0..10 in the catalog: "0" is the panel's floor, and a person
                // reads "30%" more easily than a screenBrightness of 0.03.
                onSelect = { vm.setSleepBrightness(it) },
            )
            SectionHint(stringResource(R.string.sleep_hint))
        } else {
            SectionHint(stringResource(R.string.sleep_disabled_hint))
        }
    }
}

private fun countPhotos(context: Context): Int =
    File(context.filesDir, "screensaver").listFiles()?.size ?: 0

/** Message board: phone controllers post notes; they show on the screensaver. */
@Composable
fun MessagesSection(vm: MonthbirdViewModel) {
    val messages by vm.messages.collectAsState()
    var text by remember { mutableStateOf("") }
    var sent by remember { mutableStateOf(false) }
    LaunchedEffect(sent) {
        if (sent) {
            kotlinx.coroutines.delay(2_000)
            sent = false
        }
    }

    SettingsSection(title = stringResource(R.string.message_board), icon = WallIcons.Message) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text(stringResource(R.string.write_note)) },
            )
            Spacer(Modifier.width(Spacing.s))
            TextButton(
                onClick = { vm.postMessage(text); text = ""; sent = true },
                enabled = text.isNotBlank(),
            ) { Text(stringResource(R.string.post)) }
            if (sent) {
                Text(
                    stringResource(R.string.note_sent),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        if (messages.isEmpty()) {
            SectionHint(stringResource(R.string.message_board_empty))
        } else {
            messages.take(5).forEach { (msg, _) ->
                Text(
                    "✉ $msg",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
        }
    }
}

/** Pairing card lives in MainActivity (needs localLanAddress); kept there. */
