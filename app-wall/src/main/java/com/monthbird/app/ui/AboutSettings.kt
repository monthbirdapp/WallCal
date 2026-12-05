package com.monthbird.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import com.monthbird.app.R
import com.monthbird.app.MonthbirdApp
import com.monthbird.app.data.DisplayScale
import com.monthbird.app.ui.icons.WallIcons
import com.monthbird.app.ui.theme.Spacing
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Privacy, feedback, help and version — the non-feature surface a real
 * product needs. Privacy and licenses live in dialogs so the settings page
 * stays scannable; feedback is an explicit email draft (no silent upload).
 */
@Composable
fun AboutSettings(vm: MonthbirdViewModel) {
    val role by vm.role.collectAsState()
    val feeds by vm.feeds.collectAsState()
    val lastSync by vm.lastSync.collectAsState()
    val skin by vm.skin.collectAsState()
    val uiScale by vm.uiScale.collectAsState()
    val fontScale by vm.fontScale.collectAsState()
    val crash by vm.lastCrash.collectAsState()

    AboutContent(
        role = role,
        feeds = feeds.size,
        lastSync = lastSync,
        skin = skin,
        uiScale = uiScale,
        fontScale = fontScale,
        hasCrash = crash != null,
    )
}

/**
 * Role-agnostic body: the wall reads its own settings, the controller passes
 * the wall's published state (and its own role string).
 */
