package com.monthbird.app.lan

import android.content.Context
import com.monthbird.app.hub.media.FrameSource
import com.monthbird.app.media.FrameEncoder
import com.monthbird.app.media.Media
import java.io.File

/**
 * The wall's own clips, decoded on demand for a screen that cannot play them.
 *
 * This is the Android side of [FrameSource]: the hub above it decides *when* to
 * send frames, and this decides *how* — with the same `MediaCodec` and the same
 * files the screensaver uses, so a remote display and the wall never disagree
 * about what is on.
 *
 * One decoder at a time, held by the open stream. A second display asking for
 * the same clip while the first is streaming gets its own decoder rather than
 * sharing one: two receivers at different points in the clip cannot share a
 * single decode cursor, and the alternative — one decoder driven to two pipes —
 * means both screens show whichever frame the other one pulled.
 */
class AndroidFrameSource(private val context: Context) : FrameSource {

    /**
     * Clips in the screensaver directory, newest filename order.
     *
     * The same directory and ordering as `ClipPlayer.clipsIn`, because the
     * remote screen must show the slideshow the household actually arranged,
     * not a second list that drifts when a file is added.
     */
    override fun clips(): List<String> =
        File(context.filesDir, "screensaver/media")
            .listFiles()
            ?.filter { it.isFile && Media.Admission.kindOf(it.name) == Media.Clip.Kind.VIDEO }
            ?.sortedBy { it.name }
            ?.map { it.absolutePath }
            .orEmpty()

    override fun open(path: String): FrameSource.Stream? {
        val encoder = FrameEncoder(path, quality = 60)
        if (!encoder.open()) {
            encoder.close()
            return null
        }
        return object : FrameSource.Stream {
            override val width: Int get() = encoder.frameSize.first
            override val height: Int get() = encoder.frameSize.second
            override val frameRate: Int get() = 30
            override fun nextJpeg(): ByteArray? = encoder.next()
            override fun close() = encoder.close()
        }
    }
}
