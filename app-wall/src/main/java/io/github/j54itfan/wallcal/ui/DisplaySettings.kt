package io.github.monthbirdapp.wallcal.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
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
import io.github.monthbirdapp.wallcal.R
import io.github.monthbirdapp.wallcal.data.CrashReporter
import io.github.monthbirdapp.wallcal.ui.theme.AppType
import io.github.monthbirdapp.wallcal.ui.theme.Spacing
import java.time.ZoneId

/**
 * The ONE entry for every localization/display knob: font size, language,
 * timezone, 12/24-hour clock, week start, temperature unit. All values live
 * in [io.github.monthbirdapp.wallcal.data.DisplayPrefs] and flow into every
 * screen and renderer from there.
 */
@Composable
fun DisplaySettings(vm: WallCalViewModel) {
    val fontScale by vm.fontScale.collectAsState()
    val language by vm.language.collectAsState()
    val timezone by vm.timezone.collectAsState()
    val clock24 by vm.clock24.collectAsState()
    val weekStart by vm.weekStart.collectAsState()
    val tempUnit by vm.tempUnit.collectAsState()
    var tzInput by remember(timezone) { mutableStateOf(timezone) }
    var tzError by remember { mutableStateOf(false) }

    Card(Modifier.fillMaxWidth().padding(horizontal = Spacing.l)) {
        Column(Modifier.padding(Spacing.l)) {
            Text(stringResource(R.string.display_language), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(Spacing.s))

            SettingLabel(stringResource(R.string.font_size))
            ChipRow {
                AppType.SCALES.forEach { scale ->
                    FilterChip(
                        selected = AppType.normalize(fontScale) == scale,
                        onClick = { vm.setFontScale(scale.toString()) },
                        label = { Text(stringResource(FONT_LABELS[scale] ?: R.string.font_standard)) },
                    )
                    Spacer(Modifier.width(Spacing.s))
                }
            }

            SettingLabel(stringResource(R.string.language))
            ChipRow {
                LANGS.forEach { (tag, labelRes) ->
                    FilterChip(
                        selected = language == tag,
                        onClick = {
                            vm.setLanguage(tag)
                            // Apply immediately (recreates the activity); the
                            // stored value is re-asserted on next app start.
                            androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                                androidx.core.os.LocaleListCompat.forLanguageTags(tag)
                            )
                        },
                        label = { Text(stringResource(labelRes)) },
                    )
                    Spacer(Modifier.width(Spacing.s))
                }
            }

            SettingLabel(stringResource(R.string.clock))
            ChipRow {
                listOf(true to R.string.clock_24, false to R.string.clock_12).forEach { (is24, labelRes) ->
                    FilterChip(
                        selected = clock24 == is24,
                        onClick = { vm.setClock24(is24) },
                        label = { Text(stringResource(labelRes)) },
                    )
                    Spacer(Modifier.width(Spacing.s))
                }
            }

            SettingLabel(stringResource(R.string.week_starts_on))
            ChipRow {
                listOf(
                    "" to R.string.week_locale,
                    "monday" to R.string.week_monday,
                    "sunday" to R.string.week_sunday,
                ).forEach { (tag, labelRes) ->
                    FilterChip(
                        selected = weekStart == tag,
                        onClick = { vm.setWeekStart(tag) },
                        label = { Text(stringResource(labelRes)) },
                    )
                    Spacer(Modifier.width(Spacing.s))
                }
            }

            SettingLabel(stringResource(R.string.temperature))
            ChipRow {
                listOf("C" to R.string.unit_c, "F" to R.string.unit_f).forEach { (unit, labelRes) ->
                    FilterChip(
                        selected = tempUnit == unit,
                        onClick = { vm.setTempUnit(unit) },
                        label = { Text(stringResource(labelRes)) },
                    )
                    Spacer(Modifier.width(Spacing.s))
                }
            }

            SettingLabel(stringResource(R.string.timezone_label))
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                OutlinedTextField(
                    value = tzInput,
                    onValueChange = {
                        tzInput = it
                        tzError = false
                    },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text(stringResource(R.string.timezone_hint)) },
                    isError = tzError,
                    supportingText = { if (tzError) Text(stringResource(R.string.timezone_error)) },
                )
                TextButton(onClick = {
                    val clean = tzInput.trim()
                    if (clean.isEmpty()) {
                        vm.setTimezone("")
                    } else {
                        val valid = runCatching { ZoneId.of(clean) }.isSuccess
                        tzError = !valid
                        if (valid) vm.setTimezone(clean)
                    }
                }) { Text(stringResource(R.string.save)) }
            }
            if (timezone.isNotBlank()) {
                Text(
                    stringResource(R.string.wall_clock_uses, timezone),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SettingLabel(text: String) {
    Spacer(Modifier.height(Spacing.s))
    Text(text, style = MaterialTheme.typography.bodySmall)
    Spacer(Modifier.height(Spacing.xs))
}

/** Horizontally scrollable chip row — keeps the settings card narrow-screen safe. */
@Composable
private fun ChipRow(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), content = content)
}

private val FONT_LABELS = mapOf(
    0.85f to R.string.font_small,
    1.0f to R.string.font_standard,
    1.15f to R.string.font_large,
    1.3f to R.string.font_xl,
)

private val LANGS = listOf(
    "" to R.string.lang_system,
    "en" to R.string.lang_en,
    "zh-CN" to R.string.lang_zh,
)

/** Last local crash report, if any; user can copy details into a bug report. */
@Composable
fun CrashCard(vm: WallCalViewModel) {
    val crash by vm.lastCrash.collectAsState()
    val report = crash ?: return
    val context = LocalContext.current

    Card(Modifier.fillMaxWidth().padding(horizontal = Spacing.l)) {
        Column(Modifier.padding(Spacing.l)) {
            Text(stringResource(R.string.last_crash), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(Spacing.s))
            Text(
                report.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            Row {
                TextButton(onClick = {
                    val text = runCatching { report.file.readText() }.getOrDefault(report.summary)
                    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                        as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("WallCal crash", text))
                }) { Text(stringResource(R.string.copy_details)) }
                TextButton(onClick = { vm.clearCrashReport() }) { Text(stringResource(R.string.dismiss)) }
            }
        }
    }
}
