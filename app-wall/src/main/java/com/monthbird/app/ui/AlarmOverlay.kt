package com.monthbird.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.monthbird.app.R
import com.monthbird.app.alarm.AlertSequence
import com.monthbird.app.ui.theme.AppType
import com.monthbird.app.ui.theme.LocalFontScale
import com.monthbird.app.ui.theme.Spacing
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * The full-screen alert.
 *
 * A wall is in a room, always awake, and nobody is watching the notification
 * shade — so the only reminder that works is one that takes the screen. The
 * layout is built for reading from across a room: the title is the largest type
 * on the panel, and there are two decisions, dismiss and snooze, at finger size.
 *
 * Three behaviours that are not obvious from the drawing:
 *
 *  - **The screensaver and the sleep dimming yield to it.** An alert that arrives
 *    while the panel is dark must not be invisible; the caller clears both, and
 *    this composable also re-asserts full brightness, because a wall that dimmed
 *    to 0 overnight would otherwise show the alert at 0.
 *  - **Dismiss is the primary action but not the default focus.** Nothing is
 *    auto-focused and nothing auto-dismisses: a countdown that closes the alert
 *    on its own is how people miss the thing they asked to be reminded of.
 *  - **The repeat is scheduled by the caller, not here.** This composable is a
 *    view of [AlertSequence.Ring]; arming the next ring belongs to the code that
 *    owns the AlarmManager.
 */
@Composable
fun AlarmOverlay(
    ring: AlertSequence.Ring,
    /** What dismissing and snoozing do; the ring itself is armed by the caller. */
    snoozeMinutes: Int,
    onSnooze: () -> Unit,
    onDismiss: () -> Unit,
) {
    // BACK dismisses, because otherwise the one physical control on the frame
    // would be the only way to silence a wall that is ringing.
    BackHandler { onDismiss() }

    // Full brightness while the alert is up. The window attribute is owned by the
    // wall screen, which may have dimmed for sleep; an alert seen at 0% is not an
    // alert.
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(ring.key) {
        val window = (context as? android.app.Activity)?.window ?: return@LaunchedEffect
        window.attributes = window.attributes.apply { screenBrightness = 1f }
    }

    val fontScale = LocalFontScale.current
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.82f)),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(Spacing.cardRadius),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.widthIn(max = 720.dp).padding(Spacing.l),
        ) {
            Column(
                Modifier.padding(Spacing.xl),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.m),
            ) {
                Text(
                    if (ring.repeat > 0) {
                        stringResource(R.string.alarm_again, ring.repeat)
                    } else {
                        stringResource(R.string.alarm_now)
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.error,
                )
                Text(
                    ring.title,
                    style = MaterialTheme.typography.headlineLarge,
                    fontSize = (AppType.CLOCK * fontScale * 0.72f).coerceAtMost(52f).sp,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    stringResource(
                        R.string.alarm_at,
                        DateTimeFormatter.ofPattern("HH:mm").format(
                            LocalTime.from(ring.at.atZone(java.time.ZoneId.systemDefault())),
                        ),
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Row(
                    Modifier.fillMaxWidth().padding(top = Spacing.m),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.m),
                ) {
                    // Snooze on the left, dismiss on the right: reading order on
                    // the wall is left to right, and the dismissing action goes
                    // where a person's hand already is after reading the title.
                    TextButton(
                        onClick = onSnooze,
                        modifier = Modifier.weight(1f).padding(vertical = Spacing.s),
                    ) {
                        Text(
                            stringResource(R.string.alarm_snooze, snoozeMinutes),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(Spacing.controlRadius),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    ) {
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.padding(vertical = Spacing.s),
                        ) {
                            Text(
                                stringResource(R.string.alarm_dismiss),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        }
                    }
                }
            }
        }
    }
}
