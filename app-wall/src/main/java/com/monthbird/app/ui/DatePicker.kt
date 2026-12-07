package com.monthbird.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.monthbird.app.ui.theme.designPx
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle as JavaTextStyle
import java.util.Locale

/**
 * DATE_PICKER v1.0 (2026-12-08): the header title of every view opens this
 * one jump panel — `‹ ›` steps ±1, the title jumps anywhere. Three sections
 * on one screen (months 4x3, day grid 6x7), plus the year grid as a sub-state
 * that replaces the middle when the year number itself is tapped.
 *
 * The panel does NOT know which view opened it (§4.2): it only produces one
 * LocalDate; the caller decides what "jump to that day" means for its view.
 *
 * A Compose overlay, not a classic View: ~54 nodes, well under the 200-draw
 * budget, and the panel reuses the palette/theme the other Compose chrome
 * uses. No animations anywhere (§4) — MODULE_SYSTEM forbids scrim alpha
 * animation in perf mode, so both modes get the same instant swap.
 */
@Composable
fun DatePickerPanel(
    initial: LocalDate,
    firstDayOfWeek: DayOfWeek,
    onPick: (LocalDate) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // No .dp/.sp literals (AGENTS #12): every value routes through designPx,
    // type additionally scales with the user font scale. Local functions
    // cannot be @Composable, so the helpers live at file scope.
    val colors = MaterialTheme.colorScheme
    // DATE_PICKER v1.1 #4: surfaceVariant on surface differs by only ~10
    // luminance (1.02:1) - invisible at wall distance, so "filled = tappable"
    // died. mix(surface, onSurface, 0.08) is ~20 (>= 18 is the criterion).
    val cellFill = androidx.compose.ui.graphics.lerp(
        colors.surface, colors.onSurface, 0.08f,
    )

    var shown by remember { mutableStateOf(YearMonth.from(initial)) }
    var picked by remember { mutableStateOf(initial) }
    // §3.2 sub-state: tapping the year number swaps months+days for 12 years.
    var yearGrid by remember { mutableStateOf(false) }
    // §3.2: the CURRENT year is first row, FOURTH cell -> base = now-3.
    var yearBase by remember {
        mutableIntStateOf(LocalDate.now().year - 3)
    }
    val locale = Locale.getDefault()

    Box(
        modifier
            .size(d(720f), d(700f))
            .clip(RoundedCornerShape(d(28f)))
            .background(colors.surface)
            .border(designPx(1f), colors.outline, RoundedCornerShape(d(28f)))
            // #1: the root must CONSUME taps - otherwise the 6px grid gaps,
            // the label, the month-row gaps all fall through to the scrim
            // and the panel closes "at random".
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {}
            .padding(d(36f)),
    ) {
        Column {
            Spacer(Modifier.height(d(7f)))
            // ---- head 56: 跳到 | ‹ year › | ✕ -----------------------------
            Row(
                Modifier.height(d(56f)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResourceSafe(),
                    fontSize = fsp(16f),
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.weight(1f))
                // Year stepper; the number itself opens the year grid (§3.2).
                HeadArrow("‹") {
                    shown = shown.minusYears(1)
                    val day = picked.dayOfMonth
                        .coerceAtMost(shown.lengthOfMonth())
                    picked = LocalDate.of(shown.year, shown.monthValue, day)
                }
                Spacer(Modifier.width(d(8f)))
                // §3.2: tapping the NUMBER toggles the year grid.
                Box(
                    Modifier
                        .size(d(64f), d(48f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { yearGrid = !yearGrid },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        shown.year.toString(),
                        fontSize = fsp(24f),
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                    )
                }
                Spacer(Modifier.width(d(8f)))
                HeadArrow("›") {
                    shown = shown.plusYears(1)
                    val day = picked.dayOfMonth
                        .coerceAtMost(shown.lengthOfMonth())
                    picked = LocalDate.of(shown.year, shown.monthValue, day)
                }
                Spacer(Modifier.weight(1f))
                Box(
                    Modifier
                        .size(d(48f))
                        .clip(CircleShape)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("✕", fontSize = fsp(16f), color = colors.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(d(8f)))

            if (yearGrid) {
                // ---- §3.2 year grid: 4x3 of 156, the middle of the panel ---
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                    val nowYear = LocalDate.now().year
                    for (r in 0 until 3) {
                        if (r > 0) Spacer(Modifier.height(d(12f)))
                        Row {
                            for (c in 0 until 4) {
                                if (c > 0) Spacer(Modifier.width(d(8f)))
                                val y = yearBase + r * 4 + c
                                val selected = y == shown.year
                                PickerCell(
                                    width = d(156f),
                                    height = d(156f),
                                    radius = 12f,
                                    fill = if (selected) colors.primary
                                    else colors.surfaceVariant,
                                    // v1.1 #7: current year = 2px onSurface
                                    // outline - one "current" colour for the
                                    // whole panel (an orange ring can drown in
                                    // the orange fill, same as the today ring).
                                    outline = if (y == LocalDate.now().year) colors.onSurface
                                    else null,
                                    onClick = {
                                        // §3.2: picking a year collapses back to
                                        // months+days at that year, panel stays.
                                        shown = YearMonth.of(y, shown.monthValue)
                                        val day = picked.dayOfMonth
                                            .coerceAtMost(shown.lengthOfMonth())
                                        picked = LocalDate.of(
                                            shown.year, shown.monthValue, day,
                                        )
                                        yearGrid = false
                                    },
                                ) {
                                    Text(
                                        y.toString(),
                                        fontSize = fsp(24f),
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (selected) colors.onPrimary
                                        else colors.onSurface,
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                // ---- month row 172: 12 buttons 156x52, 4x3 reading order ---
                Column {
                    for (r in 0 until 3) {
                        if (r > 0) Spacer(Modifier.height(d(8f)))
                        Row {
                            for (c in 0 until 4) {
                                if (c > 0) Spacer(Modifier.width(d(8f)))
                                val m = r * 4 + c + 1
                                val selected = shown.monthValue == m
                                val label = if (locale.language == "zh" ||
                                    locale.language == "ja"
                                ) {
                                    "${m}月"
                                } else {
                                    YearMonth.of(2000, m)
                                        .month.getDisplayName(JavaTextStyle.SHORT, locale)
                                }
                                PickerCell(
                                    width = d(156f),
                                    height = d(52f),
                                    radius = 12f,
                                    fill = if (selected) colors.primary
                                    else colors.surfaceVariant,
                                    onClick = {
                                        // #2: picked follows the month - keep
                                        // the day number, clamp to the month end
                                        // (31 -> Feb 28), or the whole month
                                        // renders with no selection at all.
                                        // LocalDate.of, NOT withDayOfMonth: under
                                        // D8 desugar on the reference panel
                                        // withDayOfMonth(1) silently returned the
                                        // same month (measured), so Feb showed no
                                        // selection at all.
                                        shown = YearMonth.of(shown.year, m)
                                        val day = picked.dayOfMonth
                                            .coerceAtMost(shown.lengthOfMonth())
                                        picked = LocalDate.of(
                                            shown.year, shown.monthValue, day,
                                        )
                                    },
                                ) {
                                    Text(
                                        label,
                                        fontSize = fsp(16f),
                                        fontWeight = FontWeight.Medium,
                                        color = if (selected) colors.onPrimary
                                        else colors.onSurface,
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(d(8f)))
                // ---- weekday strip 24 (§2.3, same rules as YEAR_VIEW §5) ---
                Row(Modifier.height(d(24f))) {
                    for (c in 0 until 7) {
                        val dow = firstDayOfWeek.plus(c.toLong())
                        val label = if (locale.language in setOf("zh", "ja", "ko")) {
                            dow.getDisplayName(JavaTextStyle.FULL, locale).takeLast(1)
                        } else {
                            dow.getDisplayName(JavaTextStyle.SHORT, locale)
                                .take(2).uppercase(locale)
                        }
                        Box(Modifier.width(d(87f)), contentAlignment = Alignment.Center) {
                            Text(
                                label,
                                fontSize = fsp(12f),
                                fontWeight = FontWeight.Medium,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        if (c < 6) Spacer(Modifier.width(d(6f)))
                    }
                }
                Spacer(Modifier.height(d(4f)))
                // ---- day grid: 6 rows x 7, 87x52, gap 6 -------------------
                val leading = (shown.atDay(1).dayOfWeek.value -
                    firstDayOfWeek.value + 7) % 7
                val gridStart = shown.minusMonths(1).atEndOfMonth()
                    .minusDays((leading - 1).toLong())
                for (r in 0 until 6) {
                    if (r > 0) Spacer(Modifier.height(d(6f)))
                    Row {
                        for (c in 0 until 7) {
                            if (c > 0) Spacer(Modifier.width(d(6f)))
                            val date = gridStart.plusDays((r * 7 + c).toLong())
                            val inMonth = date.month == shown.month
                            val isSelected = date == picked
                            val isToday = date == LocalDate.now()
                            if (inMonth) {
                                PickerCell(
                                    width = d(87f),
                                    height = d(52f),
                                    radius = 12f,
                                    fill = if (isSelected) colors.primary
                                    else cellFill,
                                    onClick = {
                                        picked = date
                                        onPick(date)
                                    },
                                ) {
                                    if (isSelected) {
                                        Text(
                                            date.dayOfMonth.toString(),
                                            fontSize = fsp(16f),
                                            fontWeight = FontWeight.Medium,
                                            color = colors.onPrimary,
                                        )
                                    } else if (isToday) {
                                        // v1.1 #6: onSurface ring hugging the
                                        // CELL edge (inset 2, radius 14) - same
                                        // language as the year view's full-cell
                                        // stroke; the old 75x40 inner box read
                                        // as a capsule inside the cell.
                                        // §2.3 priority 2: today gets the deep
                                        // onSurface ring — an orange ring would
                                        // drown in the orange selection fill.
                                        Box(
                                            Modifier
                                                .fillMaxSize()
                                                .padding(designPx(2f))
                                                .border(
                                                    designPx(2f),
                                                    colors.onSurface,
                                                    RoundedCornerShape(d(14f)),
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                date.dayOfMonth.toString(),
                                                fontSize = fsp(16f),
                                                fontWeight = FontWeight.Medium,
                                                color = colors.onSurface,
                                            )
                                        }
                                    } else {
                                        Text(
                                            date.dayOfMonth.toString(),
                                            fontSize = fsp(16f),
                                            fontWeight = FontWeight.Medium,
                                            color = colors.onSurface,
                                        )
                                    }
                                }
                            } else {
                                // Faint, NO fill, NOT tappable - crossing
                                // months is the month row's job.
                                // #5: a FULLY out-of-month row (the 6th row of
                                // a 5-row month) draws nothing - faint digits
                                // stranded a row away read as pickable days.
                                Box(Modifier.size(d(87f), d(52f)), contentAlignment = Alignment.Center) {
                                    if (r < 5 || leading + shown.lengthOfMonth() > 35) {
                                        Text(
                                            date.dayOfMonth.toString(),
                                            fontSize = fsp(11f),
                                            color = colors.onSurfaceVariant.copy(alpha = 0.30f),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** File-scope composable size helpers (local funs can't be @Composable). */
@Composable
private fun d(v: Float) = designPx(v)

@Composable
private fun fdp(v: Float) = designPx(v * com.monthbird.app.ui.theme.LocalFontScale.current)

@Composable
private fun fsp(v: Float): androidx.compose.ui.unit.TextUnit =
    fdp(v).value.sp

/** `跳到` label, resolved here so the panel owns its only copy. */
@Composable
private fun stringResourceSafe(): String =
    androidx.compose.ui.res.stringResource(com.monthbird.app.R.string.picker_jump)

/** Ø40 round arrow in the head row (§2.1), same look as the page arrows. */
@Composable
private fun HeadArrow(label: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(designPx(48f))
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(designPx(40f))
                .clip(CircleShape)
                .background(colors.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, fontSize = designPx(20f).value.sp, color = colors.onSurface)
        }
    }
}

/**
 * A tappable cell: flat fill, press darkens 8% instantly (§4, no animation),
 * content centred. The one cell primitive for month/day/year buttons.
 */
@Composable
private fun PickerCell(
    width: androidx.compose.ui.unit.Dp,
    height: androidx.compose.ui.unit.Dp,
    radius: Float,
    fill: Color,
    onClick: () -> Unit,
    outline: Color? = null,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        Modifier
            .size(width, height)
            .clip(RoundedCornerShape(designPx(radius)))
            .background(fill)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (outline != null) {
            Box(
                Modifier
                    .matchParentSize()
                    .border(designPx(2f), outline, RoundedCornerShape(designPx(radius))),
            )
        }
        content()
        if (pressed) {
            // 8% darken over the fill — instant, no tween. Derived from the
            // theme's onSurface so no raw hex escapes the token home (AGENTS #12).
            Box(
                Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(designPx(radius)))
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
            )
        }
    }
}

