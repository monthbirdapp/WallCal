package com.monthbird.app.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import com.monthbird.app.R
import com.monthbird.app.ui.theme.BrandCoral
import com.monthbird.app.ui.theme.LocalMotion

/**
 * The cold-start splash: the same drawable the theme's windowBackground draws,
 * composed — which is what makes the breathing animation possible at all
 * (COLD_START §3.4: a windowBackground is a static drawable and cannot animate,
 * so the plan is "static background holds the first seconds, the composed copy
 * takes over at the same place and starts breathing").
 *
 * Three rules from the spec, each here for a stated reason:
 *
 *  - **Scale starts at exactly 1.0.** The static background and this
 *    composition show the same image at the same centre; a takeover from a
 *    mid-animation scale would read as a jump.
 *  - **Opacity never animates.** A wall can be sitting at 10% brightness; an
 *    alpha ramp there is indistinguishable from flicker.
 *  - **SPEED runs a static image.** The tier's definition is "no transitions";
 *    a four-second zoom on a low-end panel is decoration paid in frames.
 */
@Composable
fun BrandSplash(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().background(BrandCoral)) {
        val breath: Float
        if (LocalMotion.current.transitionsEnabled) {
            // 1.00 -> 1.03 -> 1.00 in a 4 s full cycle (spec: 3.5–4.5 s; faster
            // reads as a heartbeat, slower as a still image).
            val transition = rememberInfiniteTransition(label = "splash_breath")
            breath = transition.animateFloat(
                initialValue = 1f,
                targetValue = 1.03f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 2_000, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "splash_breath_scale",
            ).value
        } else {
            breath = 1f
        }
        // Same drawable, same centring, same physical pixels as the
        // windowBackground's layer-list item — that identity is the takeover.
        // No ContentScale.Fit, no fillMaxSize: the layer-list draws the PNG at
        // its intrinsic pixel size, so this must too, or the handoff rescales
        // the mark by however much the screen differs from the canvas.
        Image(
            painter = painterResource(R.drawable.splash_logo),
            contentDescription = null,
            modifier = Modifier
                .align(Alignment.Center)
                .graphicsLayer {
                    scaleX = breath
                    scaleY = breath
                },
        )
    }
}
