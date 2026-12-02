package io.github.monthbirdapp.monthbird.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import io.github.monthbirdapp.monthbird.R
import io.github.monthbirdapp.monthbird.ui.theme.Spacing

/**
 * Shared settings building blocks — the wall unit's settings screen and the
 * controller's control screen are assembled from these, so both modes look
 * and behave the same and a style change is made once.
 */

/** Top bar of a settings-style screen: same surface as the wall status bar. */
@Composable
fun SettingsHeader(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.s, vertical = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.Filled.KeyboardArrowLeft,
                        contentDescription = stringResource(R.string.back_cd),
                    )
                }
            } else {
                Spacer(Modifier.width(Spacing.m))
            }
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            actions()
        }
        Hairline()
    }
}

/** Grouped settings card with an optional section title. */
@Composable
fun SettingsSection(
    title: String? = null,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(start = Spacing.xl, end = Spacing.xl, top = Spacing.l),
    ) {
        if (title != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(Spacing.s))
                }
                Text(
                    title.uppercase(),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.2.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(Spacing.s))
        }
        content()
        Spacer(Modifier.height(Spacing.l))
        Hairline()
    }
}

/** Title (+ optional caption) with a trailing switch. */
@Composable
fun SettingSwitchRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    description: String? = null,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (description != null) {
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Small caption above a control (chip row, slider…). */
@Composable
fun SettingLabel(text: String) {
    Spacer(Modifier.height(Spacing.s))
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(Spacing.xs))
}

/** A selectable chip option for [SettingChipRow]. */
data class ChipOption<T>(val value: T, val label: String)

/**
 * Horizontally scrollable single-select chip row. Used for view mode, skins,
 * clock format, week start, temperature, font size, language — anywhere a
 * setting has a small enum of choices.
 */
@Composable
fun <T> SettingChipRow(
    options: List<ChipOption<T>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        options.forEach { option ->
            val active = option.value == selected
            // Flat segmented style: tinted selection, no saturated pill fills.
            Text(
                option.label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                color = if (active) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(
                        if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                        else androidx.compose.ui.graphics.Color.Transparent
                    )
                    .clickable { onSelect(option.value) }
                    .padding(horizontal = Spacing.m, vertical = Spacing.xs),
            )
            Spacer(Modifier.width(Spacing.xs))
        }
    }
}

/** "30 s" / "1 min" — slideshow interval, localized. */
@Composable
fun intervalLabel(seconds: Int): String =
    if (seconds % 60 == 0) stringResource(R.string.interval_min, seconds / 60)
    else stringResource(R.string.interval_sec, seconds)

/** "5 min" — idle timeout, localized. */
@Composable
fun minutesLabel(minutes: Int): String = stringResource(R.string.interval_min, minutes)

/** Hairline rule used between flat sections. */
@Composable
fun Hairline() {
    Row(
        Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
    ) {}
}

/** Indented empty-state / hint text inside a section. */
@Composable
fun SectionHint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = Spacing.s),
    )
}

/**
 * Index entry that opens a sub-page. Settings pages stay at 3–4 sections
 * (DESIGN §6); anything longer is split behind one of these rows.
 */
@Composable
fun SettingsNavRow(
    title: String,
    summary: String? = null,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = Spacing.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(Spacing.m))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (summary != null) {
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    // Full token, no opacity: at 12–13sp the muted colour is
                    // already low contrast (readable across a room).
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        io.github.monthbirdapp.monthbird.ui.icons.WallIcons.ChevronRight.let { chevron ->
            Icon(
                chevron,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * OS-style display-size picker, shared by the wall's own settings and the
 * controller. [panelWidthDp]/[panelHeightDp] are the *native* logical size of
 * the wall panel; the list is derived from its aspect ratio, so a 16:10 wall
 * only offers 16:10 modes.
 */
@Composable
fun DisplaySizeChips(
    panelWidthDp: Int,
    panelHeightDp: Int,
    uiScale: String,
    onChange: (String) -> Unit,
) {
    val presets = androidx.compose.runtime.remember(panelWidthDp, panelHeightDp) {
        io.github.monthbirdapp.monthbird.data.DisplayScale.presets(panelWidthDp, panelHeightDp)
    }
    val selected = io.github.monthbirdapp.monthbird.data.DisplayScale
        .formatScale(io.github.monthbirdapp.monthbird.data.DisplayScale.parseScale(uiScale))
    val options = buildList {
        presets.forEach {
            add(ChipOption(io.github.monthbirdapp.monthbird.data.DisplayScale.formatScale(it.scale), it.label))
        }
        // A stored scale can predate this list (mode pruned, different panel):
        // show it as the active mode instead of leaving nothing selected.
        if (none { it.value == selected }) {
            val scale = io.github.monthbirdapp.monthbird.data.DisplayScale.parseScale(uiScale)
            val w = (panelWidthDp / scale).toInt()
            val h = (panelHeightDp / scale).toInt()
            add(0, ChipOption(selected, "$w × $h"))
        }
    }
    SettingLabel(stringResource(R.string.display_size))
    SettingChipRow(options = options, selected = selected, onSelect = onChange)
    io.github.monthbirdapp.monthbird.data.DisplayScale
        .ratioLabel(panelWidthDp, panelHeightDp)
        ?.let { ratio ->
            SectionHint(stringResource(R.string.display_size_hint, ratio))
        }
}
