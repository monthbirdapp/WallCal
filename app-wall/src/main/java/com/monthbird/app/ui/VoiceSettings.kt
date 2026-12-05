package com.monthbird.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.monthbird.app.R
import com.monthbird.app.ui.icons.WallIcons

/**
 * The spoken morning briefing.
 *
 * Laid out as one card with a single enable switch at the top, because every
 * control under it is a refinement of a thing that is off by default — showing
 * five controls to someone who has not asked for speech is a settings page that
 * looks more complicated than the feature is.
 *
 * What the UI is careful about:
 *
 *  - **Experimental, and labelled.** A remote provider adds a network dependency
 *    to a clock-like appliance; a device engine may be missing or may lack the
 *    language. Promising "voice" without saying either would produce support
 *    requests the feature cannot satisfy.
 *  - **Unavailable is disabled with a reason, never hidden.** Same rule as the
 *    video switch: a control that vanishes reads as a different build.
 *  - **The key is write-only.** It is stored, never read back into the field, and
 *    the UI only shows whether one exists. Echoing a credential into a text box
 *    is how it ends up in a screenshot.
 *  - **"Hear it now" exists.** The alternative is waiting until 7 a.m. to find
 *    out the voice is wrong or the language pack is missing.
 */
@Composable
fun VoiceCard(vm: MonthbirdViewModel) {
    val context = LocalContext.current
    val on by vm.voiceBriefing.collectAsState()
    val hour by vm.voiceHour.collectAsState()
    val includeTasks by vm.voiceIncludeTasks.collectAsState()
    val provider by vm.voiceProvider.collectAsState()
    val endpoint by vm.voiceRemoteEndpoint.collectAsState()
    val keySet by vm.voiceRemoteKeySet.collectAsState()

    val deviceAvailable = remember(context) {
        com.monthbird.app.speech.SpeechKit.deviceCanSpeak(context)
    }
    val remoteConfigured = endpoint.isNotBlank() && keySet
    val canSpeak = deviceAvailable || remoteConfigured

    SettingsSection(title = stringResource(R.string.voice_title), icon = WallIcons.Sliders) {
        SettingSwitchRow(
            title = stringResource(R.string.voice_enable),
            checked = on,
            enabled = canSpeak,
            onChange = { vm.setVoiceBriefing(it) },
            description = when {
                canSpeak -> stringResource(R.string.voice_desc)
                else -> stringResource(R.string.voice_unavailable)
            },
        )
        Text(
            stringResource(R.string.voice_experimental),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (!on) return@SettingsSection

        // Hour, as a chip row: 24 chips is a scroll, and an hour picker on a
        // wall would be a dialog for a value that is usually "when we get up".
        SettingLabel(stringResource(R.string.voice_hour))
        SettingChipRow(
            options = listOf(5, 6, 7, 8, 9, 12, 18, 21)
                .map { ChipOption(it, String.format(java.util.Locale.US, "%02d:00", it)) },
            selected = hour,
            onSelect = { vm.setVoiceHour(it) },
        )

        SettingSwitchRow(
            title = stringResource(R.string.voice_include_tasks),
            checked = includeTasks,
            onChange = { vm.setVoiceIncludeTasks(it) },
            description = stringResource(R.string.voice_include_tasks_desc),
        )

        SettingLabel(stringResource(R.string.voice_provider))
        SettingChipRow(
            options = listOf(
                ChipOption(
                    "device",
                    if (deviceAvailable) stringResource(R.string.voice_provider_device)
                    else stringResource(R.string.voice_provider_device_missing),
                ),
                ChipOption(
                    "remote",
                    if (remoteConfigured) stringResource(R.string.voice_provider_remote)
                    else stringResource(R.string.voice_provider_remote_unset),
                ),
            ),
            selected = provider,
            onSelect = { vm.setVoiceProvider(it) },
        )
        // Explain why a chip will not take effect rather than letting the tap
        // silently do nothing.
        if (provider == "device" && !deviceAvailable) {
            Text(
                stringResource(R.string.voice_device_missing_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (provider == "remote" && !remoteConfigured) {
            Text(
                stringResource(R.string.voice_remote_unset_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        RemoteSpeechFields(
            endpoint = endpoint,
            keySet = keySet,
            onEndpoint = { vm.setVoiceRemoteEndpoint(it) },
            onKey = { vm.setVoiceRemoteKey(it) },
        )

        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.Start,
        ) {
            TextButton(onClick = { vm.previewVoice() }) {
                Text(stringResource(R.string.voice_preview))
            }
        }
    }
}

/**
 * Endpoint and key, as two free-text fields.
 *
 * Free text, not a provider picker: "Microsoft" is one deployment of the same
 * request shape, and a household running its own endpoint should be able to point
 * at it. A picker would also have to ship a list of services, which is how a
 * product ends up maintaining integrations it cannot test.
 */
@Composable
private fun RemoteSpeechFields(
    endpoint: String,
    keySet: Boolean,
    onEndpoint: (String) -> Unit,
    onKey: (String) -> Unit,
) {
    var endpointDraft by remember(endpoint) { mutableStateOf(endpoint) }
    var keyDraft by remember { mutableStateOf("") }

    SettingLabel(stringResource(R.string.voice_endpoint))
    OutlinedTextField(
        value = endpointDraft,
        onValueChange = { endpointDraft = it },
        singleLine = true,
        placeholder = { Text("https://…/tts/v1") },
        modifier = Modifier.fillMaxWidth(),
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = { onEndpoint(endpointDraft) }) {
            Text(stringResource(R.string.save))
        }
    }

    SettingLabel(
        if (keySet) stringResource(R.string.voice_key_set)
        else stringResource(R.string.voice_key),
    )
    OutlinedTextField(
        value = keyDraft,
        onValueChange = { keyDraft = it },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        placeholder = { Text(if (keySet) "••••••••" else stringResource(R.string.voice_key_hint)) },
        modifier = Modifier.fillMaxWidth(),
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(enabled = keyDraft.isNotBlank(), onClick = {
            onKey(keyDraft)
            // Clear the field: the key is written once, and leaving it in a text
            // box is how it gets read over someone's shoulder.
            keyDraft = ""
        }) {
            Text(stringResource(R.string.save))
        }
        if (keySet) {
            TextButton(onClick = { onKey("") }) {
                Text(stringResource(R.string.voice_key_clear))
            }
        }
    }
}
