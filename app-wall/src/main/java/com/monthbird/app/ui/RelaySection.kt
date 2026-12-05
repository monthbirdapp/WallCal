package com.monthbird.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.monthbird.app.R
import com.monthbird.app.data.SettingsStore
import com.monthbird.app.hub.relay.RelayBinder
import com.monthbird.app.lan.ControlServer
import com.monthbird.app.lan.AndroidHubStore
import com.monthbird.app.ui.icons.WallIcons
import com.monthbird.app.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "This hub can follow another hub" — the sub-hub's entry point.
 *
 * Deliberately the mirror image of the pairing section above it: that one shows
 * a code so a phone can join *this* box; this one takes a code so this box can
 * join another. Both are one action with one input, because the model is that a
 * hub is either the one with the calendar or a router to it, and pointing a box
 * at a parent is the same kind of act as pairing a phone to it.
 *
 * Shown on the wall itself rather than only on a phone for a practical reason: a
 * sub-hub in another house is often set up with nobody holding a controller, and
 * requiring a paired phone first would mean pairing before the box has anything
 * to show.
 *
 * Three things this card is careful about:
 *
 *  - it calls the *running* server's link (through [ControlServer.current]), so
 *    the reply describes the process that is serving, not a second one built for
 *    the click;
 *  - it reports "configured" and "reachable" separately, because a tunnel URL
 *    frequently pairs and then cannot connect, and that is a link problem with a
 *    known fix, not a rejected setting;
 *  - a failure names what stayed the same. "Nothing was changed" is the sentence
 *    a person needs after a setup attempt, because the alternative they fear is
 *    a half-configured box.
 */
@Composable
fun RelaySection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var payload by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<RelayBinder.Result?>(null) }
    var currentParent by remember { mutableStateOf("") }

    // Read once when the card appears: the stored value, not the link's (which
    // is the same thing, but this also works before the server has started).
    androidx.compose.runtime.LaunchedEffect(Unit) {
        currentParent = withContext(Dispatchers.IO) {
            SettingsStore.get(context).relayParentFlow.firstOrNullValue()
        }
    }

    SettingsSection(title = stringResource(R.string.relay_title), icon = WallIcons.Pair) {
        Text(
            stringResource(R.string.relay_explainer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(Spacing.m))

        val server = ControlServer.current
        if (server == null) {
            // Not an error state: a phone in controller role does not serve, so
            // it cannot be a sub-hub either. Saying so is better than showing a
            // field that would fail on save.
            SectionHint(stringResource(R.string.relay_needs_wall_role))
            return@SettingsSection
        }

        if (currentParent.isNotBlank()) {
            Spacer(Modifier.height(Spacing.s))
            Text(
                stringResource(R.string.relay_current, currentParent),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = {
                busy = true
                scope.launch {
                    withContext(Dispatchers.IO) {
                        val settings = SettingsStore.get(context)
                        val binder = RelayBinder(
                            store = AndroidHubStore(context, settings),
                            link = server.relay,
                            identity = { settings.identity() },
                        )
                        binder.clear()
                    }
                    currentParent = ""
                    outcome = null
                    busy = false
                }
            }, enabled = !busy) {
                Text(stringResource(R.string.relay_forget))
            }
        }

        // A wall has no usable keyboard, and a pairing code is 570 characters.
        // Pasting is therefore the only realistic entry, so it gets a button of
        // its own rather than relying on the long-press menu nobody finds on a
        // panel mounted at eye height.
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = {
                val clip = context.getSystemService(android.content.ClipboardManager::class.java)
                    ?.primaryClip
                    ?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)
                    ?.coerceToText(context)
                    ?.toString()
                    ?.trim()
                if (!clip.isNullOrBlank()) payload = clip
            }) { Text(stringResource(R.string.relay_paste)) }
        }
        OutlinedTextField(
            value = payload,
            onValueChange = { payload = it },
            singleLine = true,
            placeholder = { Text(stringResource(R.string.relay_code_hint)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(Spacing.s))
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            singleLine = true,
            placeholder = { Text(stringResource(R.string.relay_address_hint)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = {
                    busy = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                val settings = SettingsStore.get(context)
                                RelayBinder(
                                    store = AndroidHubStore(context, settings),
                                    link = server.relay,
                                    identity = { settings.identity() },
                                ).bind(payload, address)
                            }.getOrElse {
                                // An unexpected throw is reported as "could not
                                // reach", which is what a network exception
                                // almost always is and the only reason a person
                                // can act on.
                                RelayBinder.Result.Refused(
                                    RelayBinder.Reason.UNREACHABLE, it.message ?: "",
                                )
                            }
                        }
                        outcome = result
                        if (result is RelayBinder.Result.Bound) {
                            payload = ""
                            address = ""
                            currentParent = withContext(Dispatchers.IO) {
                                SettingsStore.get(context).relayParentFlow.firstOrNullValue()
                            }
                        }
                        busy = false
                    }
                },
                enabled = !busy && payload.isNotBlank(),
            ) { Text(stringResource(if (busy) R.string.relay_working else R.string.relay_connect)) }
        }

        when (val result = outcome) {
            is RelayBinder.Result.Bound -> {
                Text(
                    stringResource(
                        if (result.reachable) R.string.relay_bound else R.string.relay_bound_unreachable,
                        result.label,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!result.reachable) SectionHint(stringResource(R.string.relay_unreachable_hint))
            }
            is RelayBinder.Result.Refused -> {
                Text(
                    stringResource(refusalText(result.reason), result.detail),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            null -> Unit
        }
    }
}

/**
 * The localized sentence for a refusal.
 *
 * Every reason has its own line rather than sharing one "could not connect",
 * because the fixes differ completely: an expired code needs a fresh code, a
 * wrong hub needs the right screen, and an unreachable address needs the
 * network. One sentence for all three would be a message a person cannot act on.
 */
private fun refusalText(reason: RelayBinder.Reason): Int = when (reason) {
    RelayBinder.Reason.NOT_A_CODE -> R.string.relay_err_not_a_code
    RelayBinder.Reason.BAD_ADDRESS -> R.string.relay_err_bad_address
    RelayBinder.Reason.UNREACHABLE -> R.string.relay_err_unreachable
    RelayBinder.Reason.UNREADABLE -> R.string.relay_err_unreadable
    RelayBinder.Reason.REFUSED -> R.string.relay_err_refused
    RelayBinder.Reason.WRONG_HUB -> R.string.relay_err_wrong_hub
}

/**
 * One value of a flow, without importing the operator into every caller.
 *
 * Kept here rather than using `first()` inline because two call sites in this
 * file need it and a missing import there produced an "unresolved reference"
 * that read like a coroutine problem rather than a missing line.
 */
private suspend fun kotlinx.coroutines.flow.Flow<String>.firstOrNullValue(): String =
    first()

