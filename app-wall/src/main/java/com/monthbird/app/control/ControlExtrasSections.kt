package com.monthbird.app.control

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.monthbird.app.R
import com.monthbird.app.ui.ChipOption
import com.monthbird.app.ui.Hairline
import com.monthbird.app.ui.SectionHint
import com.monthbird.app.ui.SettingChipRow
import com.monthbird.app.ui.WrappingChipRow
import com.monthbird.app.ui.SettingLabel
import com.monthbird.app.ui.SettingSwitchRow
import com.monthbird.app.ui.SettingsSection
import com.monthbird.app.ui.icons.WallIcons
import com.monthbird.app.ui.minutesLabel
import com.monthbird.app.ui.theme.Spacing

/**
 * The screens one hub drives, and each screen's own settings.
 *
 * This is the second half of the product's shape: one family calendar per hub,
 * many screens on it. The section exists because the question a person actually
 * asks is "which screen is the hallway one, and why is its text small", so each
 * row shows liveness (observed, not remembered), its tier, and whether it holds
 * values of its own.
 *
 * "Same as the hub" is offered explicitly rather than shown as a default. A
 * settings page that displays the hub's value as if it were the screen's would
 * invite a person to "change" a setting that already has that value, and hide the
 * only way back to following the household.
 *
 * The hub's own panel is listed first but not editable here: its settings *are*
 * the hub's settings, and a second editor would be two writers for one value.
 */
@Composable
internal fun ScreensSection(st: DeviceStatus, vm: ControlViewModel) {
    if (!canAdminFor(st)) return
    var editing by remember { mutableStateOf<WallScreen?>(null) }
    var forgetting by remember { mutableStateOf<WallScreen?>(null) }

    SettingsSection(title = stringResource(R.string.screens_title), icon = WallIcons.Device) {
        SectionHint(stringResource(R.string.screens_desc))
        if (st.screens.none { !it.local }) {
            SectionHint(stringResource(R.string.screens_none))
        }
        st.screens.forEach { screen ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !screen.local) { editing = screen }
                    .padding(vertical = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (screen.local) stringResource(R.string.screens_local) else screen.name,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        listOf(
                            when {
                                screen.local -> stringResource(R.string.screens_local)
                                screen.online -> stringResource(R.string.screens_online)
                                screen.lastSeen > 0 -> stringResource(R.string.screens_offline)
                                else -> stringResource(R.string.screens_never_seen)
                            },
                            screen.tier,
                            stringResource(
                                if (screen.overrides.isEmpty()) R.string.screens_follow_hub
                                else R.string.screens_own
                            ),
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!screen.local) {
                    TextButton(onClick = { forgetting = screen }) {
                        Text(stringResource(R.string.screens_remove))
                    }
                }
            }
            Hairline()
        }

        // The renderer is a node of its own: hub on the router, renderer on a
        // NAS, or the same box. It is hub-level, which is why it lives here and
        // not in a screen's editor — two panels must not disagree about how the
        // same month is drawn.
        RenderNodeField(st.extras.renderNode, vm)
    }

    editing?.let { screen -> ScreenSettingsDialog(screen, vm, onDismiss = { editing = null }) }
    forgetting?.let { screen ->
        AlertDialog(
            onDismissRequest = { forgetting = null },
            title = { Text(stringResource(R.string.screens_remove)) },
            text = { Text(stringResource(R.string.screens_remove_confirm, screen.name)) },
            confirmButton = {
                TextButton(onClick = {
                    vm.removeScreen(screen.id)
                    forgetting = null
                }) { Text(stringResource(R.string.screens_remove)) }
            },
            dismissButton = {
                TextButton(onClick = { forgetting = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/** Where frames come from, when this hub does not draw them itself. */
@Composable
private fun RenderNodeField(current: String, vm: ControlViewModel) {
    var draft by remember(current) { mutableStateOf(current) }
    SettingLabel(stringResource(R.string.screens_render_node))
    Text(
        stringResource(R.string.screens_render_node_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            singleLine = true,
            placeholder = { Text(stringResource(R.string.screens_render_node_hint)) },
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = { vm.setRenderNode(draft) },
            enabled = draft.trim() != current,
        ) { Text(stringResource(R.string.save)) }
    }
}

/**
 * One screen's own display settings.
 *
 * Deliberately the small set: font, skin, view. Everything else is the hub's, and
 * offering it here would suggest this panel could hold a rival copy of a
 * household fact. Clearing a value returns it to the hub, which is why every row
 * has a "same as the hub" option rather than a reset button.
 */
@Composable
private fun ScreenSettingsDialog(
    screen: WallScreen,
    vm: ControlViewModel,
    onDismiss: () -> Unit,
) {
    var name by remember(screen.id) { mutableStateOf(screen.name) }
    val o = screen.overrides
    // A dialog rather than a section on the page: editing one screen must not
    // push the rest of the settings off-screen, and "Done" has to be reachable
    // without scrolling past every other section to find it.
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(screen.name) },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    // The dialog's own max height is small; the content scrolls
                    // so the controls stay reachable on a short panel.
                    .verticalScroll(rememberScrollState()),
            ) {
                SettingLabel(stringResource(R.string.screens_rename))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(32) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { vm.renameScreen(screen.id, name) },
                        enabled = name.isNotBlank() && name != screen.name,
                    ) { Text(stringResource(R.string.save)) }
                }

                SettingLabel(stringResource(R.string.font_size))
                WrappingChipRow(
                    options = listOf(
                        ChipOption("", stringResource(R.string.screens_follow_hub)),
                        ChipOption("0.85", "85%"),
                        ChipOption("1.0", "100%"),
                        ChipOption("1.15", "115%"),
                        ChipOption("1.3", "130%"),
                    ),
                    selected = o["font_scale"] ?: "",
                    onSelect = { vm.setScreenSetting(screen.id, "font_scale", it) },
                )

                SettingLabel(stringResource(R.string.skin))
                WrappingChipRow(
                    options = listOf(
                        ChipOption("", stringResource(R.string.screens_follow_hub)),
                        ChipOption("classic", stringResource(R.string.skin_classic)),
                        ChipOption("mono", stringResource(R.string.skin_mono)),
                        ChipOption("paper", stringResource(R.string.skin_paper)),
                    ),
                    selected = o["skin"] ?: "",
                    onSelect = { vm.setScreenSetting(screen.id, "skin", it) },
                )

                SettingLabel(stringResource(R.string.view))
                WrappingChipRow(
                    options = listOf(
                        ChipOption("", stringResource(R.string.screens_follow_hub)),
                        ChipOption("month", stringResource(R.string.view_month)),
                        ChipOption("week", stringResource(R.string.view_week)),
                        ChipOption("timeline", stringResource(R.string.view_timeline)),
                    ),
                    selected = o["view_mode"] ?: "",
                    onSelect = { vm.setScreenSetting(screen.id, "view_mode", it) },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) }
        },
    )
}

