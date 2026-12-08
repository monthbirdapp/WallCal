package com.monthbird.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.monthbird.app.ui.theme.LocalFontScale
import com.monthbird.app.ui.theme.designPx

/**
 * ASSISTANT_VOICE ch.2 + ASSISTANT_RESULT_CARD ch.3 + ASSISTANT_INPUT ch.4.
 * One fixed column — x 530–1390, width 860, top edge y=204 (below the top
 * strip's 152; the v1.1 must-fix: an overlay only ever covers the CONTENT
 * grid, never the top strip's controls) — where echo band, skeleton, result
 * card and input bar replace each other in place, so no segment ever moves a
 * left edge (ch3 §1: the card appears with zero horizontal or vertical shift).
 *
 * Everything is static: the echo pops in and out with no animation, the
 * skeleton never shimmers, the card appears instantly. All values are design
 * px on the 1920 baseline via designPx; type rides fontScale.
 */

/** ≤26 CJK chars at 30px fit 860; a longer ASR line truncates with … (§3). */
private fun echoClipped(text: String): String =
    if (text.length <= 26) text else text.take(26) + "…"

/** Type rides fontScale (DESIGN_BASELINE §3), like the picker's fsp. */
@Composable
private fun vfsp(v: Float): androidx.compose.ui.unit.TextUnit =
    designPx(v * LocalFontScale.current).value.sp

@Composable
private fun res(id: Int, vararg args: Any): String =
    androidx.compose.ui.res.stringResource(id, *args)

