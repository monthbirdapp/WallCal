package com.monthbird.app.control

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.monthbird.app.R
import com.monthbird.app.ui.SettingsHeader
import com.monthbird.app.ui.icons.WallIcons
import com.monthbird.app.ui.theme.Spacing

/**
 * The wall's own screen, on the phone.
 *
 * Not a re-drawing of the calendar. The bitmap comes from `GET /render`, where
 * the wall runs its real `onDraw` offscreen, so what a user sees here cannot
 * disagree with the device — a preview built from `/status` would need its own
 * layout code and would drift the first time the grid changed.
 *
 * A tap maps back through the same contract: the phone converts the touch to the
 * frame's pixels and posts them to `/tap`, and the wall replays a real touch
 * through its own view tree. So tapping the 14th here selects the 14th there,
 * including the press feedback and the 48 dp targets.
 */
@Composable
internal fun PreviewScreen(vm: ControlViewModel, onBack: () -> Unit) {
    val preview by vm.preview.collectAsState()
    val busy by vm.previewBusy.collectAsState()

    androidx.compose.runtime.LaunchedEffect(Unit) { vm.loadPreview() }

    Column(Modifier.fillMaxSize()) {
        SettingsHeader(stringResource(R.string.preview_wall), onBack = {
            vm.clearPreview()
            onBack()
        }) {
            TextButton(onClick = { vm.loadPreview() }, enabled = !busy) {
                Text(stringResource(R.string.refresh_now))
            }
        }

        Column(
            Modifier
                .fillMaxSize()
                .padding(Spacing.l),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(R.string.preview_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(Spacing.m))

            val frame = preview
            if (frame == null) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    if (busy) {
                        CircularProgressIndicator()
                    } else {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                WallIcons.Device,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(24.dp),
                            )
                            Spacer(Modifier.height(Spacing.m))
                            Text(
                                stringResource(R.string.preview_failed),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(Spacing.m))
                            TextButton(onClick = { vm.loadPreview() }) {
                                Text(stringResource(R.string.refresh_now))
                            }
                        }
                    }
                }
            } else {
                val image = androidx.compose.runtime.remember(frame) {
                    frame.asImageBitmap()
                }
                // The tap coordinate is computed from the composable's own box
                // and scaled to the frame's pixel size — not from the window and
                // not from density — because the frame was rendered at a size the
                // wall chose, and that size is the space /tap expects.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .aspectRatio(frame.width.toFloat() / frame.height.toFloat())
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .pointerInput(frame) {
                            detectTapGestures { offset ->
                                val sx = frame.width / size.width.toFloat()
                                val sy = frame.height / size.height.toFloat()
                                vm.tapPreview(
                                    (offset.x * sx).toInt().coerceIn(0, frame.width - 1),
                                    (offset.y * sy).toInt().coerceIn(0, frame.height - 1),
                                )
                            }
                        },
                ) {
                    Image(
                        bitmap = image,
                        contentDescription = stringResource(R.string.preview_wall_cd),
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                    if (busy) {
                        CircularProgressIndicator(Modifier.align(Alignment.Center))
                    }
                }
            }
        }
    }
}
