package com.monthbird.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.monthbird.app.ui.theme.designPx
import androidx.compose.ui.unit.sp

/**
 * ASSISTANT_VOICE ch.2: the echo band + skeleton + (placeholder) result card,
 * all in ONE fixed column — x 530–1390, width 860, top edge y=204 — so the
 * segment transitions never move a left edge horizontally (§3: the echo
 * yielding to the card must not jump the screen's biggest rectangle).
 *
 * Everything here is static: the echo pops in and out with no animation, the
 * skeleton never shimmers (§4 — three grey bars are the whole performance),
 * the card appears instantly (§1). All values are design px on the 1920
 * baseline via designPx, so the geometry holds on every panel.
 */

/** ≤26 CJK chars at 30px fit 860; a longer ASR line truncates with … (§3). */
private fun echoClipped(text: String): String =
    if (text.length <= 26) text else text.take(26) + "…"

/** Far-field type rides fontScale (DESIGN_BASELINE §3), like the picker's fsp. */
@Composable
private fun vfsp(v: Float): androidx.compose.ui.unit.TextUnit =
    designPx(v * com.monthbird.app.ui.theme.LocalFontScale.current).value.sp

@Composable
fun VoiceChainOverlay(
    turn: MonthbirdViewModel.VoiceTurn,
    onCardDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (turn.phase == MonthbirdViewModel.VoicePhase.IDLE) return
    val colors = MaterialTheme.colorScheme
    Box(modifier.fillMaxWidth()) {
        Box(
            Modifier
                .align(Alignment.TopStart)
                // v1.1 must-fix 1: y=204, below the top strip (152) + 52. At
                // y=96 the band's right edge sliced the 今天 pill in half —
                // an overlay only ever covers the CONTENT grid, never the
                // top strip's controls (overlap with tappables = 0).
                .offset(x = designPx(530f), y = designPx(204f))
                .width(designPx(860f)),
        ) {
            when (turn.phase) {
                MonthbirdViewModel.VoicePhase.ECHO -> EchoBand(echoClipped(turn.transcript))
                MonthbirdViewModel.VoicePhase.THINKING -> Skeleton()
                MonthbirdViewModel.VoicePhase.SPEAKING -> PlaceholderCard(
                    reply = turn.reply.orEmpty(),
                    transcript = turn.transcript,
                    onDismiss = onCardDismiss,
                )
                else -> {}
            }
        }
    }
}

/** §3: the 860x56 capsule showing the raw ASR text, no beautification. */
@Composable
private fun EchoBand(text: String) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(designPx(28f)),
        color = colors.surface,
        border = BorderStroke(designPx(1f), colors.outline),
        shadowElevation = designPx(2f),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(designPx(56f))
                .padding(start = designPx(32f), end = designPx(32f)),
            contentAlignment = Alignment.CenterStart,
        ) {
            // 30px far-field size: 0.57 degrees at 3 m; the 15px body size is
            // fog at that distance. This tier lives only in this chain.
            Text(
                text,
                color = colors.onSurfaceVariant,
                fontSize = vfsp(30f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** §4: 860x148, three static bars 780/620/460 — nothing moves, ever. */
@Composable
private fun Skeleton() {
    val colors = MaterialTheme.colorScheme
    // mix(surface, onSurface, 0.10): >= 18 luminance over the box bottom.
    val bar = androidx.compose.ui.graphics.lerp(colors.surface, colors.onSurface, 0.10f)
    Surface(
        shape = RoundedCornerShape(designPx(24f)),
        color = colors.surface,
        border = BorderStroke(designPx(1f), colors.outline),
        shadowElevation = designPx(2f),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(designPx(26f)),
            verticalArrangement = Arrangement.spacedBy(designPx(12f)),
        ) {
            for (w in listOf(780f, 620f, 460f)) {
                Box(
                    Modifier
                        .width(designPx(w))
                        .height(designPx(24f))
                        .background(bar, RoundedCornerShape(designPx(12f))),
                )
            }
        }
    }
}

/**
 * PLACEHOLDER for ASSISTANT_RESULT_CARD (ch.3, unwritten): one surface in the
 * same 860 column with the agent reply, tap = 收卡. It exists only so the
 * mock chain's 出卡/收卡 segments and the 一卡顶替 rule are observable.
 */
@Composable
private fun PlaceholderCard(
    reply: String,
    transcript: String,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(designPx(24f)),
        color = colors.surface,
        border = BorderStroke(designPx(1f), colors.outline),
        shadowElevation = designPx(2f),
        modifier = Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = onDismiss,
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(designPx(26f))) {
            Text(
                reply,
                color = colors.onSurface,
                fontSize = vfsp(24f),
                fontWeight = FontWeight.SemiBold,
            )
            if (transcript.isNotBlank()) {
                Spacer(Modifier.height(designPx(8f)))
                Text(
                    transcript,
                    color = colors.onSurfaceVariant,
                    fontSize = vfsp(24f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
