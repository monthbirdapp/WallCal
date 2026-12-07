package com.monthbird.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.monthbird.app.R
import com.monthbird.app.speech.VoiceInput
import com.monthbird.app.ui.icons.WallIcons
import com.monthbird.app.ui.theme.Spacing
import com.monthbird.app.voice.WakeWord
import java.util.Locale
import androidx.compose.foundation.shape.RoundedCornerShape

/**
 * Runs voice input while the wall screen is actually visible.
 *
 * The whole point of this composable is what it does **not** do: it is the only
 * place a [VoiceInput] is created, and it lives inside a `DisposableEffect`, so
 * leaving the wall screen destroys the listener. A lifecycle observer closes the
 * remaining gap — a paused Activity keeps its composition — so "not on screen"
 * means "not listening" in fact and not only in intent.
 *
 * There is no service, no boot receiver and no foreground-notification
 * microphone, because a calendar that listens from a drawer is not the product
 * being sold here.
 *
 * The microphone permission is the `:voice` module's own: declared in its
 * manifest, so it merges into an APK only when the module is packaged, and
 * absent from a build that leaves the feature out. Asking for it happens in the
 * settings card, not here.
 *
 * @param onRequest recognised request text, already stripped of the wake phrase.
 */
@Composable
fun VoiceWakeHost(
    enabled: Boolean,
    locale: Locale = Locale.getDefault(),
    extraPhrases: String = "",
    onRequest: (String) -> Unit,
    onStatus: (VoiceInput.Status) -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Recreated only when the switch flips. Phrase edits are pushed into the
    // running listener below rather than triggering a rebuild, because
    // rebuilding a recogniser on every keystroke of a settings field is worse
    // than the one field it exists to serve.
    val input = remember(enabled) {
        if (enabled) VoiceInput(context = context, onRequest = onRequest, onStatus = onStatus)
        else null
    }

    // Destroyed with the composition. `stop` cancels and releases the
    // recogniser; nothing is left holding the microphone.
    DisposableEffect(input) {
        onDispose { input?.stop() }
    }

    DisposableEffect(lifecycleOwner, input) {
        val observer = LifecycleEventObserver { _, event ->
            if (!enabled) return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_RESUME ->
                    input?.apply { start(locale, WakeWord.phrases(locale, extraPhrases)) }
                Lifecycle.Event.ON_PAUSE -> input?.stop()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        // A lifecycle observer only receives events from the moment it is added.
        // This effect is usually composed while the Activity is *already*
        // resumed — the wall screen appearing does not produce a second
        // ON_RESUME — so without this the listener would never start until the
        // app was backgrounded and brought back. Read the current state instead
        // of waiting for an event that has already happened.
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            input?.apply { start(locale, WakeWord.phrases(locale, extraPhrases)) }
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            input?.stop()
        }
    }

    // Phrase edits while running restart with the new list, so what the settings
    // page shows is what the matcher uses without needing a trip back to the
    // home screen.
    LaunchedEffect(extraPhrases, locale, enabled) {
        val current = input ?: return@LaunchedEffect
        if (current.status.value == VoiceInput.Status.LISTENING ||
            current.status.value == VoiceInput.Status.AWAITING_REQUEST
        ) {
            current.stop()
            current.start(locale, WakeWord.phrases(locale, extraPhrases))
        }
    }
}

/**
 * The settings card for voice input.
 *
 * Three things it refuses to hide: that the feature is experimental, that it
 * only listens on this screen, and that it is useless without the assistant.
 * The last is checked live — an enabled switch with nowhere to send the question
 * is the failure this page exists to prevent.
 *
 * Unavailable is disabled with a reason, never hidden, matching the video and
 * speech controls. The three reasons are kept apart because the fixes differ: no
 * recogniser is unfixable, no permission is a dialog, no microphone is hardware.
 */
