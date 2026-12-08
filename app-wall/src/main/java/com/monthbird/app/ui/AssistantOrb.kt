package com.monthbird.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween

/**
 * ASSISTANT_IDENTITY v1.0: the assistant's face — a clay-bird silhouette in a
 * circle that FILLS the status bar's height (D = H, no padding top or bottom).
 * The circle has to hold two things at once (the bird = who, the waveform =
 * what it's doing), and only a full-height circle fits both at 40–48 px.
 *
 * Only the waveform ever moves (§4): blinking or head-turning would be bitmap
 * or mesh animation on a Mali-400, while three rounded bars redraw a band of
 * ~22×13 px. State changes redraw the circle only — never the status bar.
 *
 * Chapter 1 is shape and entry only (§ preamble): the listening/speaking
 * states exist here as parameters for the voice chain to drive, and this file
 * stays the single place the bird is drawn.
 */
enum class OrbState { OFF, STANDBY, LISTENING, THINKING, SPEAKING }

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AssistantOrb(
    state: OrbState,
    barHeight: Dp,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String = "",
) {
    val colors = MaterialTheme.colorScheme

    // §4: the drift/level animation lives only in the waveform band, and only
    // while the assistant is actually doing something — standby is static.
    val drift = rememberInfiniteTransition(label = "orb-wave")
    val wavePhase by drift.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "orb-phase",
    )

    Box(
        modifier
            .size(barHeight)
            .clip(RoundedCornerShape(50))
            // tap + long press in one handler (two chained `clickable`s
            // fight over the pointer); no ripple — the orb IS the feedback.
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
                onLongClick = onLongPress,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(barHeight)) {
            // §2 formulas derive everything from H; they deliberately do NOT
            // ride the BARS_SPEC 0.86/1.00/1.18 font tiers — geometry, not type.
            val dPx = size.width
            val p = Math.round(0.14f * dPx).toFloat()
            val bird = 0.5f * dPx
            val wave = 0.14f * dPx
            val barW = Math.round(dPx / 24f)
            val barGap = Math.round(dPx / 36f)
            val circleFill = if (state == OrbState.OFF) colors.surfaceContainer
            else colors.primary
            drawCircle(circleFill, radius = dPx / 2f, center = center)

            val birdColor = if (state == OrbState.OFF) {
                // v1.1: SOLID onSurfaceVariant - @70% on the light
                // surfaceContainer read as a smudge at 1.5m (~2:1); solid
                // gives the >= 55 luminance gap the spec demands.
                colors.onSurfaceVariant
            } else {
                colors.onPrimary
            }
            drawBird(birdColor, bird, p, eyePunch = circleFill, hasWave = state != OrbState.OFF)
            if (state != OrbState.OFF) {
                val ring = state == OrbState.LISTENING || state == OrbState.SPEAKING
                if (ring) {
                    // §5: 3px onPrimary ring, radius D/2 - 3 — the "recording /
                    // speaking" frame that replaces the brightness change the
                    // standby fill already spent.
                    drawCircle(
                        colors.onPrimary,
                        radius = dPx / 2f - 3f,
                        center = center,
                        style = Stroke(width = 3f),
                    )
                }
                drawWave(
                    state = state,
                    color = if (state == OrbState.STANDBY || state == OrbState.THINKING) {
                        if (state == OrbState.STANDBY) colors.onPrimary.copy(alpha = 0.60f)
                        else colors.onPrimary
                    } else {
                        colors.onPrimary
                    },
                    bandTop = dPx - p - wave,
                    bandH = wave,
                    barW = barW,
                    barGap = barGap,
                    phase = wavePhase,
                )
            }
        }
    }
}

