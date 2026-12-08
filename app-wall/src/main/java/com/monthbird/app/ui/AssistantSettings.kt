package com.monthbird.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.monthbird.app.R
import com.monthbird.app.ui.icons.WallIcons
import com.monthbird.app.ui.theme.Spacing

/**
 * The assistant: configure a model, then talk to it.
 *
 * What this page is careful about, all of it a consequence of shipping no API key
 * and no model:
 *
 *  - **Unconfigured is the first state, and it is not an error.** Endpoint, model
 *    and key are three text fields; until all three are filled the conversation
 *    box is disabled with the reason, so a person never types a question into a
 *    control that will fail.
 *  - **The key is write-only.** Stored, never read back, shown only as "stored".
 *  - **A skill is plain text the household writes.** It is appended to the system
 *    prompt verbatim; the app ships no example, because an example reads as
 *    guidance we endorse.
 *  - **The feature is labelled experimental**, in the card and in the privacy
 *    text, because it sends the household's calendar content to a service of
 *    their choosing.
 *
 * The conversation is deliberately plain: a scroll of alternating lines and one
 * input. It is not a product surface — it is a way to ask the wall a question,
 * and anything more (history, threads, renaming) would be a chat app bolted to a
 * calendar.
 */
@Composable
fun AssistantCard(vm: MonthbirdViewModel) {
    val endpoint by vm.assistantEndpoint.collectAsState()
    val model by vm.assistantModel.collectAsState()
    val keySet by vm.assistantKeySet.collectAsState()
    val skill by vm.assistantSkill.collectAsState()
    val chat by vm.chat.collectAsState()
    val asking by vm.asking.collectAsState()

    val configured = endpoint.isNotBlank() && model.isNotBlank() && keySet

    val entryVisible by vm.assistantEntry.collectAsState()

    SettingsSection(title = stringResource(R.string.assistant_title), icon = WallIcons.Sliders) {
        // ASSISTANT_IDENTITY §7: the entry switch lives where the orb's menu
        // sends people. Hiding is per panel and removes only the bird — the
        // conversation below keeps working.
        SettingSwitchRow(
            title = stringResource(R.string.assistant_entry_visible),
            checked = entryVisible,
            enabled = true,
            onChange = { vm.setAssistantEntry(it) },
            description = stringResource(R.string.assistant_entry_desc),
        )
        Text(
            stringResource(R.string.assistant_experimental),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.assistant_no_key_shipped),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(Spacing.s))
        AssistantField(
            label = stringResource(R.string.assistant_endpoint),
            value = endpoint,
            placeholder = "https://…/v1",
            onSave = { vm.setAssistantEndpoint(it) },
        )
        AssistantField(
            label = stringResource(R.string.assistant_model),
            value = model,
            placeholder = "your-model-name",
            onSave = { vm.setAssistantModel(it) },
        )
        AssistantKeyField(keySet = keySet, onSave = { vm.setAssistantKey(it) })
        AssistantSkillField(skill = skill, onSave = { vm.setAssistantSkill(it) })

        Spacer(Modifier.height(Spacing.l))
        if (!configured) {
            Text(
                stringResource(R.string.assistant_not_configured),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        // The conversation, only once it can work.
        if (configured) {
            Spacer(Modifier.height(Spacing.m))
            for (line in chat) {
                ChatBubble(line)
            }
            if (asking) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.height(16.dp).padding(end = Spacing.s))
                    Text(
                        stringResource(R.string.assistant_thinking),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            var draft by remember { mutableStateOf("") }
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                label = { Text(stringResource(R.string.assistant_ask)) },
                enabled = !asking,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (chat.isNotEmpty()) {
                    TextButton(onClick = { vm.clearChat() }) {
                        Text(stringResource(R.string.assistant_clear))
                    }
                }
                TextButton(
                    enabled = !asking && draft.isNotBlank(),
                    onClick = {
                        vm.ask(draft)
                        draft = ""
                    },
                ) {
                    Text(stringResource(R.string.assistant_send))
                }
            }
        }
    }
}

@Composable
private fun ChatBubble(line: MonthbirdViewModel.ChatLine) {
    val mine = line is MonthbirdViewModel.ChatLine.You
    val text = when (line) {
        is MonthbirdViewModel.ChatLine.You -> line.text
        is MonthbirdViewModel.ChatLine.It -> line.text
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = Spacing.xs / 2),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(Spacing.chipRadius),
            color = if (mine) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
            else MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth(0.9f),
        ) {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = Spacing.m, vertical = Spacing.s),
            )
        }
    }
}

/** A labelled text field with an explicit save, so a half-typed URL is not stored. */
@Composable
private fun AssistantField(
    label: String,
    value: String,
    placeholder: String,
    onSave: (String) -> Unit,
) {
    var draft by remember(value) { mutableStateOf(value) }
    Column {
        SettingLabel(label)
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            singleLine = true,
            placeholder = { Text(placeholder) },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(enabled = draft != value, onClick = { onSave(draft) }) {
                Text(stringResource(R.string.save))
            }
        }
    }
}

@Composable
private fun AssistantKeyField(keySet: Boolean, onSave: (String) -> Unit) {
    var draft by remember { mutableStateOf("") }
    Column {
        SettingLabel(
            if (keySet) stringResource(R.string.assistant_key_set)
            else stringResource(R.string.assistant_key),
        )
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            placeholder = { Text(if (keySet) "••••••••" else stringResource(R.string.assistant_key_hint)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(enabled = draft.isNotBlank(), onClick = {
                onSave(draft)
                // Clear after saving: a key left in a text box is a key in a
                // screenshot.
                draft = ""
            }) {
                Text(stringResource(R.string.save))
            }
            if (keySet) {
                TextButton(onClick = { onSave("") }) {
                    Text(stringResource(R.string.assistant_key_clear))
                }
            }
        }
    }
}

@Composable
private fun AssistantSkillField(skill: String, onSave: (String) -> Unit) {
    var draft by remember(skill) { mutableStateOf(skill) }
    Column {
        SettingLabel(stringResource(R.string.assistant_skill))
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            minLines = 2,
            label = { Text(stringResource(R.string.assistant_skill_hint)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(enabled = draft != skill, onClick = { onSave(draft) }) {
                Text(stringResource(R.string.save))
            }
        }
    }
}
