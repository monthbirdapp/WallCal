package com.monthbird.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Plays one clip at a time into a [Surface].
 *
 * The wall has no transport controls, so this is not a player in the app-store
 * sense: there is no pause, no seek, no position slider. [show] is the whole
 * API — the screensaver asks for a clip and this either draws it or reports why
 * it could not, and the screensaver moves on either way.
 *
 * Two resource rules, both learned from frame hardware:
 *
 *  - **A frozen frame is a lost budget.** [show] releases the previous clip
 *    before starting the next; two decoders alive at once on a 1 GB panel is an
 *    out-of-memory, not a smooth transition.
 *  - **Every path out must release.** A clip that fails to prepare, a surface
 *    that goes away, a call that throws — all of them end with no MediaPlayer
 *    holding a decoder, because a leaked one survives the screensaver and steals
 *    the memory the calendar needs.
 */
class ClipPlayer(private val context: Context) {

    /** Set by the UI once the surface exists; null before that. */
    private var surface: Surface? = null
    private var player: MediaPlayer? = null
    private var bitmap: Bitmap? = null

    /**
     * A clip asked for before the surface existed.
     *
     * The screensaver selects a clip the moment it opens and the SurfaceView
     * creates its surface a frame or two later, so without this the first clip
     * of every screensaver would be refused for "no decoder" — the surface is
     * simply not there yet, which is not the same thing.
     */
    private var pending: Media.Clip? = null

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    sealed interface State {
        data object Idle : State
        /** A still image is showing. */
        data object Still : State
        /** A video is playing. */
        data object Playing : State
        data class Failed(val reason: Media.Admission.Reason) : State
    }

    fun attach(surface: Surface?) {
        this.surface = surface
        if (surface == null) {
            release()
        } else {
            // A clip was waiting for exactly this surface.
            pending?.let { clip ->
                pending = null
                show(clip, true)
            }
        }
    }

    /**
     * Shows [clip], replacing whatever was showing.
     *
     * Blocking on the image decode is deliberate and bounded: it runs off the
     * frame's draw path (the caller invokes it from a coroutine), and an image
     * that is not ready yet is shown one interval late rather than as a
     * half-decoded frame.
     */
    fun show(clip: Media.Clip, hasVideoDecoder: Boolean): Media.Admission.Reason? {
        Media.Admission.reject(clip, hasVideoDecoder)?.let { reason ->
            release()
            _state.value = State.Failed(reason)
            return reason
        }
        return when (clip.kind) {
            Media.Clip.Kind.IMAGE -> {
                release()
                val decoded = runCatching {
                    BitmapFactory.decodeFile(clip.path)
                }.getOrNull()
                if (decoded == null) {
                    _state.value = State.Failed(Media.Admission.Reason.EMPTY)
                    Media.Admission.Reason.EMPTY
                } else {
                    bitmap = decoded
                    _state.value = State.Still
                    null
                }
            }
            Media.Clip.Kind.VIDEO -> playVideo(clip)
            Media.Clip.Kind.UNKNOWN -> Media.Admission.Reason.UNSUPPORTED_TYPE
        }
    }

    /** The still to draw, if an image is showing. */
    fun currentBitmap(): Bitmap? = bitmap

    private fun playVideo(clip: Media.Clip): Media.Admission.Reason? {
        val target = surface
        if (target == null) {
            // Not an error: the surface is created after composition. Remember
            // the clip and let attach() start it.
            pending = clip
            return null
        }
        release()
        val mp = MediaPlayer()
        return try {
            mp.setSurface(target)
            mp.setDataSource(clip.path)
            mp.isLooping = true
            mp.setOnPreparedListener {
                it.start()
                _state.value = State.Playing
            }
            mp.setOnErrorListener { _, _, _ ->
                // Clear the slot before releasing from inside the callback: a
                // release here while the field still points at this player would
                // double-release on the next show().
                if (player === mp) player = null
                runCatching { mp.release() }
                _state.value = State.Failed(Media.Admission.Reason.UNSUPPORTED_TYPE)
                true
            }
            mp.prepareAsync()
            player = mp
            null
        } catch (e: Exception) {
            runCatching { mp.release() }
            player = null
            _state.value = State.Failed(Media.Admission.Reason.UNSUPPORTED_TYPE)
            Media.Admission.Reason.UNSUPPORTED_TYPE
        }
    }

    /** Stops whatever is showing and frees the decoder. Idempotent. */
    fun release() {
        player?.let { mp ->
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }
        player = null
        bitmap?.recycle()
        bitmap = null
        _state.value = State.Idle
    }

    companion object {
        /**
         * Aspect ratio for a video, for letterboxing without starting a decoder.
         *
         * Uses [MediaMetadataRetriever], which reads the container header only —
         * cheap enough to call when a clip is added, which is when the settings
         * page needs the thumbnail to be the right shape.
         */
        fun videoAspect(path: String): Float? = runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(path)
                val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toFloatOrNull() ?: return null
                val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toFloatOrNull() ?: return null
                if (h <= 0f) null else w / h
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrNull()

        /** Lists the clips in a directory, newest filename order. */
        fun clipsIn(dir: File): List<Media.Clip> {
            if (!dir.isDirectory) return emptyList()
            return dir.listFiles()
                ?.filter { it.isFile }
                ?.sortedBy { it.name }
                ?.map { file ->
                    Media.Clip(
                        path = file.absolutePath,
                        kind = Media.Admission.kindOf(file.name),
                        byteSize = file.length(),
                    )
                }
                .orEmpty()
        }

        /**
         * A safe local filename for a picked document.
         *
         * The display name can carry slashes, spaces and characters a filesystem
         * rejects; the extension is kept because [Media.Admission.kindOf] reads
         * it. A name that cannot be reduced to something safe gets a timestamp
         * instead — a clip the player cannot address is worse than a clip with an
         * ugly name.
         */
        fun nameOf(context: Context, uri: android.net.Uri): String {
            val display = runCatching {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx < 0) null else cursor.getString(idx)
                }
            }.getOrNull() ?: uri.lastPathSegment.orEmpty()

            val ext = display.substringAfterLast('.', "").lowercase()
                .takeIf { it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() } }
                ?: "mp4"
            val stem = display.substringBeforeLast('.', display)
                .map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }
                .joinToString("")
                .take(48)
                .ifBlank { "clip_${System.currentTimeMillis()}" }
            return "$stem.$ext"
        }
    }
}
