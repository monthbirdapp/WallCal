package com.monthbird.app.ui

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
import com.monthbird.app.R
import com.monthbird.app.hub.model.FeedSubscription
import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.data.SettingsStore
import com.monthbird.app.ui.icons.WallIcons
import com.monthbird.app.ui.theme.Skin
import com.monthbird.app.ui.theme.Spacing
import java.time.Instant
import java.time.format.DateTimeFormatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip

/** Calendar subscriptions grouped by the member who added them. */
@Composable
fun FeedsScreen(vm: MonthbirdViewModel) {
    val subscriptions by vm.subscriptions.collectAsState()
    val members by vm.memberProfiles.collectAsState()
    val feedErrors by vm.feedErrors.collectAsState()
    val lastSync by vm.lastSync.collectAsState()
    val refreshing by vm.refreshing.collectAsState()
    val displayZone by vm.displayPrefs.collectAsState()
    var newUrl by remember { mutableStateOf("") }
    var newName by remember { mutableStateOf("") }
    var owner by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<FeedSubscription?>(null) }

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

        // Add form: URL + optional name + owner (family/public or a member).
        // Presets first: adding a national holiday calendar is the most common
        // reason anyone opens this page, and pasting an ICS URL is not.
        HolidayPresets(
            existingUrls = subscriptions.map { it.url }.toSet(),
            onAdd = { name, url -> vm.addFeed(url, "", name) },
        )
        OutlinedTextField(
            value = newUrl,
            onValueChange = { newUrl = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(stringResource(R.string.ics_url_label)) },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = newName,
                onValueChange = { newName = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text(stringResource(R.string.feed_name_label)) },
            )
            IconButton(
                onClick = {
                    if (newUrl.isNotBlank()) {
                        vm.addFeed(newUrl, owner.takeIf { it.isNotBlank() }, newName)
                        newUrl = ""
                        newName = ""
                    }
                }
            ) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.add_feed_cd))
            }
        }
        SettingLabel(stringResource(R.string.feed_owner_label))
        SettingChipRow(
            options = listOf(ChipOption("", stringResource(R.string.feed_owner_family))) +
                members.map { ChipOption(it.fingerprint, it.displayName) },
            selected = owner,
            onSelect = { owner = it },
        )

        if (subscriptions.isEmpty()) {
            SectionHint(stringResource(R.string.feeds_no_feeds))
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                memberGroups(subscriptions, members, stringResource(R.string.feed_owner_family))
                    .forEach { group ->
                    Column(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .size(9.dp)
                                    .background(feedColor(group.colorIndex), CircleShape)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                group.ownerName,
                                style = MaterialTheme.typography.labelLarge,
                            )
                            group.familyRole.takeIf { it.isNotBlank() }?.let {
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    it,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        group.feeds.forEach { sub ->
                            Column(Modifier.fillMaxWidth().padding(start = 17.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        sub.name.ifBlank { sub.url },
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 2,
                                    )
                                    IconButton(onClick = { pendingDelete = sub }) {
                                        Icon(
                                            Icons.Filled.Delete,
                                            contentDescription = stringResource(R.string.remove_feed_cd),
                                        )
                                    }
                                }
                                feedErrors[sub.url]?.let { error ->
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
        }
    }

    // A secret ICS address cannot be recovered once removed — confirm first.
    pendingDelete?.let { sub ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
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

private data class FeedGroup(
    val ownerName: String,
    val familyRole: String,
    val colorIndex: Int,
    val feeds: List<FeedSubscription>,
)

/** Members first (in pairing order), then the family/public group. */
private fun memberGroups(
    feeds: List<FeedSubscription>,
    members: List<MemberProfile>,
    familyLabel: String,
): List<FeedGroup> {
    val groups = feeds.groupBy { it.ownerFingerprint }
    val result = mutableListOf<FeedGroup>()
    members.forEach { member ->
        val owned = groups[member.fingerprint] ?: return@forEach
        result += FeedGroup(
            ownerName = member.displayName,
            familyRole = member.familyRole,
            colorIndex = member.colorIndex,
            feeds = owned,
        )
    }
    groups[null]?.let { family ->
        result += FeedGroup(
            ownerName = familyLabel,
            familyRole = "",
            colorIndex = family.firstOrNull()?.colorIndex ?: 0,
            feeds = family,
        )
    }
    // Feeds owned by a profile that is no longer in the member list.
    groups.filterKeys { fp -> fp != null && members.none { it.fingerprint == fp } }
        .forEach { (fp, owned) ->
            result += FeedGroup(
                ownerName = fp ?: familyLabel,
                familyRole = "",
                colorIndex = owned.firstOrNull()?.colorIndex ?: 0,
                feeds = owned,
            )
        }
    return result
}

/** Device controls: name, hardware capabilities, touch feedback. */
/**
 * Screen behaviour: keep-screen-on, brightness, skin. Per-panel facts
 * (Attribution.SCREEN) — they lived on the device page, which had become the
 * junk drawer FEATURE_INVENTORY §3.2 complained about; they belong beside the
 * other "this screen" controls on the display page.
 */
@Composable
fun ScreenBehaviourSection(vm: MonthbirdViewModel) {
    val keepScreenOn by vm.keepScreenOn.collectAsState()
    val brightness by vm.brightness.collectAsState()
    val skin by vm.skin.collectAsState()

    SettingsSection(title = stringResource(R.string.screen_behaviour_title), icon = WallIcons.Sliders) {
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
            // From the enum, not a list: the previous hand-written pair left
            // the Facsimile skin unreachable from the only UI that selects one.
            options = Skin.entries.map {
                ChipOption(
                    it,
                    stringResource(
                        when (it) {
                            Skin.CLAY -> R.string.skin_clay
                            Skin.CLASSIC -> R.string.skin_classic
                            Skin.MONO -> R.string.skin_mono
                            Skin.PAPER -> R.string.skin_paper
                        }
                    ),
                )
            },
            selected = Skin.entries.firstOrNull { it.name.equals(skin, true) } ?: Skin.CLAY,
            onSelect = { vm.setSkin(it.name.lowercase()) },
        )
    }
}

@Composable
fun DeviceSection(vm: MonthbirdViewModel) {
    val savedName by vm.deviceName.collectAsState()
    var nameDraft by remember(savedName) { mutableStateOf(savedName) }

    SettingsSection(title = stringResource(R.string.device_section), icon = WallIcons.Device) {
        SettingLabel(stringResource(R.string.device_name_label))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = nameDraft,
                onValueChange = { nameDraft = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text(android.os.Build.MODEL ?: "Wall") },
            )
            TextButton(
                onClick = { vm.setDeviceName(nameDraft) },
                enabled = nameDraft.trim().isNotEmpty() && nameDraft != savedName,
            ) { Text(stringResource(R.string.save)) }
        }
        // What this panel can and cannot do. A read-only list rather than
        // controls: every line here is a fact about the hardware that no
        // setting can change, and showing them next to the settings that *do*
        // change is how someone learns why a button elsewhere is greyed out.
        //
        // Deliberately no permission state. "Unscheduled" and "unauthorised"
        // are different problems with different fixes; mixing them into one
        // grey row is how a user ends up hunting for a setting that does not
        // exist.
        CapabilityList()

        TouchFeedbackSettings(vm)
    }
}

/**
 * Sound and haptic feedback on a tap.
 *
 * The interesting case is not on/off, it is the third state: enabled here but
 * muted by Android. That is the one that makes a working feature look broken,
 * so it gets its own line of explanation rather than being folded into the
 * switch. Same for hardware that is not there at all — the switch is disabled,
 * never hidden, because a vanishing control reads as a bug.
 */
@Composable
private fun TouchFeedbackSettings(vm: MonthbirdViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val soundOn by vm.tapSound.collectAsState()
    val volume by vm.tapVolume.collectAsState()
    val hapticOn by vm.tapHaptic.collectAsState()

    // Asked once per composition: neither the hardware nor the system's mute is
    // going to change while this page is open.
    val hasSpeaker = remember(context) { com.monthbird.app.data.Capabilities.hasSpeaker(context) }
    val hasVibrator = remember(context) { com.monthbird.app.data.Capabilities.hasVibrator(context) }
    val systemSound = remember(context) {
        com.monthbird.app.data.Capabilities.systemTouchSound(context)
    }
    val systemHaptic = remember(context) {
        com.monthbird.app.data.Capabilities.systemHapticFeedback(context)
    }

    SettingLabel(stringResource(R.string.touch_feedback))

    SettingSwitchRow(
        title = stringResource(R.string.tap_sound),
        checked = soundOn,
        // A device with no speaker gets a disabled switch; the reason is the
        // hint below, not a toast that disappears.
        enabled = hasSpeaker,
        onChange = {
            vm.setTapSound(it)
            // Audition it. Turning on a sound control that makes no sound until
            // the next unrelated tap is how someone concludes it did not work.
            if (it) vm.touchFeedback()
        },
    )
    if (soundOn && hasSpeaker) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Slider(
                value = volume.toFloat(),
                onValueChange = { vm.setTapVolume(it.toInt()) },
                valueRange = 0f..100f,
                modifier = Modifier.weight(1f),
            )
            Text(
                "$volume%",
                modifier = Modifier.width(48.dp),
                textAlign = TextAlign.End,
            )
        }
        // Volume changes are worth hearing at the level being set.
        androidx.compose.runtime.LaunchedEffect(volume) { vm.touchFeedback() }
    }
    when {
        !hasSpeaker -> SectionHint(stringResource(R.string.tap_sound_unsupported))
        systemSound == false -> SectionHint(stringResource(R.string.tap_sound_muted_by_system))
    }

    SettingSwitchRow(
        title = stringResource(R.string.tap_haptic),
        checked = hapticOn,
        enabled = hasVibrator,
        onChange = {
            vm.setTapHaptic(it)
            if (it) vm.touchFeedback()
        },
    )
    when {
        !hasVibrator -> SectionHint(stringResource(R.string.tap_haptic_unsupported))
        systemHaptic == false -> SectionHint(stringResource(R.string.tap_haptic_muted_by_system))
    }

    SectionHint(stringResource(R.string.tap_feedback_hint))
}

