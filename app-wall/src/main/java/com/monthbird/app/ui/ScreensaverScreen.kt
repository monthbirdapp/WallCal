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
    /**
     * Video clips to play mixed with the photos, in filename order.
     *
     * Empty for every build that has not opted into the media module, which is
     * why the photos path below is unchanged. When non-empty the slideshow
     * alternates photos and clips on the same interval, because a household
     * that adds one video means "and also this", not "instead of my photos".
     */
    videoClips: List<com.monthbird.app.media.Media.Clip> = emptyList(),
    hasVideoDecoder: Boolean = false,
    /**
     * A LAN hub that will send frames for a clip this panel cannot decode.
     *
     * The third display tier, and the one that makes a low-end panel a video
     * frame at all: a device with a JPEG decoder but no H.264 asks a capable
     * machine on the same network for frames. Empty (the default) means "play
     * locally or not at all" — sending video across a household's network is
     * never something to discover, only to choose.
     *
     * Experimental: not every clip decodes at a watchable rate on every
     * transcoder, which is stated on the settings page rather than promised
     * away here.
     */
    transcodeFrom: String = "",
    onTranscodeError: (String) -> Unit = {},
) {
    val context = LocalContext.current
    var photos by remember { mutableStateOf(loadPhotos(context)) }
    var index by remember { mutableIntStateOf(0) }
    val now = rememberNow(prefs.zone, intervalMs = 20_000)
    val currentWeather by weather.current.collectAsState()
    val fontScale = LocalFontScale.current
    val motion = LocalMotion.current

    // Videos, when the media module is in use. `video` is the step counter that
    // decides which clip shows; it advances on the same interval as the photos,
    // so adding a clip makes it a slide in the same slideshow rather than a
    // separate mode with its own controls.
    var videoStep by remember { mutableIntStateOf(0) }
    val clipIndex = if (videoClips.isEmpty()) -1 else
        com.monthbird.app.media.Media.next(videoClips, videoStep, shuffle) { kotlin.random.Random.nextInt() }
    val currentClip = videoClips.getOrNull(clipIndex)

    // One player for the whole screensaver. Attached to the surface below and
    // released when the screensaver leaves, so a video never outlives the screen
    // that owns its decoder.
    val player = remember { com.monthbird.app.media.ClipPlayer(context) }
    // Collected so the clock/overlay can react to a clip failing (a decoder
    // error should not leave a black rectangle behind the clock forever), but
    // the surface below is gated on the clip, not on this state.
    val clipState by player.state.collectAsState()
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { player.release() }
    }

    // The remote path: a hub sends frames this panel can decode even though it
    // could not decode the file itself. While it is running it *is* the
    // screensaver — a panel with no H.264 has no local clip to alternate with,
    // and mixing a black failed-decode rectangle between stream frames would
    // look broken rather than like a slideshow.
    val remote = transcodeFrom.isNotBlank() && !hasVideoDecoder
    var remoteFrame by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var remoteError by remember { mutableStateOf("") }
    val stream = remember(transcodeFrom, remote) {
        if (!remote) null else {
            val base = if (transcodeFrom.startsWith("http")) transcodeFrom
            else "http://$transcodeFrom:8734"
            com.monthbird.app.media.MjpegStream(
                url = "$base/media/stream?fps=10&max=3600",
                baseUrl = base,
                maxWidth = context.resources.displayMetrics.widthPixels,
                maxHeight = context.resources.displayMetrics.heightPixels,
            )
        }
    }
    androidx.compose.runtime.DisposableEffect(stream) {
        // The bitmap Compose is drawing right now. Recycling it the instant a
        // new frame arrives would blank the screen for a frame, so the previous
        // one is retired and freed on the *following* frame — one panel-sized
        // bitmap of extra memory, in exchange for never drawing a recycled one.
        var drawable: android.graphics.Bitmap? = null
        var retired: android.graphics.Bitmap? = null
        if (stream != null) {
            stream.start(
                onFrame = { frame ->
                    // Hop to the main thread: the reader owns the bitmap and the
                    // view must not touch it from there.
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        retired?.let { if (!it.isRecycled) it.recycle() }
                        retired = drawable
                        drawable = frame.bitmap
                        remoteFrame = frame.bitmap
                        remoteError = ""
                    }
                },
                onError = { message ->
                    remoteError = message
                    onTranscodeError(message)
                },
            )
        }
        onDispose {
            stream?.close()
            retired?.let { if (!it.isRecycled) it.recycle() }
            drawable?.let { if (!it.isRecycled) it.recycle() }
            remoteFrame = null
        }
    }

    // Kiosk etiquette: BACK always leaves the screensaver, no tap needed.
    androidx.activity.compose.BackHandler(onBack = onExit)

    LaunchedEffect(prefs) { weather.refreshIfNeeded() }
    // Load the current clip whenever the slideshow moves. Keyed on both the
    // step and whether there are clips, so adding one on the settings page and
    // coming back does not wait a full interval for the first frame.
    LaunchedEffect(clipIndex, videoClips.size, remote) {
        val clip = currentClip
        // A remote-playing panel has no local clip to show: the hub is sending
        // frames instead. Showing both would put a decoder-less decoder error
        // under the stream.
        if (remote) { player.release(); return@LaunchedEffect }
        if (clip == null) player.release() else player.show(clip, hasVideoDecoder)
    }
    LaunchedEffect(photos.size, videoClips.size, intervalMs, shuffle, remote) {
        // A remote stream is continuous: there is no slide to advance, so the
        // timer is not started at all rather than ticking behind the video.
        if (remote) return@LaunchedEffect
        val total = photos.size + videoClips.size
        while (total > 1) {
            delay(intervalMs)
            index = if (shuffle) {
                // Random next slide, never the one already showing.
                val offsets = (1 until photos.size).toList()
                val keep = index % photos.size.coerceAtLeast(1)
                (keep + offsets.random()) % photos.size.coerceAtLeast(1)
            } else {
                (index + 1) % photos.size.coerceAtLeast(1)
            }
            if (videoClips.isNotEmpty()) videoStep++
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
        // The surface is always present while a clip is on deck, not only once
        // playback has started: the player needs a surface before it can
        // prepare, so gating the view on "already playing" was a deadlock — no
        // surface, so nothing plays, so no surface. Keyed on whether a clip is
        // selected, which is known synchronously.
        // Remote frames, when a hub is sending them. A plain Image, not a
        // SurfaceView: the frames arrive as decoded bitmaps, so there is no
        // decoder to draw into a surface and no reason to pay for one.
        if (remote && remoteFrame != null) {
            Image(
                bitmap = remoteFrame!!.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                // Filtering on: the hub may send a size that differs from this
                // panel, and a nearest-neighbour upscale of a photograph reads
                // as jagged rather than as sharp.
                filterQuality = androidx.compose.ui.graphics.FilterQuality.Low,
            )
        }
        if (!remote && currentClip != null) {
            // A SurfaceView, not a Compose Image: the decoder draws straight to
            // the surface, so the frame never passes through the BlitBuffer the
            // 1 GB panels cannot afford. fillMaxSize + CENTER_CROP via the
            // holder keeps a portrait clip from showing two black bars on a
            // landscape wall.
            androidx.compose.ui.viewinterop.AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    android.view.SurfaceView(ctx).apply {
                        holder.addCallback(object : android.view.SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                                // Attaches only. The player already holds the
                                // clip that was selected before this surface
                                // existed and starts it from here; calling
                                // show() here as well would restart the video.
                                player.attach(holder.surface)
                            }
                            override fun surfaceChanged(
                                holder: android.view.SurfaceHolder,
                                format: Int, width: Int, height: Int,
                            ) = Unit
                            override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {
                                player.attach(null)
                            }
                        })
                    }
                },
            )
        }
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

        // A remote stream that has not produced a frame yet is not "empty": it
        // is waiting, and the difference is the whole reason someone is staring
        // at a black screen. Say which it is, and why, rather than prompting
        // for photos on a panel that has video configured.
        if (remote && remoteFrame == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        if (remoteError.isBlank()) {
                            stringResource(R.string.ss_video_connecting, transcodeFrom)
                        } else {
                            stringResource(R.string.ss_video_unreachable, transcodeFrom, remoteError)
                        },
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = (AppType.BODY * fontScale).sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.padding(Spacing.xxl),
                    )
                }
            }
        } else if (!remote && photos.isEmpty() && videoClips.isEmpty()) {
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
