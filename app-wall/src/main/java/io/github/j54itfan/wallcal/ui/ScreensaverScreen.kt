package io.github.monthbirdapp.wallcal.ui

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import io.github.monthbirdapp.wallcal.R
import io.github.monthbirdapp.wallcal.data.WeatherStore
import io.github.monthbirdapp.wallcal.ui.theme.AppType
import io.github.monthbirdapp.wallcal.ui.theme.LocalFontScale
import io.github.monthbirdapp.wallcal.ui.theme.Spacing
import kotlinx.coroutines.delay
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private const val SLIDE_MS = 5 * 60 * 1000L

/**
 * Photo screensaver: full-bleed images rotating every 5 minutes, with a
 * clock/date/weather overlay and the newest note from the message board.
 * Any tap briefly reveals the exit button.
 */
@Composable
fun ScreensaverScreen(
    onExit: () -> Unit,
    weather: WeatherStore,
    prefs: io.github.monthbirdapp.wallcal.data.DisplayPrefs = io.github.monthbirdapp.wallcal.data.DisplayPrefs.DEFAULT,
) {
    val context = LocalContext.current
    var photos by remember { mutableStateOf(loadPhotos(context)) }
    var index by remember { mutableIntStateOf(0) }
    var now by remember { mutableStateOf(java.time.LocalDateTime.now(prefs.zone)) }
    var showControls by remember { mutableStateOf(false) }
    val currentWeather by weather.current.collectAsState()
    val fontScale = LocalFontScale.current

    // Kiosk etiquette: BACK always leaves the screensaver, no tap needed.
    androidx.activity.compose.BackHandler(onBack = onExit)

    LaunchedEffect(prefs) {
        weather.refreshIfNeeded()
        while (true) {
            now = java.time.LocalDateTime.now(prefs.zone)
            delay(20_000)
        }
    }
    LaunchedEffect(photos.size) {
        while (photos.size > 1) {
            delay(SLIDE_MS)
            index = (index + 1) % photos.size
        }
    }
    LaunchedEffect(showControls) {
        if (showControls) {
            delay(6_000)
            showControls = false
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable { showControls = true },
    ) {
        if (photos.isNotEmpty()) {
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
            Text(
                prefs.timeText(now),
                color = Color.White,
                fontSize = (AppType.CLOCK * fontScale).sp,
                fontWeight = FontWeight.Light,
            )
            Text(
                now.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()) + ", " +
                    DateTimeFormatter.ofPattern("MMMM d").format(now),
                color = Color.White.copy(alpha = 0.85f),
                fontSize = (AppType.HEAD * fontScale).sp,
            )
            currentWeather?.let { w ->
                Spacer(Modifier.height(Spacing.s))
                Text(
                    "${w.glyph} ${prefs.tempText(w.temperature)}  ${prefs.tempRangeText(w.max, w.min)}",
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = (AppType.DISPLAY * fontScale).sp,
                )
            }
        }

        // Newest message board note, bottom-left, subtle card.
        Box(Modifier.align(Alignment.BottomStart).padding(Spacing.xxl)) {
            LatestMessage(prefs)
        }

        if (showControls) {
            Surface(
                modifier = Modifier.align(Alignment.TopEnd).padding(Spacing.l),
                shape = RoundedCornerShape(Spacing.cardRadius),
                color = Color.Black.copy(alpha = 0.6f),
            ) {
                TextButton(onClick = onExit) {
                    Text(stringResource(R.string.exit_screensaver), color = Color.White)
                }
            }
        }
    }
}

@Composable
private fun LatestMessage(prefs: io.github.monthbirdapp.wallcal.data.DisplayPrefs) {
    val context = LocalContext.current
    val fontScale = LocalFontScale.current
    var latest by remember { mutableStateOf<Pair<String, Long>?>(null) }
    LaunchedEffect(Unit) {
        io.github.monthbirdapp.wallcal.data.SettingsStore.get(context).messagesFlow.collect { latest = it.firstOrNull() }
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
                if (it == null) android.util.Log.w("WallCal", "photo decode failed: ${file.name}")
            }
        }
        .orEmpty()
        .filterNotNull()
}
