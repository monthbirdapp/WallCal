package com.monthbird.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.monthbird.app.R
import com.monthbird.app.hub.model.UserNode
import com.monthbird.app.ui.theme.Spacing

/**
 * Household members (SERVICE_MODEL 4.1): the user list, and under each user
 * the devices acting for them and the calendars bound to them. The bindings
 * are data that already exists — a device acts for a user ([UserNode.devices]),
 * and a personal feed or child calendar's owner is that device's fingerprint —
 * this page is where the household finally *sees* it. Ownership itself is
 * reassigned where the calendar lives (the subscriptions page), not here.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MembersCard(vm: MonthbirdViewModel, onOpenCalendars: () -> Unit = {}) {
    val users by vm.users.collectAsState()
    val subscriptions by vm.subscriptions.collectAsState()
    val calendarNodes by vm.calendarNodes.collectAsState()
    val memberProfiles by vm.memberProfiles.collectAsState()

    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<UserNode?>(null) }
    var editing by remember { mutableStateOf<UserNode?>(null) }
    var expanded by remember { mutableStateOf<String?>(null) }

    SettingsSection(title = stringResource(R.string.members_title)) {
        TextButton(onClick = { adding = true }) {
            Text(stringResource(R.string.members_add))
        }
        if (users.isEmpty()) {
            Text(
                stringResource(R.string.members_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        users.forEach { user ->
            val profile = memberProfiles.firstOrNull { it.fingerprint in user.devices }
            val deviceFps = user.devices
            val boundFeeds = subscriptions.filter {
                it.ownerFingerprint != null && it.ownerFingerprint in deviceFps
            }
            val boundChildren = calendarNodes.filter {
                !it.isRoot && it.ownerFp != null && it.ownerFp in deviceFps
            }
            val open = expanded == user.id
            Column(
                Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        onClick = { expanded = if (open) null else user.id },
                        onLongClick = { editing = user },
                    )
                    .padding(vertical = Spacing.s),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    UserAvatarDot(user, profile)
                    Spacer(Modifier.width(Spacing.s))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                profile?.displayName?.ifBlank { null } ?: user.name,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            if (user.isAdmin) {
                                Spacer(Modifier.width(Spacing.s))
                                Text(
                                    stringResource(R.string.members_admin),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        Text(
                            if (deviceFps.isEmpty()) stringResource(R.string.members_no_devices)
                            else pluralStringResource(
                                R.plurals.members_device_count, deviceFps.size, deviceFps.size,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        if (boundFeeds.isEmpty() && boundChildren.isEmpty()) {
                            stringResource(R.string.members_no_calendars)
                        } else {
                            pluralStringResource(
                                R.plurals.members_calendar_count,
                                boundFeeds.size + boundChildren.size,
                                boundFeeds.size + boundChildren.size,
                            )
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (open) "▾" else "▸",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = Spacing.s),
                    )
                }
                if (open) {
                    Spacer(Modifier.height(Spacing.s))
                    DetailLine(
                        label = stringResource(R.string.members_devices),
                        value = deviceFps.map { fp ->
                            memberProfiles.firstOrNull { it.fingerprint == fp }
                                ?.displayName?.ifBlank { null } ?: fp.take(8)
                        }.joinToString("、").ifEmpty { stringResource(R.string.members_none) },
                    )
                    DetailLine(
                        label = stringResource(R.string.members_calendars),
                        value = (boundFeeds.map { it.name.ifBlank { it.url } } +
                            boundChildren.map { it.name })
                            .joinToString("、").ifEmpty { stringResource(R.string.members_none) },
                    )
                    Text(
                        stringResource(R.string.members_bind_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = onOpenCalendars) {
                        Text(stringResource(R.string.members_open_calendars))
                    }
                    Row {
                        TextButton(onClick = { editing = user }) {
                            Text(stringResource(R.string.members_edit))
                        }
                        TextButton(onClick = { deleting = user }) {
                            Text(
                                stringResource(R.string.members_remove),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }
    }

    if (adding) {
        MemberDialog(
            onDismiss = { adding = false },
            onConfirm = { name, color, pin ->
                vm.createUser(name, color, pin)
                adding = false
            },
        )
    }
    editing?.let { user ->
        MemberDialog(
            existing = user,
            onDismiss = { editing = null },
            onConfirm = { name, color, pin ->
                vm.updateUser(user.id, name, color, pin)
                editing = null
            },
        )
    }
    deleting?.let { user ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.members_remove_title, user.name)) },
            text = { Text(stringResource(R.string.members_remove_body)) },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteUser(user.id)
                    deleting = null
                }) { Text(stringResource(R.string.members_remove)) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(72.dp),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun UserAvatarDot(user: UserNode, profile: com.monthbird.app.hub.model.MemberProfile?) {
    val color = feedColor(profile?.colorIndex ?: user.colorIndex)
    Box(
        Modifier
            .size(32.dp)
            .background(color, CircleShape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            profile?.avatar?.ifBlank { null } ?: user.name.take(1).uppercase(),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
private fun MemberDialog(
    existing: UserNode? = null,
    onDismiss: () -> Unit,
    onConfirm: (name: String, colorIndex: Int, pin: String) -> Unit,
) {
    var name by rememberSaveable(existing?.id) {
        mutableStateOf(existing?.name ?: "")
    }
    var pin by rememberSaveable(existing?.id) { mutableStateOf("") }
    var color by rememberSaveable(existing?.id) {
        mutableStateOf(existing?.colorIndex ?: 0)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (existing == null) R.string.members_add else R.string.members_edit,
                )
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(UserNode.MAX_NAME) },
                    label = { Text(stringResource(R.string.members_name)) },
                    singleLine = true,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    repeat(UserNode.COLOR_COUNT) { i ->
                        Box(
                            Modifier
                                .size(36.dp)
                                .background(feedColor(i), CircleShape)
                                .border(
                                    (if (color == i) 3 else 1).dp,
                                    MaterialTheme.colorScheme.outline,
                                    CircleShape,
                                )
                                .clickable { color = i },
                        )
                    }
                }
                OutlinedTextField(
                    value = pin,
                    onValueChange = { pin = it.take(12) },
                    label = {
                        Text(
                            stringResource(
                                if (existing == null) R.string.members_pin_hint
                                else R.string.members_pin_keep,
                            )
                        )
                    },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = { onConfirm(name, color, pin) },
            ) { Text(stringResource(R.string.done)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
