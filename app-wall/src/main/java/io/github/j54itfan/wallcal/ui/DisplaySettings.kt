package io.github.monthbirdapp.wallcal.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.monthbirdapp.wallcal.R
import io.github.monthbirdapp.wallcal.data.DisplayScale
import io.github.monthbirdapp.wallcal.ui.theme.AppType
import java.time.ZoneId
import io.github.monthbirdapp.wallcal.ui.icons.WallIcons

/**
 * The ONE entry for every localization/display knob: font size, language,
 * timezone, 12/24-hour clock, week start, temperature unit. All values live
 * in [io.github.monthbirdapp.wallcal.data.DisplayPrefs] and flow into every
 * screen and renderer from there.
 */
@Composable
fun DisplaySettings(vm: WallCalViewModel) {
    val fontScale by vm.fontScale.collectAsState()
    val uiScale by vm.uiScale.collectAsState()
    val language by vm.language.collectAsState()
    val timezone by vm.timezone.collectAsState()
    val clock24 by vm.clock24.collectAsState()
    val weekStart by vm.weekStart.collectAsState()
    val tempUnit by vm.tempUnit.collectAsState()
    var tzInput by remember(timezone) { mutableStateOf(timezone) }
    var tzError by remember { mutableStateOf(false) }

    // Native (pre-scale) window size: the preset list is expressed in these
    // units, and the chosen one becomes the density multiplier.
    val config = LocalConfiguration.current
    val presets = remember(config.screenWidthDp, config.screenHeightDp) {
        DisplayScale.presets(config.screenWidthDp, config.screenHeightDp)
    }
    val ratio = remember(config.screenWidthDp, config.screenHeightDp) {
        DisplayScale.ratioLabel(config.screenWidthDp, config.screenHeightDp)
    }
    val selectedScale = DisplayScale.formatScale(DisplayScale.parseScale(uiScale))
    // A stored scale can predate the current list (a mode later pruned, or a
    // different panel). Show it as the active mode instead of hiding it.
    val options = buildList {
        presets.forEach { add(ChipOption(DisplayScale.formatScale(it.scale), it.label)) }
        if (none { it.value == selectedScale }) {
            val scale = DisplayScale.parseScale(uiScale)
            val w = (config.screenWidthDp / scale).toInt()
            val h = (config.screenHeightDp / scale).toInt()
            add(0, ChipOption(selectedScale, "$w × $h"))
        }
    }

    SettingsSection(title = stringResource(R.string.display_language), icon = WallIcons.Sliders) {
        SettingLabel(stringResource(R.string.display_size))
        SettingChipRow(
            options = options,
            selected = selectedScale,
            onSelect = { vm.setUiScale(it) },
        )
        if (ratio != null) {
            SectionHint(stringResource(R.string.display_size_hint, ratio))
        }

        SettingLabel(stringResource(R.string.font_size))
        SettingChipRow(
            options = AppType.SCALES.map {
                ChipOption(it.toString(), stringResource(FONT_LABEL_RES[it] ?: R.string.font_standard))
            },
            selected = fontScale,
            onSelect = { vm.setFontScale(it) },
        )

        SettingLabel(stringResource(R.string.language))
        SettingChipRow(
            options = LANGS.map { (tag, res) -> ChipOption(tag, stringResource(res)) },
            selected = language,
            onSelect = {
                vm.setLanguage(it)
                // Apply immediately (recreates the activity); the stored value
                // is re-asserted on next app start.
                androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                    androidx.core.os.LocaleListCompat.forLanguageTags(it)
                )
            },
        )

        SettingLabel(stringResource(R.string.clock))
        SettingChipRow(
            options = listOf(
                ChipOption(true, stringResource(R.string.clock_24)),
                ChipOption(false, stringResource(R.string.clock_12)),
            ),
            selected = clock24,
            onSelect = { vm.setClock24(it) },
        )

        SettingLabel(stringResource(R.string.week_starts_on))
        SettingChipRow(
            options = listOf(
                ChipOption("", stringResource(R.string.week_locale)),
                ChipOption("monday", stringResource(R.string.week_monday)),
                ChipOption("sunday", stringResource(R.string.week_sunday)),
            ),
            selected = weekStart,
            onSelect = { vm.setWeekStart(it) },
        )

        SettingLabel(stringResource(R.string.temperature))
        SettingChipRow(
            options = listOf(
                ChipOption("C", stringResource(R.string.unit_c)),
                ChipOption("F", stringResource(R.string.unit_f)),
            ),
            selected = tempUnit,
            onSelect = { vm.setTempUnit(it) },
        )

        SettingLabel(stringResource(R.string.timezone_label))
        Row(verticalAlignment = Alignment.CenterVertically) {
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
                supportingText = {
                    if (tzError) Text(stringResource(R.string.timezone_error))
                },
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

private val FONT_LABEL_RES = mapOf(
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

    SettingsSection(title = stringResource(R.string.last_crash), icon = WallIcons.Diagnostics) {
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
            TextButton(onClick = { vm.clearCrashReport() }) {
                Text(stringResource(R.string.dismiss))
            }
        }
    }
}