/**
 * The device's own capabilities, as read-only rows.
 *
 * Values come from [com.monthbird.app.data.Capabilities], which never asks for
 * a permission and never opens anything. Computed once per composition: none
 * of these can change while the app runs.
 */
@Composable
private fun CapabilityList() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val caps = remember(context) { com.monthbird.app.data.Capabilities.summary(context) }
    val yes = stringResource(R.string.capability_yes)
    val no = stringResource(R.string.capability_no)

    SettingLabel(stringResource(R.string.capability_title))
    val labels = listOf(
        "image_picker" to R.string.capability_image_picker,
        "document_picker" to R.string.capability_document_picker,
        "camera_front" to R.string.capability_camera_front,
        "camera_rear" to R.string.capability_camera_rear,
        "microphone" to R.string.capability_microphone,
        "speaker" to R.string.capability_speaker,
        "bluetooth" to R.string.capability_bluetooth,
        "gravity_sensor" to R.string.capability_gravity,
        "h264_decoder" to R.string.capability_h264,
        "h264_hardware" to R.string.capability_h264_hw,
    )
    for ((key, labelRes) in labels) {
        val present = caps[key] == true
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(labelRes),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                if (present) yes else no,
                style = MaterialTheme.typography.labelLarge,
                color = if (present) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    SectionHint(stringResource(R.string.capability_hint))
}

