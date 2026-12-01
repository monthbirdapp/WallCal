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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.monthbirdapp.wallcal.data.WeatherStore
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
) {
    val context = LocalContext.current
    var photos by remember { mutableStateOf(loadPhotos(context)) }
    var index by remember { mutableIntStateOf(0) }
    var now by remember { mutableStateOf(java.time.LocalDateTime.now()) }
    var showControls by remember { mutableStateOf(false) }
    val currentWeather by weather.current.collectAsState()

    LaunchedEffect(Unit) {
        weather.refreshIfNeeded()
        while (true) {
            now = java.time.LocalDateTime.now()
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
        val bitmap = photos.getOrNull(index % photos.size.coerceAtLeast(1))
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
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

        Column(Modifier.padding(28.dp)) {
            Text(
                DateTimeFormatter.ofPattern("HH:mm").format(now),
                color = Color.White,
                fontSize = 64.sp,
                fontWeight = FontWeight.Light,
            )
            Text(
                now.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()) + ", " +
                    DateTimeFormatter.ofPattern("MMMM d").format(now),
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 18.sp,
            )
            currentWeather?.let { w ->
                Spacer(Modifier.height(8.dp))
                Text(
                    "${w.glyph} ${w.temperature}°  ↑${w.max}° ↓${w.min}°",
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 20.sp,
                )
            }
        }

        // Newest message board note, bottom-left, subtle card.
        Box(Modifier.align(Alignment.BottomStart).padding(28.dp)) {
            LatestMessage()
        }

        if (showControls) {
            Surface(
                modifier = Modifier.align(Alignment.TopEnd).padding(20.dp),
                shape = RoundedCornerShape(12.dp),
                color = Color.Black.copy(alpha = 0.6f),
            ) {
                TextButton(onClick = onExit) {
                    Text("Exit screensaver", color = Color.White)
                }
            }
        }
    }
}

@Composable
private fun LatestMessage() {
    val context = LocalContext.current
    var latest by remember { mutableStateOf<Pair<String, Long>?>(null) }
    LaunchedEffect(Unit) {
        io.github.monthbirdapp.wallcal.data.SettingsStore.get(context).messagesFlow.collect { latest = it.firstOrNull() }
    }
    latest?.let { (text, at) ->
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = Color.Black.copy(alpha = 0.55f),
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text("✉ " + DateTimeFormatter.ofPattern("MM-dd HH:mm").format(java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault())), color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
                Text(text, color = Color.White, fontSize = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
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