/**
 * How the wall behaves: skin, motion, rotation, sleep, touch feedback, automatic
 * location.
 *
 * One section of small choices rather than a dozen sub-pages: they are all
 * "behaviour", each is a single selection, and splitting them would mean a menu
 * to find a switch. Capability flags grey a control out instead of hiding it — a
 * panel with no speaker has to say so, or the missing switch reads as a bug.
 */
@Composable
internal fun ExtrasSection(st: DeviceStatus, vm: ControlViewModel) {
    if (!canAdminFor(st)) return
    val x = st.extras
    SettingsSection(title = stringResource(R.string.extra_section), icon = WallIcons.Sliders) {
        SettingLabel(stringResource(R.string.skin))
        SettingChipRow(
            options = listOf(
                ChipOption("classic", stringResource(R.string.skin_classic)),
                ChipOption("mono", stringResource(R.string.skin_mono)),
                ChipOption("paper", stringResource(R.string.skin_paper)),
            ),
            selected = x.skin,
            onSelect = { vm.setSkin(it) },
        )
        SettingLabel(stringResource(R.string.motion_mode))
        SettingChipRow(
            options = listOf(
                ChipOption("", stringResource(R.string.motion_auto)),
                ChipOption("speed", stringResource(R.string.motion_speed)),
                ChipOption("balanced", stringResource(R.string.motion_balanced)),
                ChipOption("comfort", stringResource(R.string.motion_comfort)),
            ),
            selected = x.motion,
            onSelect = { vm.setMotion(it) },
        )
        SettingLabel(stringResource(R.string.panel_orientation))
        SettingChipRow(
            options = listOf(
                ChipOption("auto", stringResource(R.string.rotation_auto)),
                ChipOption("0", "0°"),
                ChipOption("90", "90°"),
                ChipOption("180", "180°"),
                ChipOption("270", "270°"),
            ),
            selected = x.rotation,
            onSelect = { vm.setRotation(it) },
        )
        SectionHint(stringResource(R.string.rotation_hint))

        SettingSwitchRow(
            title = stringResource(R.string.sleep_title),
            description = stringResource(R.string.sleep_desc),
            checked = x.sleepEnabled,
            onChange = { vm.setSleepEnabled(it) },
        )
        if (x.sleepEnabled) {
            SettingLabel(stringResource(R.string.sleep_after))
            SettingChipRow(
                options = listOf(5, 15, 30, 60, 120).map { ChipOption(it, minutesLabel(it)) },
                selected = x.sleepAfterMin,
                onSelect = { vm.setSleepAfterMin(it) },
            )
            SectionHint(stringResource(R.string.sleep_hint))
        }

        SettingSwitchRow(
            title = stringResource(R.string.tap_sound),
            checked = x.tapSound,
            enabled = x.hasSpeaker,
            description = if (x.hasSpeaker) null else stringResource(R.string.tap_sound_unsupported),
            onChange = { vm.setTapSound(it) },
        )
        if (x.tapSound && x.hasSpeaker) {
            SettingLabel(stringResource(R.string.tap_volume))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Slider(
                    value = x.tapVolume.toFloat(),
                    onValueChange = { vm.setTapVolume(it.toInt()) },
                    valueRange = 0f..100f,
                    modifier = Modifier.weight(1f),
                )
                Text("${x.tapVolume}%", modifier = Modifier.width(48.dp), textAlign = TextAlign.End)
            }
        }
        SettingSwitchRow(
            title = stringResource(R.string.tap_haptic),
            checked = x.tapHaptic,
            enabled = x.hasVibrator,
            description = if (x.hasVibrator) null else stringResource(R.string.tap_haptic_unsupported),
            onChange = { vm.setTapHaptic(it) },
        )

        SettingSwitchRow(
            title = stringResource(R.string.auto_timezone),
            description = stringResource(R.string.auto_timezone_desc),
            checked = x.autoTimezone,
            onChange = { vm.setAutoTimezone(it) },
        )
        SettingSwitchRow(
            title = stringResource(R.string.auto_location),
            description = stringResource(R.string.auto_location_desc),
            checked = x.autoLocation,
            onChange = { vm.setAutoLocation(it) },
        )
        SettingSwitchRow(
            title = stringResource(R.string.ss_video),
            description = if (x.hasVideoDecoder) stringResource(R.string.ss_video_desc)
            else stringResource(R.string.ss_video_unsupported),
            checked = x.screensaverVideo,
            enabled = x.hasVideoDecoder,
            onChange = { vm.setScreensaverVideo(it) },
        )
    }
}