@Composable
fun VoiceChainOverlay(
    turn: MonthbirdViewModel.VoiceTurn,
    input: MonthbirdViewModel.InputState,
    onCardDismiss: () -> Unit,
    onEchoTap: () -> Unit,
    onInputClose: () -> Unit,
    onInputText: (String) -> Unit,
    onInputSubmit: () -> Unit,
    onCardAction: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val card = turn.card
    if (turn.phase == MonthbirdViewModel.VoicePhase.IDLE && !input.open) return
    Box(modifier.fillMaxSize()) {
        // ch3 §1 / ch4 §7: a click OUTSIDE the column collects the card (or
        // collapses the input bar) and must not also trigger the calendar
        // underneath — one click does one thing. No scrim: the pixels stay
        // untouched, only the clicks are consumed. It starts below the top
        // strip (156) so the strip's controls stay live.
        Box(
            Modifier
                .fillMaxSize()
                .padding(top = designPx(156f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    if (input.open) onInputClose() else onCardDismiss()
                },
        )
        Box(
            Modifier
                .align(Alignment.TopStart)
                .offset(x = designPx(530f), y = designPx(204f))
                .width(designPx(860f)),
        ) {
            when {
                input.open -> InputBar(
                    text = input.text,
                    onText = onInputText,
                    onSubmit = onInputSubmit,
                )
                turn.phase == MonthbirdViewModel.VoicePhase.ECHO ->
                    EchoBand(echoClipped(turn.transcript), onClick = onEchoTap)
                turn.phase == MonthbirdViewModel.VoicePhase.THINKING -> Skeleton(onCancel = onCardDismiss)
                card != null -> ResultCard(
                    card = card,
                    onAction = onCardAction,
                    onDismiss = onCardDismiss,
                )
            }
        }
    }
}

/** ch2 §3: the 860x56 capsule with the raw ASR text; tap = edit it (ch4 §3③). */
@Composable
private fun EchoBand(text: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(designPx(28f)),
        color = colors.surface,
        border = BorderStroke(designPx(1f), colors.outline),
        shadowElevation = designPx(2f),
        modifier = Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = onClick,
        ),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(designPx(56f))
                .padding(start = designPx(32f), end = designPx(32f)),
            contentAlignment = Alignment.CenterStart,
        ) {
            // 30px far-field: 0.57 degrees at 3 m. The input bar reuses the
            // same 30px (ch4 §1 WYSIWYG) so the edit looks unchanged.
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

/** ch2 §4: 860x148, three static bars 780/620/460 — nothing moves, ever. */
@Composable
private fun Skeleton(onCancel: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    // mix(surface, onSurface, 0.10): >= 18 luminance over the box bottom.
    val bar = androidx.compose.ui.graphics.lerp(colors.surface, colors.onSurface, 0.10f)
    Surface(
        shape = RoundedCornerShape(designPx(24f)),
        color = colors.surface,
        border = BorderStroke(designPx(1f), colors.outline),
        shadowElevation = designPx(2f),
        // ch2 SS6: any-segment tap = cancel, thinking included. The late
        // result is dropped by the generation token.
        modifier = Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = onCancel,
        ),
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
 * ch3: one card container; content per kind; the tier timer collects it.
 * ch3 v1.2: eight kinds + query day-list / multi-day / empty states.
 */
@Composable
private fun ResultCard(
    card: MonthbirdViewModel.AssistantCard,
    onAction: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    // ch3 SS4: READ 15s, WRITE 30s, HARD 60s then judge-cancel; TALK lives
    // TTS + 8s (mock: 10s total). No countdown is drawn anywhere.
    LaunchedEffect(card) {
        kotlinx.coroutines.delay(
            when {
                card.kind == MonthbirdViewModel.CardKind.TALK -> 10_000L
                card.tier == MonthbirdViewModel.CardTier.READ -> 15_000L
                card.tier == MonthbirdViewModel.CardTier.WRITE -> 30_000L
                else -> 60_000L
            },
        )
        onDismiss()
    }
    // ch3 SS1: the card CONSUMES clicks inside its bounds — only a click
    // outside the column reaches the dismiss layer behind it.
    Surface(
        shape = RoundedCornerShape(designPx(24f)),
        color = colors.surface,
        border = BorderStroke(designPx(1f), colors.outline),
        shadowElevation = designPx(2f),
        modifier = Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
        ) {},
    ) {
        Column(Modifier.fillMaxWidth().padding(designPx(32f))) {
            when (card.kind) {
                MonthbirdViewModel.CardKind.FAIL -> FailBody(card, onAction)
                MonthbirdViewModel.CardKind.CANDS -> CandsBody(card, onAction)
                MonthbirdViewModel.CardKind.TALK -> TalkBody(card)
                MonthbirdViewModel.CardKind.SET_VALUES -> SetValuesBody(card, onAction)
                MonthbirdViewModel.CardKind.SET_CHOICES -> SetChoicesBody(card, onAction)
                MonthbirdViewModel.CardKind.SET_NUMBER -> SetNumberBody(card, onAction)
                MonthbirdViewModel.CardKind.DAYLIST -> ListBody(card, onAction)
                MonthbirdViewModel.CardKind.MULTIDAY -> MultidayBody(card, onAction)
                MonthbirdViewModel.CardKind.EMPTY -> EmptyBody(card, onAction)
                MonthbirdViewModel.CardKind.WEATHER -> WeatherBody(card)
                MonthbirdViewModel.CardKind.WRITE -> WriteBody(card, onAction)
                MonthbirdViewModel.CardKind.CONFIRM -> ConfirmBody(card, onAction)
            }
        }
    }
}

/** ch3 SS2/SS3/SS5.1: attribution, machine fact line, title, meta, undo. */
@Composable
private fun CardHead(card: MonthbirdViewModel.AssistantCard, onAction: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    if (card.attribution.isNotEmpty()) {
        val mods = if (card.scopeTap) {
            Modifier
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onAction("scope") }
        } else Modifier
        Row(
            mods.fillMaxWidth().height(designPx(32f)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(card.attribution, color = colors.onSurfaceVariant, fontSize = vfsp(24f))
            if (card.tier != MonthbirdViewModel.CardTier.READ) {
                Spacer(Modifier.width(designPx(8f)))
                Text("\u25be", color = colors.onSurfaceVariant, fontSize = vfsp(24f))
            }
        }
    }
}

/** Fact line (32px, the boldest) with the undo pill riding its row. */
@Composable
private fun FactRow(card: MonthbirdViewModel.AssistantCard, onAction: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Spacer(Modifier.height(designPx(12f)))
    Row(verticalAlignment = Alignment.Top) {
        Text(
            card.fact,
            color = colors.onSurface,
            fontSize = vfsp(32f),
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        if (card.tier == MonthbirdViewModel.CardTier.WRITE && !card.dedup) {
            CardButton(res(com.monthbird.app.R.string.card_undo), false) {
                onAction("undo")
            }
        }
    }
    if (card.title.isNotEmpty()) {
        Spacer(Modifier.height(designPx(4f)))
        Text(card.title, color = colors.onSurface, fontSize = vfsp(32f), fontWeight = FontWeight.SemiBold)
    }
    if (card.meta.isNotEmpty()) {
        Spacer(Modifier.height(designPx(8f)))
        Text(card.meta, color = colors.onSurfaceVariant, fontSize = vfsp(24f))
    }
    if (card.dedup) {
        Spacer(Modifier.height(designPx(12f)))
        Text(res(com.monthbird.app.R.string.card_dedup), color = colors.primary, fontSize = vfsp(20f))
    }
}

@Composable
private fun WriteBody(card: MonthbirdViewModel.AssistantCard, onAction: (String) -> Unit) {
    CardHead(card, onAction)
    FactRow(card, onAction)
}

@Composable
private fun ConfirmBody(card: MonthbirdViewModel.AssistantCard, onAction: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    CardHead(card, onAction)
    FactRow(card, onAction)
    // ch3 SS5.2: embedded confirm strip — cancel left, red delete right.
    Spacer(Modifier.height(designPx(12f)))
    Text(card.confirmDesc, color = colors.onSurfaceVariant, fontSize = vfsp(24f))
    Spacer(Modifier.height(designPx(12f)))
    CardDivider()
    Spacer(Modifier.height(designPx(8f)))
    Row(
        Modifier.fillMaxWidth().height(designPx(56f)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CardButton(res(com.monthbird.app.R.string.card_cancel), false) { onAction("cancel") }
        Spacer(Modifier.weight(1f))
        CardButton(res(com.monthbird.app.R.string.card_delete), true, danger = true) { onAction("delete") }
    }
}

/**
 * ch3 v1.2 SS5.3 query day-list: the fact line IS the date range; rows 48
 * tall with a 72-wide right-aligned time column; past rows greyed but kept;
 * exactly ONE next-up bar (3px primary); avatars when the scope is family.
 */
@Composable
private fun ListBody(card: MonthbirdViewModel.AssistantCard, onAction: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    CardHead(card, onAction)
    FactRow(card, onAction)
    Spacer(Modifier.height(designPx(12f)))
    card.rows.take(6).forEachIndexed { i, row ->
        if (i > 0) CardDivider()
        Row(
            Modifier.fillMaxWidth().height(designPx(48f)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (card.scopeFamily) {
                Box(
                    Modifier
                        .padding(end = designPx(12f))
                        .size(designPx(24f))
                        .background(colors.primaryContainer, androidx.compose.foundation.shape.CircleShape),
                )
            }
            if (row.next) {
                // ch3 v1.2: ONE 3px primary bar marks what's next.
                Box(
                    Modifier
                        .width(designPx(3f))
                        .height(designPx(32f))
                        .background(colors.primary),
                )
                Spacer(Modifier.width(designPx(9f)))
            }
            val rowColor = if (row.past) colors.onSurfaceVariant else colors.onSurface
            Text(
                row.left,
                color = colors.onSurfaceVariant,
                fontSize = vfsp(24f),
                modifier = Modifier.width(designPx(if (card.scopeFamily) 96f else 72f)),
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
            )
            Spacer(Modifier.width(designPx(24f)))
            Text(
                row.main,
                color = rowColor,
                fontSize = vfsp(32f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    if (card.moreCount > 0) {
        Spacer(Modifier.height(designPx(8f)))
        androidx.compose.foundation.layout.Row {
            Text(
                androidx.compose.ui.res.stringResource(
                    com.monthbird.app.R.string.card_more, card.moreCount,
                ),
                color = colors.onSurfaceVariant,
                fontSize = vfsp(24f),
            )
        }
    }
}

/** ch3 v1.2 multi-day density: one row per day, at most 4 + leftover. */
@Composable
private fun MultidayBody(card: MonthbirdViewModel.AssistantCard, onAction: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    CardHead(card, onAction)
    FactRow(card, onAction)
    Spacer(Modifier.height(designPx(12f)))
    card.dayRows.take(4).forEach { (day, count, earliest) ->
        Row(
            Modifier.fillMaxWidth().height(designPx(40f)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(day, color = colors.onSurface, fontSize = vfsp(24f))
            Spacer(Modifier.width(designPx(24f)))
            Text(
                res(com.monthbird.app.R.string.card_n_items, count),
                color = colors.onSurfaceVariant,
                fontSize = vfsp(24f),
            )
            Spacer(Modifier.width(designPx(24f)))
            Text(earliest, color = colors.onSurfaceVariant, fontSize = vfsp(24f))
        }
    }
    if (card.dayMore > 0) {
        Spacer(Modifier.height(designPx(8f)))
        Text(
            androidx.compose.ui.res.stringResource(
                com.monthbird.app.R.string.card_more_days, card.dayMore,
            ),
            color = colors.onSurfaceVariant,
            fontSize = vfsp(24f),
        )
    }
}

/** ch3 v1.2 SS5.3.1: not a failure — no buttons, no ASR echo, just empty. */
@Composable
private fun EmptyBody(card: MonthbirdViewModel.AssistantCard, onAction: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    CardHead(card, onAction)
    FactRow(card, onAction)
    if (card.nextUp.isNotEmpty()) {
        Spacer(Modifier.height(designPx(8f)))
        Text(card.nextUp, color = colors.onSurfaceVariant, fontSize = vfsp(24f))
    }
}

/** ch3 SS5.4: the ONLY number allowed above 32 is the 64px temperature. */
@Composable
private fun WeatherBody(card: MonthbirdViewModel.AssistantCard) {
    val colors = MaterialTheme.colorScheme
    Text(card.source, color = colors.onSurfaceVariant, fontSize = vfsp(24f))
    Spacer(Modifier.height(designPx(12f)))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(card.newValue, color = colors.onSurface, fontSize = vfsp(64f), fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.width(designPx(16f)))
        Text(card.meta, color = colors.onSurface, fontSize = vfsp(32f))
    }
}

/** ch3 SS5.6: main line + the ASR original in quotes; one action button. */
@Composable
private fun FailBody(card: MonthbirdViewModel.AssistantCard, onAction: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Text(card.failMain, color = colors.onSurface, fontSize = vfsp(32f), fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(designPx(12f)))
    Text(
        "\"" + card.failEcho + "\"",
        color = colors.onSurfaceVariant,
        fontSize = vfsp(24f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    Spacer(Modifier.height(designPx(16f)))
    CardButton(res(com.monthbird.app.R.string.card_retry), true) { onAction("retry") }
}

/** ch3 SS5.5: up to 3 candidates; whole row tappable, no second confirm. */
@Composable
private fun CandsBody(card: MonthbirdViewModel.AssistantCard, onAction: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Text(card.fact, color = colors.onSurfaceVariant, fontSize = vfsp(24f))
    Spacer(Modifier.height(designPx(8f)))
    card.rows.forEachIndexed { i, row ->
        if (i > 0) CardDivider()
        Row(
            Modifier
                .fillMaxWidth()
                .height(designPx(56f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onAction("cand:" + row.main) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(row.left, color = colors.onSurfaceVariant, fontSize = vfsp(24f))
            Spacer(Modifier.width(designPx(16f)))
            Text(row.main, color = colors.onSurface, fontSize = vfsp(32f))
        }
    }
}

/**
 * ch3 v1.1 SS9: chat card — text only, 30px regular, no fact line, no
 * buttons. The SAME string goes to TTS; nothing on the card is paraphrased.
 */
@Composable
private fun TalkBody(card: MonthbirdViewModel.AssistantCard) {
    val colors = MaterialTheme.colorScheme
    Text(
        card.talkText,
        color = colors.onSurface,
        fontSize = vfsp(30f),
        lineHeight = vfsp(40f),
    )
}

/**
 * ch3 v1.1 SS10.2 form A: value known -> [cancel][apply]; applying flips to
 * the applied state (source + label + value + undo), buttons gone.
 */
@Composable
private fun SetValuesBody(card: MonthbirdViewModel.AssistantCard, onAction: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Text(card.source, color = colors.onSurfaceVariant, fontSize = vfsp(24f))
    Spacer(Modifier.height(designPx(8f)))
    Text(card.setLabel, color = colors.onSurfaceVariant, fontSize = vfsp(24f))
    Spacer(Modifier.height(designPx(4f)))
    Row(verticalAlignment = Alignment.Top) {
        Text(
            card.newValue,
            color = colors.onSurface,
            fontSize = vfsp(32f),
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        if (card.applied) {
            CardButton(res(com.monthbird.app.R.string.card_undo), false) { onAction("undo") }
        }
    }
    if (card.note.isNotEmpty()) {
        Spacer(Modifier.height(designPx(8f)))
        Text(card.note, color = colors.onSurfaceVariant, fontSize = vfsp(24f))
    }
    if (!card.applied) {
        Spacer(Modifier.height(designPx(12f)))
        CardDivider()
        Spacer(Modifier.height(designPx(8f)))
        ApplyStrip(onAction)
    }
}

/** ch3 v1.1 SS10.3 form B: choices in the card; apply lands on form A. */
@Composable
private fun SetChoicesBody(card: MonthbirdViewModel.AssistantCard, onAction: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    var selected by remember(card) {
        mutableStateOf(card.options.mapIndexed { i, o -> i to o.checked }.filter { it.second }.map { it.first }.toSet())
    }
    Text(card.source, color = colors.onSurfaceVariant, fontSize = vfsp(24f))
    Spacer(Modifier.height(designPx(8f)))
    Text(card.question, color = colors.onSurface, fontSize = vfsp(32f), fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(designPx(12f)))
    CardDivider()
    card.options.forEachIndexed { i, option ->
        Row(
            Modifier
                .fillMaxWidth()
                .height(designPx(56f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    selected = if (card.multiSelect) {
                        if (i in selected) selected - i else selected + i
                    } else setOf(i)
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(designPx(24f)))
            val checked = i in selected
            val markShape = if (card.multiSelect) {
                RoundedCornerShape(designPx(4f))
            } else {
                androidx.compose.foundation.shape.CircleShape
            }
            // ch3: multi = square, single = circle — readable at 3 m.
            Box(
                Modifier
                    .size(designPx(24f))
                    .background(if (checked) colors.primary else androidx.compose.ui.graphics.Color.Transparent, markShape)
                    .border(designPx(2f), if (checked) colors.primary else colors.outlineVariant, markShape),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Text("\u2713", color = colors.onPrimary, fontSize = vfsp(16f))
                }
            }
            Spacer(Modifier.width(designPx(24f)))
            Text(option.label, color = colors.onSurface, fontSize = vfsp(24f))
        }
    }
    CardDivider()
    Spacer(Modifier.height(designPx(8f)))
    ApplyStrip(onAction = { onAction("apply:" + selected.joinToString(",")) })
}

/** ch3 v1.1 SS10.3 number stepper: [-] value [+], apply lands on form A. */
@Composable
private fun SetNumberBody(card: MonthbirdViewModel.AssistantCard, onAction: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    var value by remember(card) { mutableStateOf(if (card.numberValue == Int.MIN_VALUE) 0 else card.numberValue) }
    Text(card.source, color = colors.onSurfaceVariant, fontSize = vfsp(24f))
    Spacer(Modifier.height(designPx(8f)))
    Text(card.setLabel, color = colors.onSurfaceVariant, fontSize = vfsp(24f))
    Spacer(Modifier.height(designPx(12f)))
    Row(verticalAlignment = Alignment.CenterVertically) {
        StepButton("\u2212") { if (value > 0) value-- }
        Spacer(Modifier.width(designPx(24f)))
        Text(
            value.toString(),
            color = colors.onSurface,
            fontSize = vfsp(32f),
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.width(designPx(24f)))
        StepButton("+") { value++ }
    }
    Spacer(Modifier.height(designPx(12f)))
    CardDivider()
    Spacer(Modifier.height(designPx(8f)))
    ApplyStrip(onAction = { onAction("apply:" + value) })
}

@Composable
private fun StepButton(glyph: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(designPx(48f))
            .border(designPx(1f), colors.outline, RoundedCornerShape(designPx(12f)))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(glyph, color = colors.onSurface, fontSize = vfsp(24f))
    }
}

/** ch3 v1.1: cancel left, apply right; nothing lands before apply. */
@Composable
private fun ApplyStrip(onAction: (String) -> Unit, preselected: String = "") {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().height(designPx(56f)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CardButton(res(com.monthbird.app.R.string.card_cancel), false) { onAction("cancel") }
        Spacer(Modifier.weight(1f))
        Box(
            Modifier
                .width(designPx(92f))
                .height(designPx(44f))
                .background(colors.primary, RoundedCornerShape(designPx(22f)))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onAction("apply" + preselected) },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                res(com.monthbird.app.R.string.card_apply),
                color = colors.onPrimary,
                fontSize = vfsp(24f),
            )
        }
    }
}

/** ch3: 92x44 pill; `filled` = primary, `danger` = error, plain = outline. */
@Composable
private fun CardButton(
    label: String,
    filled: Boolean,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val bg = when {
        danger -> colors.error
        filled -> colors.primary
        else -> androidx.compose.ui.graphics.Color.Transparent
    }
    val fg = if (danger || filled) colors.onPrimary else colors.onSurface
    val shape = RoundedCornerShape(designPx(22f))
    // ch3 SS5.1 nominal 92x44; labels longer than 3 CJK chars (再说一次)
    // widen the pill instead of clipping — the height stays 44.
    val w = (92f + 24f * (label.length - 3).coerceAtLeast(0)).coerceAtMost(200f)
    Box(
        Modifier
            .width(designPx(w))
            .height(designPx(44f))
            .background(bg, shape)
            .then(if (filled || danger) Modifier else Modifier.border(designPx(1f), colors.outline, shape))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = fg, fontSize = vfsp(24f))
    }
}

@Composable
private fun CardDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(designPx(1f))
            .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
    )
}

/** ch4 §2: the input bar; submit swaps to the skeleton in place (§5). */
@Composable
private fun InputBar(
    text: String,
    onText: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val lines = (text.count { it == '\n' } + 1).coerceAtMost(3)
    val h = designPx(56f) + designPx(40f) * (lines - 1)
    val radius = if (lines == 1) 28f else 24f
    val canSend = text.isNotBlank()
    LaunchedEffect(Unit) { focus.requestFocus() }
    Surface(
        shape = RoundedCornerShape(designPx(radius)),
        color = colors.surface,
        border = BorderStroke(designPx(1f), colors.outline),
        shadowElevation = designPx(2f),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(h)
                .padding(start = designPx(28f)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                value = text,
                onValueChange = onText,
                textStyle = TextStyle(
                    color = colors.onSurface,
                    fontSize = vfsp(30f),
                    lineHeight = vfsp(40f),
                ),
                cursorBrush = SolidColor(colors.primary),
                maxLines = 3,
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focus),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (text.isEmpty()) {
                            Text(
                                res(com.monthbird.app.R.string.input_hint),
                                color = colors.onSurfaceVariant,
                                fontSize = vfsp(24f),
                                maxLines = 1,
                            )
                        }
                        inner()
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSubmit() }),
            )
            Spacer(Modifier.width(designPx(24f)))
            // ch4 §2: 96x40 send pill; empty text = @30% and inert.
            val sendBg = if (canSend) colors.primary else colors.primary.copy(alpha = 0.30f)
            Box(
                Modifier
                    .padding(vertical = designPx(8f))
                    .width(designPx(96f))
                    .height(designPx(40f))
                    .background(sendBg, RoundedCornerShape(designPx(20f)))
                    .then(
                        if (canSend) {
                            Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onSubmit,
                            )
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    res(com.monthbird.app.R.string.input_send),
                    color = colors.onPrimary,
                    fontSize = vfsp(24f),
                )
            }
            Spacer(Modifier.width(designPx(24f)))
        }
    }
}