/**
 * One-tap holiday subscriptions.
 *
 * A holiday calendar is an ICS feed like any other, so this is an entry point
 * rather than a feature: same parser, same cache, same offline behaviour, and
 * nothing to maintain when a country changes a public holiday.
 *
 * Already-added feeds are hidden rather than disabled — a row of dead buttons
 * says "you already did this", which people read once and then ignore.
 */
@Composable
private fun HolidayPresets(
    existingUrls: Set<String>,
    onAdd: (name: String, url: String) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val rows = remember(context) {
        context.resources.getStringArray(R.array.holiday_feeds).mapNotNull { raw ->
            val cut = raw.indexOf('|')
            if (cut <= 0 || cut == raw.length - 1) null
            else raw.substring(0, cut) to raw.substring(cut + 1)
        }
    }
    val available = rows.filter { it.second !in existingUrls }
    if (available.isEmpty()) return

    SettingLabel(stringResource(R.string.holiday_presets))
    // Wrapped, not a horizontal scroll. Seven presets fitted one row; eighteen
    // do not, and a scroll strip hides most of them behind a gesture nobody
    // performs on a wall. FlowRow shows the whole list and lets the eye find the
    // country, which is the only thing this control is for.
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        available.forEach { (name, url) ->
            Text(
                name,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(Spacing.microRadius))
                    .clickable { onAdd(name, url) }
                    .padding(horizontal = Spacing.m, vertical = Spacing.xs),
            )
        }
    }
    SectionHint(stringResource(R.string.holiday_presets_hint))
}
