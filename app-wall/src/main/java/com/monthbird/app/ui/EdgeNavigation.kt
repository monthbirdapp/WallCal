package com.monthbird.app.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * In-app gesture navigation for frame hardware.
 *
 * A photo-frame panel usually has no system UI and often no navigation bar at
 * all, so the habits a phone user has — swipe from the edge to go back, swipe
 * up from the bottom to go home — simply do not exist. This puts them back,
 * inside the app's own window.
 *
 * **Why in-app and not a system gesture.** Returning to the launcher and
 * injecting a BACK key both need privileges a third-party app cannot obtain
 * (`INJECT_EVENTS` is signature-only, and `MONITOR_INPUT` has to be
 * privileged). A reference kiosk project solved this by shipping as
 * `android.uid.system`; Monthbird is an ordinary app, so it does what an
 * ordinary app can: it listens to its own window and calls its own navigation
 * callbacks. The user-visible gestures are identical.
 *
 * **Why the band is measured from the content, not the screen.** The frame's
 * shell covers part of the panel and eats those touches before Android sees
 * them (see `docs/WallCal/TOUCH_AND_GESTURES.md`). The root layout is already
 * inset by `EdgeInsets`, so a band measured from `x = 0` of this composable
 * starts *inside* the reachable area. Measuring from the physical screen edge
 * would put the gesture where a finger cannot land.
 *
 * **Why this does not use `detectDragGestures`.** That helper reports the drag
 * start *after* the touch slop has been consumed, so its reported origin is
 * already several dp inside the edge — outside a 24 dp band, which made the
 * gesture never fire on the reference panel. [awaitFirstDown] gives the real
 * press point, and the trigger is applied to the travel instead.
 */
private val EDGE_BAND = 28.dp
private val BOTTOM_BAND = 32.dp

/** How far the finger must travel inward before the gesture counts. */
private val TRIGGER = 36.dp

/**
 * Adds edge-back and bottom-home gestures to this element's bounds.
 *
 * @param onBack horizontal drag from either side edge moving inward.
 * @param onHome upward drag starting near the bottom edge.
 * @param enabled false where the screen owns the whole gesture stream (the
 *   screensaver, an overlay card) so it cannot double-fire with its own
 *   dismiss handling.
 */
fun Modifier.edgeNavigation(
    onBack: () -> Unit,
    onHome: () -> Unit,
    enabled: Boolean = true,
): Modifier = composed {
    if (!enabled) return@composed this

    val density = LocalDensity.current
    val edgeBandPx = with(density) { EDGE_BAND.toPx() }
    val bottomBandPx = with(density) { BOTTOM_BAND.toPx() }
    val triggerPx = with(density) { TRIGGER.toPx() }

    this.pointerInput(edgeBandPx, bottomBandPx, triggerPx) {
        val width = size.width
        val height = size.height

        awaitEachGesture {
            // The real press point, before any slop is consumed.
            val down = awaitFirstDown(requireUnconsumed = false)
            val fromLeftEdge = down.position.x <= edgeBandPx
            val fromRightEdge = down.position.x >= width - edgeBandPx
            val fromBottomEdge = down.position.y >= height - bottomBandPx
            // Not an edge press: leave the stream untouched so the month grid's
            // own fling gets it unmodified.
            if (!fromLeftEdge && !fromRightEdge && !fromBottomEdge) return@awaitEachGesture

            var fired = false
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break

                val dx = change.position.x - down.position.x
                val dy = change.position.y - down.position.y

                if (fired) {
                    // Keep consuming until release, so the grid never sees the
                    // tail of a gesture that already navigated.
                    change.consume()
                    continue
                }
                val horizontal = abs(dx) > triggerPx && abs(dx) > abs(dy)
                val vertical = abs(dy) > triggerPx && abs(dy) > abs(dx)
                when {
                    horizontal && fromLeftEdge && dx > 0 -> {
                        fired = true
                        change.consume()
                        onBack()
                    }
                    horizontal && fromRightEdge && dx < 0 -> {
                        fired = true
                        change.consume()
                        onBack()
                    }
                    vertical && fromBottomEdge && dy < 0 -> {
                        fired = true
                        change.consume()
                        onHome()
                    }
                    // A decisive drag that is not a navigation gesture: give
                    // the stream back so the grid can continue with it.
                    abs(dx) > triggerPx || abs(dy) > triggerPx -> return@awaitEachGesture
                }
            }
        }
    }
}
