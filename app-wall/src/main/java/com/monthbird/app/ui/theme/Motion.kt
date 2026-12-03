package com.monthbird.app.ui.theme

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import com.monthbird.app.perf.PerformanceTier
import kotlinx.coroutines.launch

/**
 * Motion policy for the current device tier. LOW devices get no ripple,
 * transitions or springs; press feedback is a flat overlay drawn with the
 * same alpha on every press. See docs/WallCal/PERF_BASELINE.md.
 */
@Immutable
data class MotionPolicy(
    val transitionsEnabled: Boolean,
    val rippleEnabled: Boolean,
)

val LocalMotion = staticCompositionLocalOf { MotionPolicy(true, true) }

/**
 * User-facing motion level. Performance and comfort are a trade-off the user
 * gets to make; the device tier only picks the default on first run.
 *
 *  - SPEED    (极速):   no transitions, no ripple, flat press overlay
 *  - BALANCED (均衡):   fades only, no ripple
 *  - COMFORT  (舒适):   full motion, ripple, transitions
 */
enum class MotionMode(val id: String) {
    SPEED("speed"),
    BALANCED("balanced"),
    COMFORT("comfort");

    val policy: MotionPolicy
        get() = when (this) {
            SPEED -> MotionPolicy(transitionsEnabled = false, rippleEnabled = false)
            BALANCED -> MotionPolicy(transitionsEnabled = true, rippleEnabled = false)
            COMFORT -> MotionPolicy(transitionsEnabled = true, rippleEnabled = true)
        }

    companion object {
        /** Stored id if valid, else the tier default (LOW→SPEED, MID→BALANCED). */
        fun from(raw: String?, tier: PerformanceTier): MotionMode = when (raw) {
            SPEED.id -> SPEED
            BALANCED.id -> BALANCED
            COMFORT.id -> COMFORT
            else -> when (tier) {
                PerformanceTier.LOW -> SPEED
                PerformanceTier.MID -> BALANCED
                PerformanceTier.HIGH -> COMFORT
            }
        }
    }
}

@Composable
fun MotionProvider(mode: MotionMode, content: @Composable () -> Unit) {
    val policy = remember(mode) { mode.policy }
    val baseIndication = LocalIndication.current
    val overlay = MaterialTheme.colorScheme.onSurfaceVariant
    CompositionLocalProvider(
        LocalMotion provides policy,
        LocalIndication provides if (policy.rippleEnabled) {
            baseIndication
        } else {
            remember(overlay) { PressOverlayIndication(overlay) }
        },
    ) { content() }
}

/** Solid overlay instead of a ripple: one rectangle, no animation, no shader. */
private class PressOverlayIndication(private val color: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        PressOverlayNode(interactionSource, color)

    override fun equals(other: Any?): Boolean =
        other is PressOverlayIndication && other.color == color

    override fun hashCode(): Int = color.hashCode()
}

private class PressOverlayNode(
    private val interactionSource: InteractionSource,
    private val color: Color,
) : Modifier.Node(), DrawModifierNode {
    private var pressed = false

    override fun onAttach() {
        coroutineScope.launch {
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> pressed = true
                    is PressInteraction.Release, is PressInteraction.Cancel -> pressed = false
                }
                this@PressOverlayNode.invalidateDraw()            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (pressed) drawRect(color.copy(alpha = 0.12f))
    }
}
