package com.monthbird.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.roundToInt
import com.monthbird.app.R
import com.monthbird.app.ui.icons.WallIcons
import com.monthbird.app.ui.theme.Spacing
import com.monthbird.app.ui.theme.Touch

/**
 * Four per-edge steppers for the frame's physical occlusion.
 *
 * The cause is physical: a frame's shell covers 10–20 dp of the panel and
 * those touches never reach the app, so content drawn there is unreachable.
 * Each edge is adjusted separately because shells are rarely symmetric, and
 * because the point of the control is to let someone push a value until the
 * content clears the bezel while watching the wall.
 *
 * [values] is left, top, right, bottom in dp; empty means "build default".
 * Every step is 4 dp: 1 dp changes are invisible across a room, and a free
 * numeric field on a wall panel is a text-entry problem with no keyboard.
 */
@Composable
fun EdgeInsetSteppers(
    values: List<Int>,
    onChange: (List<Int>) -> Unit,
) {
    // The stepped value must match what the wall draws with, so an unset list
    // starts from the default rather than from zero.
    val current = if (values.size == 4) values else DEFAULT_EDGES.toList()
    val labels = listOf(
        stringResource(R.string.edge_left),
        stringResource(R.string.edge_top),
        stringResource(R.string.edge_right),
        stringResource(R.string.edge_bottom),
    )
    // Two columns: four full-width rows on a 1280dp wall waste half the
    // measure, and the pairs read as a physical outline (left/right, top/bottom
    // would be better but the labels carry the meaning either way).
    Column {
        for (row in 0 until 2) {
            Row(Modifier.fillMaxWidth().padding(top = Spacing.s)) {
                for (col in 0 until 2) {
                    val index = row * 2 + col
                    EdgeStepper(
                        label = labels[index],
                        value = current[index],
                        enabled = true,
                        onChange = { next ->
                            onChange(current.toMutableList().also { it[index] = next })
                        },
                        modifier = Modifier.weight(1f),
                    )
                    if (col == 0) Spacer(Modifier.width(Spacing.l))
                }
            }
        }
        Row(Modifier.padding(top = Spacing.xs)) {
            Text(
                stringResource(R.string.edge_inset_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            // Only offered when there is something to clear: an unset wall
            // already draws with the defaults, so the control would do nothing.
            if (values.size == 4) {
                Text(
                    stringResource(R.string.edge_reset),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .heightIn(min = Touch.minTarget)
                        .clickable { onChange(emptyList()) }
                        .padding(horizontal = Spacing.m),
                )
            }
        }
    }
}

/** One labelled −/value/+ control. Both buttons are full touch targets. */
@Composable
private fun EdgeStepper(
    label: String,
    value: Int,
    enabled: Boolean,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val decLabel = stringResource(R.string.edge_decrease, label)
    val incLabel = stringResource(R.string.edge_increase, label)
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        // Fixed width, not weight: the two-column parent gives each cell
        // ~295dp, and the two buttons plus the value already claim 160dp of
        // it. A weighted label collapses to nothing and its text lands at the
        // neighbouring cell's left edge.
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(56.dp),
        )
        StepButton(
            increase = false,
            enabled = enabled && value > 0,
            contentDescription = decLabel,
            onClick = { onChange((value - EDGE_STEP).coerceAtLeast(0)) },
        )
        // Shown in physical pixels, because that is the unit the thing being
            // adjusted is measured in: the strip of bezel that covers the panel.
            // The stored value is dp (the protocol's unit), so a wall at 240 dpi
            // reads "0 px" at zero and "6 px" after one 4 dp step — the number
            // is what will actually disappear from the screen.
            val density = LocalDensity.current.density
        Text(
            stringResource(R.string.edge_value, (value * density).roundToInt()),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.width(64.dp),
        )
        StepButton(
            increase = true,
            enabled = enabled && value < MAX_EDGE_DP,
            contentDescription = incLabel,
            onClick = { onChange((value + EDGE_STEP).coerceAtMost(MAX_EDGE_DP)) },
        )
    }
}

@Composable
private fun StepButton(
    increase: Boolean,
    enabled: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
) {
    // Square, full touch target: a ±glyph at body size is ~10 dp of ink and
    // would be unhittable without the padding.
    Box(
        Modifier
            .size(Touch.minTarget)
            .clip(RoundedCornerShape(Spacing.microRadius))
            .background(
                if (enabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                else Color.Transparent
            )
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.material3.Icon(
            if (increase) WallIcons.Plus else WallIcons.Minus,
            contentDescription = null,
            tint = if (enabled) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
            modifier = Modifier.size(16.dp),
        )
    }
}

/** 4 dp per tap; matches [EdgeInsetCodec]'s range. */
private const val EDGE_STEP = 4
private const val MAX_EDGE_DP = 96

/**
 * The wall's default when nothing is stored — read from the protocol, not
 * copied.
 *
 * This was a fourth hand-maintained copy of the same four numbers, with a
 * comment saying it "must equal" two others. When the default went from 24 dp
 * to zero, three copies were updated and this one was missed: the settings page
 * then showed "24 dp" for a wall that was drawing zero, which is worse than a
 * stale number because it invites the user to "fix" a problem that does not
 * exist.
 */
private val DEFAULT_EDGES: IntArray =
    com.monthbird.app.hub.lan.HubProtocol.DEFAULT_EDGE_INSETS.toIntArray()
