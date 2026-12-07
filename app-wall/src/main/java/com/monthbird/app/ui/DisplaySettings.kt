package com.monthbird.app.ui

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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.monthbird.app.R
import com.monthbird.app.ui.theme.AppType
import java.time.ZoneId
import com.monthbird.app.ui.icons.WallIcons
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import com.monthbird.app.ui.theme.Spacing

/**
 * The ONE entry for every localization/display knob: font size, language,
 * timezone, 12/24-hour clock, week start, temperature unit. All values live
 * in [com.monthbird.app.data.DisplayPrefs] and flow into every
 * screen and renderer from there.
 */
@Composable
fun DisplaySettings(vm: MonthbirdViewModel) {
    val fontScale by vm.fontScale.collectAsState()
    val uiScale by vm.uiScale.collectAsState()
    val language by vm.language.collectAsState()
    val timezone by vm.timezone.collectAsState()
    val autoTimezone by vm.autoTimezone.collectAsState()
    val tzFromNetwork by vm.timezoneFromNetwork.collectAsState()
    val clock24 by vm.clock24.collectAsState()
    val weekStart by vm.weekStart.collectAsState()
    val tempUnit by vm.tempUnit.collectAsState()
    val motionMode by vm.motionMode.collectAsState()
    val edgeInsets by vm.edgeInsets.collectAsState()
    val context = LocalContext.current
    val motionTier = remember { com.monthbird.app.data.DeviceProfile.tier(context) }
    val effectiveMotion =
        com.monthbird.app.ui.theme.MotionMode.from(motionMode, motionTier).id
    var tzInput by remember(timezone) { mutableStateOf(timezone) }
    var tzError by remember { mutableStateOf(false) }

    // Native (pre-scale) window size: the preset list is expressed in these
    // units, and the chosen one becomes the density multiplier.
    val config = LocalConfiguration.current

    SettingsSection(title = stringResource(R.string.display_language), icon = WallIcons.Sliders) {
        DisplaySizeChips(
            panelWidthDp = config.screenWidthDp,
            panelHeightDp = config.screenHeightDp,
            uiScale = uiScale,
            onChange = vm::setUiScale,
        )

        // Panel geometry, like the size picker above: how much of the screen
        // the frame covers is a property of this wall, not a preference.
        SettingLabel(stringResource(R.string.edge_insets))
        EdgeInsetSteppers(values = edgeInsets, onChange = vm::setEdgeInsets)

        // Mounting orientation. Placed next to the panel geometry because it is
        // the same kind of fact — how this particular piece of hardware sits —
        // and because a device with no gravity sensor has no other way to
        // change it.
        val rotation by vm.rotation.collectAsState()
        SettingLabel(stringResource(R.string.panel_orientation))
        SettingChipRow(
            options = listOf(
                ChipOption("auto", stringResource(R.string.orientation_auto)),
                ChipOption("0", stringResource(R.string.orientation_portrait)),
                ChipOption("180", stringResource(R.string.orientation_portrait_flipped)),
                ChipOption("90", stringResource(R.string.orientation_landscape)),
                ChipOption("270", stringResource(R.string.orientation_landscape_flipped)),
            ),
            selected = rotation,
            onSelect = { vm.setRotation(it) },
        )
        Text(
            stringResource(R.string.orientation_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // BAR_HEIGHT_MODES §1: three discrete tiers, both bars linked by
        // default (thin top + thick bottom is a legit combo — tune each
        // separately if you must; the chips below set both at once).
        val navHeight by vm.navHeight.collectAsState()
        val statusBarHeight by vm.statusBarHeight.collectAsState()
        val tierIdx = com.monthbird.app.hub.settings.BarTiers
            .nearestIndex(navHeight, com.monthbird.app.hub.settings.BarTiers.NAV)
        SettingLabel(stringResource(R.string.nav_height_title))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            val labels = listOf(
                stringResource(R.string.bar_tier_compact),
                stringResource(R.string.bar_tier_normal),
                stringResource(R.string.bar_tier_relaxed),
            )
            for (i in labels.indices) {
                val selected = tierIdx == i
                Box(
                    Modifier
                        .clip(RoundedCornerShape(Spacing.controlSmallRadius))
                        .background(
                            if (selected) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant,
                        )
                        .combinedClickable(onClick = {
                            // Linked by default: one tap moves both bars.
                            vm.setNavHeight(com.monthbird.app.hub.settings.BarTiers.NAV[i])
                            vm.setStatusBarHeight(com.monthbird.app.hub.settings.BarTiers.STATUS[i])
                        })
                        .padding(horizontal = Spacing.m, vertical = Spacing.s),
                ) {
                    Text(
                        labels[i],
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
        Text(
            stringResource(R.string.bar_tier_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // NAVBAR_CONTENT §3.2: the centre group's slot gap, design px.
        // Continuous (8-48), not tiers — spacing is a taste dial.
        val navGap by vm.navGap.collectAsState()
        SettingLabel(stringResource(R.string.nav_gap_title))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(Spacing.controlSmallRadius))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .combinedClickable(onClick = { vm.setNavGap(navGap - 4) })
                    .padding(horizontal = Spacing.m, vertical = Spacing.s),
            ) { Text("-", style = MaterialTheme.typography.bodyLarge) }
            Text(
                stringResource(R.string.nav_gap_value, navGap),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = Spacing.m),
            )
            Box(
                Modifier
                    .clip(RoundedCornerShape(Spacing.controlSmallRadius))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .combinedClickable(onClick = { vm.setNavGap(navGap + 4) })
                    .padding(horizontal = Spacing.m, vertical = Spacing.s),
            ) { Text("+", style = MaterialTheme.typography.bodyLarge) }
        }

        // Home's fixed view (产品决定 2026-12-06): Home always shows this;
        // the app list's calendar pages keep their own view, both share the
        // event set and selected date.
        val homeMode by vm.homeMode.collectAsState()
        SettingLabel(stringResource(R.string.home_mode_title))
        SettingChipRow(
            options = listOf(
                ChipOption("month", stringResource(R.string.entry_month)),
                ChipOption("week", stringResource(R.string.entry_week)),
                ChipOption("timeline", stringResource(R.string.entry_timeline)),
                ChipOption("board", stringResource(R.string.entry_board)),
            ),
            selected = homeMode,
            onSelect = { vm.setHomeMode(it) },
        )
        Text(
            stringResource(R.string.home_mode_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        SettingLabel(stringResource(R.string.motion_mode))
        SettingChipRow(
            options = listOf(
                ChipOption("speed", stringResource(R.string.motion_speed)),
                ChipOption("balanced", stringResource(R.string.motion_balanced)),
                ChipOption("comfort", stringResource(R.string.motion_comfort)),
            ),
            selected = effectiveMotion,
            onSelect = { vm.setMotionMode(it) },
        )
        Text(
            stringResource(R.string.motion_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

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

        // Automatic time zone. Placed here rather than on its own page because
        // it is the answer to the field directly above it: "I don't want to type
        // a zone id." The hint changes with who set the current zone, because the
        // switch means different things in the two cases and a single fixed
        // sentence made it look broken in one of them.
        SettingSwitchRow(
            title = stringResource(R.string.auto_timezone),
            checked = autoTimezone,
            onChange = { vm.setAutoTimezone(it) },
            description = when {
                !autoTimezone -> stringResource(R.string.auto_timezone_desc)
                timezone.isNotBlank() && !tzFromNetwork ->
                    stringResource(R.string.auto_timezone_manual_wins, timezone)
                timezone.isNotBlank() ->
                    stringResource(R.string.auto_timezone_network_set, timezone)
                else -> stringResource(R.string.auto_timezone_desc)
            },
        )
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
fun CrashCard(vm: MonthbirdViewModel) {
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
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Monthbird crash", text))
            }) { Text(stringResource(R.string.copy_details)) }
            TextButton(onClick = { vm.clearCrashReport() }) {
                Text(stringResource(R.string.dismiss))
            }
        }
    }
}