/** §3: the four allowed shapes — head circle, beak, crest strokes, one eye. */
private fun DrawScope.drawBird(
    color: Color,
    bird: Float,
    p: Float,
    eyePunch: Color,
    hasWave: Boolean = true,
) {
    val dPx = size.width
    val cx = dPx / 2f
    val headR = 0.8f * bird / 2f
    val headCx = cx - 0.06f * bird
    // v1.1 #17: with no waveform below (OFF), the slot the bird was stacked
    // over stays empty and the bird "floats at the top" (top 4 / bottom 16).
    // Center the bird's INK, not its head: the crest strokes reach 0.22B
    // above the head top, so the head center sits at (D + 0.22B)/2 - headR
    // worth of ink balance -> crest top and head bottom equidistant from
    // the circle edges (<= 2 gap). With a wave, keep the §2 stack at P.
    val headCy = if (hasWave) p + headR + 0.05f * bird
    else (dPx + 0.22f * bird) / 2f

    // head
    drawCircle(color, radius = headR, center = Offset(headCx, headCy))
    // beak: a triangle off the head circle's right edge, pointing right —
    // toward the screen's content, not its edge (§3).
    val beakX = headCx + headR
    val beakLen = 0.28f * bird
    val beakHalf = 0.10f * bird
    val midY = headCy
    val path = androidx.compose.ui.graphics.Path().apply {
        moveTo(beakX - 2f, midY - beakHalf)
        lineTo(beakX + beakLen, midY)
        lineTo(beakX - 2f, midY + beakHalf)
        close()
    }
    drawPath(path, color)
    // crest: two short strokes forming a V on the head's top.
    val strokeW = 0.06f * bird
    val cap = StrokeCap.Round
    drawLine(
        color,
        start = Offset(headCx - 0.10f * bird, headCy - headR - 0.02f * bird),
        end = Offset(headCx - 0.02f * bird, headCy - headR - 0.22f * bird),
        strokeWidth = strokeW,
        cap = cap,
    )
    drawLine(
        color,
        start = Offset(headCx + 0.10f * bird, headCy - headR - 0.02f * bird),
        end = Offset(headCx + 0.16f * bird, headCy - headR - 0.18f * bird),
        strokeWidth = strokeW,
        cap = cap,
    )
    // eye: ONE dot, only when the bird is big enough for it to stay a dot
    // (§2: two dots at 28px read as four).
    if (bird >= 32f) {
        // the eye is a HOLE in the silhouette: punch it with the circle fill
        // colour so it reads on any theme.
        drawCircle(
            eyePunch,
            radius = bird / 12f,
            center = Offset(headCx + 0.10f * bird, headCy - 0.08f * bird),
        )
    }
}

/** §4: three rounded bars, bottom-aligned to P above the circle's bottom. */
private fun DrawScope.drawWave(
    state: OrbState,
    color: Color,
    bandTop: Float,
    bandH: Float,
    barW: Int,
    barGap: Int,
    phase: Float,
) {
    val cx = size.width / 2f
    val total = 3 * barW + 2 * barGap
    val startX = cx - total / 2f
    val bottom = bandTop + bandH
    for (i in 0 until 3) {
        val frac = when (state) {
            // standby: three equal bars, perfectly still (§5).
            OrbState.STANDBY -> 1f
            // listening: rides the input level (0.3–1.0); no mic level is
            // plumbed yet, so the phase simulation stands in until chapter 2.
            OrbState.LISTENING -> 0.65f + 0.35f * waveLevel(phase, i)
            // thinking: low slow drift (0.25–0.55), no ring.
            OrbState.THINKING -> 0.25f + 0.30f * waveLevel(phase, i)
            // speaking: rides the output rhythm.
            OrbState.SPEAKING -> 0.5f + 0.5f * waveLevel(phase * 1.7f, i)
            else -> 1f
        }
        val h = bandH * frac
        drawRoundRect(
            color,
            topLeft = Offset(
                startX + i * (barW + barGap),
                bottom - h,
            ),
            size = Size(barW.toFloat(), h),
            cornerRadius = CornerRadius(barW / 2f, barW / 2f),
        )
    }
}

/** Per-bar pseudo-level in [0,1], phase-shifted so the bars differ. */
private fun waveLevel(phase: Float, bar: Int): Float {
    val v = Math.sin(((phase + bar * 0.33f) * 2 * Math.PI)).toFloat()
    return (v * 0.5f + 0.5f).coerceIn(0f, 1f)
}