/**
 * Spoken briefings, the assistant, and wake-word input.
 *
 * The keys are write-only and say so. That is not decoration: a field that shows
 * a stored credential is one screenshot away from a leaked subscription, and
 * there is no way for a person to verify a key from a phone screen anyway.
 */
@Composable
internal fun VoiceAssistantSection(st: DeviceStatus, vm: ControlViewModel) {
    if (!canAdminFor(st)) return
    val x = st.extras
    SettingsSection(title = stringResource(R.string.voice_title), icon = WallIcons.Mic) {
        SettingSwitchRow(
            title = stringResource(R.string.voice_enable),
            description = stringResource(R.string.voice_desc),
            checked = x.voiceBriefing,
            onChange = { vm.setVoiceBriefing(it) },
        )
        if (x.voiceBriefing) {
            SettingLabel(stringResource(R.string.voice_hour))
            SettingChipRow(
                options = listOf(6, 7, 8, 9, 18, 20).map { ChipOption(it, clockLabel(it)) },
                selected = x.voiceHour,
                onSelect = { vm.setVoiceHour(it) },
            )
            SettingSwitchRow(
                title = stringResource(R.string.voice_include_tasks),
                description = stringResource(R.string.voice_include_tasks_desc),
                checked = x.voiceIncludeTasks,
                onChange = { vm.setVoiceIncludeTasks(it) },
            )
            SettingLabel(stringResource(R.string.voice_provider))
            SettingChipRow(
                options = listOf(
                    ChipOption("device", stringResource(R.string.voice_provider_device)),
                    ChipOption("remote", stringResource(R.string.voice_provider_remote)),
                ),
                selected = x.voiceProvider,
                onSelect = { vm.setVoiceProvider(it) },
            )
            if (x.voiceProvider == "remote") {
                UrlField(
                    label = stringResource(R.string.voice_endpoint),
                    hint = "https://…",
                    current = x.voiceRemoteEndpoint,
                    onSave = { vm.setVoiceRemoteEndpoint(it) },
                )
                WriteOnlyField(
                    label = stringResource(R.string.voice_key),
                    hint = stringResource(R.string.voice_key_hint),
                    onSave = { vm.setVoiceRemoteKey(it) },
                )
            }
        }

        Spacer(Modifier.padding(top = Spacing.s))
        SettingLabel(stringResource(R.string.assistant_title))
        SectionHint(stringResource(R.string.assistant_experimental))
        UrlField(
            label = stringResource(R.string.assistant_endpoint),
            hint = "https://…",
            current = x.assistantEndpoint,
            onSave = { vm.setAssistantEndpoint(it) },
        )
        UrlField(
            label = stringResource(R.string.assistant_model),
            hint = "model name",
            current = x.assistantModel,
            onSave = { vm.setAssistantModel(it) },
        )
        WriteOnlyField(
            label = stringResource(R.string.assistant_key),
            hint = stringResource(R.string.assistant_key_hint),
            onSave = { vm.setAssistantKey(it) },
        )
        UrlField(
            label = stringResource(R.string.assistant_skill),
            hint = stringResource(R.string.assistant_skill_hint),
            current = x.assistantSkill,
            onSave = { vm.setAssistantSkill(it) },
        )
        SectionHint(stringResource(R.string.assistant_no_key_shipped))

        Spacer(Modifier.padding(top = Spacing.s))
        SettingSwitchRow(
            title = stringResource(R.string.wake_enable),
            description = stringResource(R.string.wake_desc),
            checked = x.voiceWake,
            onChange = { vm.setVoiceWake(it) },
        )
        if (x.voiceWake) {
            UrlField(
                label = stringResource(R.string.wake_phrases),
                hint = stringResource(R.string.wake_phrases_hint),
                current = x.voiceWakePhrases,
                onSave = { vm.setVoiceWakePhrases(it) },
            )
            SectionHint(stringResource(R.string.wake_experimental))
        }
    }
}

