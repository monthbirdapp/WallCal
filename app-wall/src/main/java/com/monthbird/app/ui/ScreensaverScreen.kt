package com.monthbird.app.ui

import android.graphics.ImageDecoder
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.monthbird.app.R
import com.monthbird.app.data.WeatherStore
import com.monthbird.app.ui.theme.AppType
import com.monthbird.app.ui.theme.LocalFontScale
import com.monthbird.app.ui.theme.LocalMotion
import com.monthbird.app.ui.theme.Spacing
import kotlinx.coroutines.delay
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Fallback slide interval when the caller doesn't pass one. */
private const val SLIDE_MS = 5 * 60 * 1000L

/**
 * Photo screensaver: full-bleed images rotating every 5 minutes, with a
 * clock/date/weather overlay and the newest note from the message board.
 * A single tap anywhere — or BACK — dismisses it immediately.
 */
@Composable
fun ScreensaverScreen(
    onExit: () -> Unit,
    weather: WeatherStore,
    prefs: com.monthbird.app.data.DisplayPrefs = com.monthbird.app.data.DisplayPrefs.DEFAULT,
    intervalMs: Long = SLIDE_MS,
    shuffle: Boolean = false,
) {
    val context = LocalContext.current
    var photos by remember { mutableStateOf(loadPhotos(context)) }
    var index by remember { mutableIntStateOf(0) }
    val now = rememberNow(prefs.zone, intervalMs = 20_000)
    val currentWeather by weather.current.collectAsState()
    val fontScale = LocalFontScale.current
    val motion = LocalMotion.current

    // Kiosk etiquette: BACK always leaves the screensaver, no tap needed.
    androidx.activity.compose.BackHandler(onBack = onExit)

    LaunchedEffect(prefs) { weather.refreshIfNeeded() }
    LaunchedEffect(photos.size, intervalMs, shuffle) {
        while (photos.size > 1) {
            delay(intervalMs)
            index = if (shuffle) {
                // Random next slide, never the one already showing.
                val offsets = (1 until photos.size).toList()
                val keep = index % photos.size
                (keep + offsets.random()) % photos.size
            } else {
                (index + 1) % photos.size
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            // Spec: one tap anywhere dismisses the screensaver — no reveal
            // step, no corner button.
            .clickable(onClick = onExit),
    ) {
        if (photos.isNotEmpty()) {
            if (motion.transitionsEnabled) {
                // Gentle crossfade between slides instead of a hard cut.
                androidx.compose.animation.Crossfade(
                    targetState = index,
                    animationSpec = androidx.compose.animation.core.tween(700),
                    label = "screensaver-slide",
                ) { slide ->
                    val bitmap = photos.getOrNull(slide % photos.size)
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            } else {
                // LOW tier: hard cut, no animation runner, no extra frame.
                val bitmap = photos.getOrNull(index % photos.size)
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            // Scrim keeps the overlay readable on bright photos.
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.45f),
                            1f to Color.Transparent,
                        )
                    )
            )
        }

        Column(Modifier.padding(Spacing.xxl)) {
            ClockText(
                prefs = prefs,
                now = now,
                fontSize = (AppType.CLOCK * fontScale).sp,
                color = Color.White,
                fontWeight = FontWeight.Light,
            )
            Text(
                longDateText(now.toLocalDate()),
                color = Color.White.copy(alpha = 0.85f),
                fontSize = (AppType.HEAD * fontScale).sp,
            )
            if (currentWeather != null) Spacer(Modifier.height(Spacing.s))
            WeatherText(
                prefs = prefs,
                weather = currentWeather,
                fontSize = (AppType.DISPLAY * fontScale).sp,
                color = Color.White.copy(alpha = 0.9f),
                showRange = true,
            )
        }

        // No photos configured: say what to do instead of a black screen.
        if (photos.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        com.monthbird.app.ui.icons.WallIcons.Photos,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.6f),
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(Modifier.height(Spacing.m))
                    Text(
                        stringResource(R.string.ss_no_photos),
                        color = Color.White.copy(alpha = 0.75f),
                        fontSize = (AppType.BODY * fontScale).sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
        }

        // Newest message board note, bottom-left, subtle card.
        Box(Modifier.align(Alignment.BottomStart).padding(Spacing.xxl)) {
            LatestMessage(prefs)
        }

    }
}

@Composable
private fun LatestMessage(prefs: com.monthbird.app.data.DisplayPrefs) {
    val context = LocalContext.current
    val fontScale = LocalFontScale.current
    var latest by remember { mutableStateOf<Pair<String, Long>?>(null) }
    LaunchedEffect(Unit) {
        com.monthbird.app.data.SettingsStore.get(context).messagesFlow.collect { latest = it.firstOrNull() }
    }
    latest?.let { (text, at) ->
        Surface(
            shape = RoundedCornerShape(Spacing.chipRadius),
            color = Color.Black.copy(alpha = 0.55f),
        ) {
            Column(Modifier.padding(horizontal = Spacing.l, vertical = Spacing.s + 2.dp)) {
                Text("✉ " + DateTimeFormatter.ofPattern("MM-dd ").format(java.time.Instant.ofEpochMilli(at).atZone(prefs.zone)) + prefs.timeText(java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(at), prefs.zone)), color = Color.White.copy(alpha = 0.7f), fontSize = (AppType.TINY * fontScale).sp)
                Text(text, color = Color.White, fontSize = (AppType.HEAD * fontScale).sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Loads screensaver photos as bitmaps, downsampled to ~2Mpx (wall tablets are low-memory). */
private fun loadPhotos(context: android.content.Context): List<android.graphics.Bitmap> {
    val dir = File(context.filesDir, "screensaver")
    return dir.listFiles()
        ?.filter { it.isFile }
        ?.sortedBy { it.name }
        ?.map { file ->
            runCatching {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(file.path, bounds)
                var sample = 1
                while (bounds.outWidth * bounds.outHeight / (sample * sample) > 2_000_000) sample *= 2
                android.graphics.BitmapFactory.decodeFile(
                    file.path,
                    android.graphics.BitmapFactory.Options().apply { inSampleSize = sample },
                )
            }.getOrNull().also {
                if (it == null) android.util.Log.w("Monthbird", "photo decode failed: ${file.name}")
            }
        }
        .orEmpty()
        .filterNotNull()
}