@Composable
fun WakeCard(vm: MonthbirdViewModel) {
    val context = LocalContext.current
    val on by vm.voiceWake.collectAsState()
    val phrases by vm.voiceWakePhrases.collectAsState()
    val assistantEndpoint by vm.assistantEndpoint.collectAsState()
    val assistantModel by vm.assistantModel.collectAsState()
    val assistantKeySet by vm.assistantKeySet.collectAsState()

    var reason by remember { mutableStateOf(VoiceInput.unavailableReason(context)) }
    // Re-checked when the switch flips: the permission may have been granted
    // elsewhere — or revoked — since the page was opened.
    LaunchedEffect(on) { reason = VoiceInput.unavailableReason(context) }

    val assistantReady = assistantEndpoint.isNotBlank() &&
        assistantModel.isNotBlank() && assistantKeySet
    val canListen = reason == null
    val locale = remember { Locale.getDefault() }
    val effective = remember(phrases, locale) { WakeWord.phrases(locale, phrases) }

    val askPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) reason = VoiceInput.unavailableReason(context) }

    SettingsSection(title = stringResource(R.string.wake_title), icon = WallIcons.Mic) {
        SettingSwitchRow(
            title = stringResource(R.string.wake_enable),
            checked = on,
            enabled = canListen && assistantReady,
            onChange = { vm.setVoiceWake(it) },
            description = stringResource(R.string.wake_desc),
        )
        SectionHint(stringResource(R.string.wake_experimental))

        when (reason) {
            VoiceInput.Reason.NO_RECOGNISER ->
                HintError(stringResource(R.string.wake_no_recogniser))
            VoiceInput.Reason.NO_PERMISSION -> {
                HintError(stringResource(R.string.wake_no_permission))
                TextButton(
                    onClick = { askPermission.launch(android.Manifest.permission.RECORD_AUDIO) },
                ) {
                    Text(stringResource(R.string.wake_grant))
                }
            }
            VoiceInput.Reason.NO_MICROPHONE ->
                HintError(stringResource(R.string.wake_no_microphone))
            null -> Unit
        }
        if (!assistantReady) {
            HintError(stringResource(R.string.wake_no_assistant))
        }

        if (on) {
            WakePhraseField(
                value = phrases,
                onCommit = { vm.setVoiceWakePhrases(it) },
            )
            SectionHint(stringResource(R.string.wake_phrases_current, effective.joinToString(" · ")))
        }
    }
}

/**
 * The extra-phrase field.
 *
 * Commits on focus loss and on the explicit save action rather than on every
 * keystroke: each write is a settings revision on the LAN protocol, and a
 * phrase typed at the wall should not be ten revisions. [onCommit] receives the
 * trimmed text; an empty value is a legitimate way to go back to the defaults.
 */
@Composable
private fun WakePhraseField(value: String, onCommit: (String) -> Unit) {
    var draft by remember(value) { mutableStateOf(value) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            singleLine = true,
            label = { Text(stringResource(R.string.wake_phrases)) },
            placeholder = { Text(stringResource(R.string.wake_phrases_hint)) },
            modifier = Modifier.weight(1f),
        )
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(
            enabled = draft.trim() != value,
            onClick = { onCommit(draft.trim()) },
        ) {
            Text(stringResource(R.string.save))
        }
    }
}

@Composable
private fun HintError(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
}

/**
 * What the wall heard, shown over the calendar while an answer is coming.
 *
 * A strip rather than a dialog for a concrete reason: the answer is being
 * composed and spoken, and covering the calendar with a modal to display "heard:
 * …" would hide the thing the person is standing in front of. It carries a
 * dismiss target so a misheard phrase can be cleared without waiting — but not
 * while [awaiting], because the wall is still listening and dismissing would
 * hide the prompt at the one moment it is needed.
 */
@Composable
fun HeardStrip(heard: String, awaiting: Boolean, onDismiss: () -> Unit) {
    Strip(
        text = if (awaiting) stringResource(R.string.wake_status_awaiting)
        else stringResource(R.string.wake_heard, heard),
        action = if (awaiting) null else stringResource(R.string.wake_dismiss),
        onDismiss = onDismiss,
    )
}

/** The prompt after a bare wake phrase: the wall is listening for the request. */
@Composable
fun AwaitingStrip() {
    Strip(text = stringResource(R.string.wake_status_awaiting), action = null, onDismiss = {})
}

@Composable
private fun Strip(text: String, action: String?, onDismiss: () -> Unit) {
    androidx.compose.foundation.layout.Box(
        Modifier
            .fillMaxWidth()
            .padding(Spacing.m),
        contentAlignment = androidx.compose.ui.Alignment.TopCenter,
    ) {
        androidx.compose.material3.Surface(
            shape = RoundedCornerShape(Spacing.controlSmallRadius),
            color = MaterialTheme.colorScheme.secondaryContainer,
            shadowElevation = 3.dp,
        ) {
            androidx.compose.foundation.layout.Row(
                Modifier.padding(horizontal = Spacing.m, vertical = Spacing.s),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.s),
            ) {
                Text(
                    text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                if (action != null) {
                    TextButton(onClick = onDismiss) { Text(action) }
                }
            }
        }
    }
}