/**
 * Reminder alert behaviour: whether an alert takes the screen, how often it
 * rings, and the snooze interval.
 *
 * Separate from `remindersEnabled`, which is "ring at all". These are choices
 * that only matter once one rings, and a bedroom wall legitimately wants a
 * single ring while a kitchen wall wants three.
 */
@Composable
internal fun AlarmSection(st: DeviceStatus, vm: ControlViewModel) {
    if (!canAdminFor(st)) return
    val x = st.extras
    SettingsSection(title = stringResource(R.string.alarm_section), icon = WallIcons.Bell) {
        SettingSwitchRow(
            title = stringResource(R.string.alarm_fullscreen),
            description = stringResource(R.string.alarm_fullscreen_desc),
            checked = x.alarmFullscreen,
            onChange = { vm.setAlarmFullscreen(it) },
        )
        SettingLabel(stringResource(R.string.alarm_repeat))
        SettingChipRow(
            options = listOf(
                ChipOption(0, stringResource(R.string.alarm_repeat_never)),
                ChipOption(2, minutesLabel(2)),
                ChipOption(5, minutesLabel(5)),
                ChipOption(10, minutesLabel(10)),
                ChipOption(15, minutesLabel(15)),
            ),
            selected = x.alarmRepeatMin,
            onSelect = { vm.setAlarmRepeatMin(it) },
        )
        SettingLabel(stringResource(R.string.alarm_snooze))
        SettingChipRow(
            options = listOf(5, 10, 15, 30).map { ChipOption(it, minutesLabel(it)) },
            selected = x.alarmSnoozeMin,
            onSelect = { vm.setAlarmSnoozeMin(it) },
        )
        if (!x.alarmFullscreen && x.alarmRepeatMin == 0) {
            SectionHint(stringResource(R.string.alarm_notification_only))
        }
    }
}

/** A text field that shows the current value and saves on demand. */
@Composable
private fun UrlField(
    label: String,
    hint: String,
    current: String,
    onSave: (String) -> Unit,
) {
    var draft by remember(current) { mutableStateOf(current) }
    SettingLabel(label)
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            singleLine = true,
            placeholder = { Text(hint) },
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = { onSave(draft) },
            enabled = draft.trim() != current,
        ) { Text(stringResource(R.string.save)) }
    }
}

/**
 * A credential field.
 *
 * Starts empty every time and clears itself after saving. The wall never reports
 * the key back, so there is nothing to prefill — and a field that kept the value
 * would be the one place a credential could be read off a screen.
 */
@Composable
private fun WriteOnlyField(label: String, hint: String, onSave: (String) -> Unit) {
    var draft by remember { mutableStateOf("") }
    SettingLabel(label)
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            singleLine = true,
            placeholder = { Text(hint) },
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = {
                onSave(draft)
                // Cleared immediately: the key lives on the wall now.
                draft = ""
            },
            enabled = draft.isNotBlank(),
        ) { Text(stringResource(R.string.save)) }
    }
}

/** "07:00" for the briefing-hour chips. */
@Composable
private fun clockLabel(hour: Int): String = "%02d:00".format(hour)

/** Admin check local to this file; the control screen keeps its own private copy. */
internal fun canAdminFor(st: DeviceStatus): Boolean =
    st.role == "owner" || st.role == "admin"