@Composable
fun AboutContent(
    role: String?,
    feeds: Int,
    lastSync: Long,
    skin: String,
    uiScale: String,
    fontScale: String,
    hasCrash: Boolean,
) {
    val context = LocalContext.current

    var showPrivacy by remember { mutableStateOf(false) }
    var showLicenses by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    var noMail by remember { mutableStateOf(false) }

    val diagnostics = remember(role, feeds, lastSync, skin, uiScale, fontScale, hasCrash) {
        diagnostics(
            context = context,
            role = role,
            feeds = feeds,
            lastSync = lastSync,
            skin = skin,
            uiScale = uiScale,
            fontScale = fontScale,
            hasCrash = hasCrash,
        )
    }

    if (showPrivacy) {
        TextDialog(
            title = stringResource(R.string.privacy_policy),
            text = privacyText(context),
            onClose = { showPrivacy = false },
        )
    }
    if (showLicenses) {
        TextDialog(
            title = stringResource(R.string.licenses),
            text = stringResource(R.string.licenses_body),
            onClose = { showLicenses = false },
        )
    }

    SettingsSection(title = stringResource(R.string.privacy_title), icon = WallIcons.Lock) {
        Text(
            stringResource(R.string.privacy_policy_summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = { showPrivacy = true }) {
            Text(stringResource(R.string.privacy_policy))
        }
    }

    val sendButtonLabel = stringResource(R.string.send_feedback)
    val mailSubject = stringResource(R.string.feedback_subject)
    val mailIntro = stringResource(R.string.feedback_intro)
    val mailDiagLabel = stringResource(R.string.feedback_diagnostics_label)
    val mailTo = stringResource(R.string.feedback_email)

    SettingsSection(title = stringResource(R.string.feedback_title), icon = WallIcons.Message) {
        TextButton(onClick = {
            val body = mailIntro + "\n\n" + mailDiagLabel + "\n" + diagnostics
            val intent = Intent(Intent.ACTION_SENDTO).apply {
                // The recipient belongs in the URI: some mail clients ignore
                // EXTRA_EMAIL, and a bare "mailto:" opens an empty draft.
                data = Uri.parse("mailto:$mailTo")
                putExtra(Intent.EXTRA_EMAIL, arrayOf(mailTo))
                putExtra(Intent.EXTRA_SUBJECT, mailSubject)
                putExtra(Intent.EXTRA_TEXT, body)
            }
            val opened = runCatching { context.startActivity(intent) }.isSuccess
            if (!opened) {
                copy(context, diagnostics)
                noMail = true
            }
        }) {
            Text(sendButtonLabel)
        }
        TextButton(onClick = {
            copy(context, diagnostics)
            copied = true
        }) {
            Text(stringResource(R.string.copy_diagnostics))
        }
        if (copied) {
            Text(
                stringResource(R.string.diagnostics_copied),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (noMail) {
            Text(
                stringResource(R.string.no_email_app),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        SectionHint(stringResource(R.string.feedback_hint))
    }

    SettingsSection(title = stringResource(R.string.help_title), icon = WallIcons.Info) {
        HelpItem(R.string.help_ics_title, R.string.help_ics_body)
        HelpItem(R.string.help_sync_title, R.string.help_sync_body)
        HelpItem(R.string.help_pair_title, R.string.help_pair_body)
        HelpItem(R.string.help_kiosk_title, R.string.help_kiosk_body)
    }

    SettingsSection(title = stringResource(R.string.about_title), icon = WallIcons.Info) {
        val (versionName, versionCode) = version(context)
        Text(
            stringResource(R.string.about_version, versionName, versionCode),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = { showLicenses = true }) {
            Text(stringResource(R.string.licenses))
        }
    }
}

@Composable
private fun HelpItem(title: Int, body: Int) {
    Column(Modifier.padding(bottom = Spacing.m)) {
        Text(stringResource(title), style = MaterialTheme.typography.bodyMedium)
        Text(
            stringResource(body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Scrollable legal/README text in a dialog: works on wall and phone widths. */
@Composable
private fun TextDialog(title: String, text: String, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(
                Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(text, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = onClose) { Text(stringResource(R.string.close)) }
        },
    )
}

private fun privacyText(context: Context): String =
    runCatching {
        context.resources.openRawResource(R.raw.privacy)
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
    }.getOrElse { context.getString(R.string.privacy_load_failed) }

/** Copies to the clipboard; true when the system accepted it. */
private fun copy(context: Context, text: String): Boolean = runCatching {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    cm.setPrimaryClip(android.content.ClipData.newPlainText("Monthbird diagnostics", text))
}.isSuccess

private fun version(context: Context): Pair<String, Long> = runCatching {
    val info = if (Build.VERSION.SDK_INT >= 33) {
        context.packageManager.getPackageInfo(
            context.packageName,
            android.content.pm.PackageManager.PackageInfoFlags.of(0),
        )
    } else {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0)
    }
    val name = info.versionName ?: ""
    val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode
    else @Suppress("DEPRECATION") info.versionCode.toLong()
    name to code
}.getOrDefault("" to 0L)

/**
 * Everything a maintainer needs to reproduce a layout/refresh problem, and
 * nothing private: no calendar titles, no events, no feed URLs, no notes.
 */
private fun diagnostics(
    context: Context,
    role: String?,
    feeds: Int,
    lastSync: Long,
    skin: String,
    uiScale: String,
    fontScale: String,
    hasCrash: Boolean,
): String {
    val (name, code) = version(context)
    val roleText = when (role) {
        MonthbirdApp.ROLE_WALL -> "wall"
        MonthbirdApp.ROLE_CONTROL -> "controller"
        else -> "unset"
    }
    val config = context.resources.configuration
    val syncText = if (lastSync == 0L) {
        context.getString(R.string.feeds_never_synced)
    } else {
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(lastSync))
    }
    return listOf(
        context.getString(R.string.diag_version, name, code),
        context.getString(R.string.diag_role, roleText),
        context.getString(
            R.string.diag_android,
            Build.VERSION.RELEASE ?: "?",
            Build.VERSION.SDK_INT,
            "${Build.MANUFACTURER} ${Build.MODEL}",
        ),
        context.getString(
            R.string.diag_screen,
            config.screenWidthDp,
            config.screenHeightDp,
            DisplayScale.formatScale(DisplayScale.parseScale(uiScale)),
            fontScale,
        ),
        context.getString(R.string.diag_data, feeds, syncText),
        context.getString(
            R.string.diag_style,
            Locale.getDefault().toLanguageTag(),
            skin,
            context.getString(if (hasCrash) R.string.yes else R.string.no),
        ),
    ).joinToString("\n")
}

/**
 * The device's own report of itself, as read-only rows plus one copy button.
 *
 * This is a support surface, not a settings surface: nothing here is a control.
 * It exists because a wall in someone's kitchen cannot run adb, and each round
 * trip of "what does it say under About?" costs a day. The groups are ordered
 * the way a person debugs — hardware, then what they see, then whether it can
 * reach the network, then what it was allowed to do, then whether it has room
 * left, then whether the process looks healthy.
 *
 * Rows that answer "is this working?" carry [SelfCheck.Item.ok]; a false one is
 * called out at the top rather than left for the reader to find. A page of grey
 * facts where one line matters is a page of grey facts.
 */
@Composable
fun SelfCheckSection(role: String?, displayZone: String = "") {
    val context = LocalContext.current
    val items = remember(role, displayZone) {
        com.monthbird.app.data.SelfCheck.report(context, role, displayZone)
    }
    var copied by remember { mutableStateOf(false) }
    val attention = items.filter { it.ok == false }

    SettingsSection(title = stringResource(R.string.selfcheck_title), icon = WallIcons.Diagnostics) {
        if (attention.isNotEmpty()) {
            Text(
                stringResource(R.string.selfcheck_attention),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
            )
            attention.forEach { item ->
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        item.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        item.value,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        SectionHint(stringResource(R.string.selfcheck_hint))

        // Grouped in the enum's order, so the page and the copied text agree.
        com.monthbird.app.data.SelfCheck.Group.entries.forEach { group ->
            val rows = items.filter { it.group == group }
            if (rows.isEmpty()) return@forEach
            SettingLabel(
                stringResource(
                    when (group) {
                        com.monthbird.app.data.SelfCheck.Group.DEVICE -> R.string.selfcheck_group_device
                        com.monthbird.app.data.SelfCheck.Group.DISPLAY -> R.string.selfcheck_group_display
                        com.monthbird.app.data.SelfCheck.Group.NETWORK -> R.string.selfcheck_group_network
                        com.monthbird.app.data.SelfCheck.Group.PERMISSIONS -> R.string.selfcheck_group_permissions
                        com.monthbird.app.data.SelfCheck.Group.STORAGE -> R.string.selfcheck_group_storage
                        com.monthbird.app.data.SelfCheck.Group.RUNTIME -> R.string.selfcheck_group_runtime
                        com.monthbird.app.data.SelfCheck.Group.APP -> R.string.selfcheck_group_app
                    }
                )
            )
            rows.forEach { item ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(
                        item.label,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        item.value,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (item.ok == false) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        TextButton(onClick = {
            copied = copy(
                context,
                com.monthbird.app.data.SelfCheck.toText(context, items),
            )
        }) {
            Text(
                stringResource(
                    if (copied) R.string.selfcheck_copied else R.string.selfcheck_copy
                )
            )
        }
    }
}

/**
 * Network location: where the last fix put this wall, and a way to ask again.
 *
 * Kept as its own section rather than a row inside [SelfCheckSection] because
 * it is the one diagnostic that is also an action — everything else on that
 * page is a fact, and mixing a button into a list of facts is how a reader
 * stops trusting the list to be read-only.
 */
@Composable
fun GeoFixSection(vm: com.monthbird.app.ui.MonthbirdViewModel) {
    val fix by vm.geoFix.collectAsState()
    val autoZone by vm.autoTimezone.collectAsState()
    val autoLoc by vm.autoLocation.collectAsState()
    val context = LocalContext.current

    SettingsSection(title = stringResource(R.string.selfcheck_geo), icon = WallIcons.Wifi) {
        if (!autoZone && !autoLoc) {
            SectionHint(stringResource(R.string.auto_location_desc))
        }
        val last = fix
        if (last == null) {
            Text(
                stringResource(R.string.selfcheck_geo_none),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            val when_ = remember(last.at) {
                java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                    .withZone(java.time.ZoneId.systemDefault())
                    .format(java.time.Instant.ofEpochMilli(last.at))
            }
            Text(
                stringResource(
                    R.string.selfcheck_geo_value,
                    last.fix.city.ifBlank { "?" },
                    last.fix.zoneId.ifBlank { "-" },
                    last.source,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                when_,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = { vm.refreshGeoFix() }) {
            Text(stringResource(R.string.selfcheck_geo_refresh))
        }
    }
}
