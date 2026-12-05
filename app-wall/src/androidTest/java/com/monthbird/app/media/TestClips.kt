package com.monthbird.app.media

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

/**
 * Generates a small H.264 clip on the device, for tests that need real video.
 *
 * Why generate rather than ship a file: a committed 1.7 MB MP4 is a blob nobody
 * reviews, and every future device test pays for it in checkout size. The
 * encoder that produces this clip is the same `MediaCodec` API under test, so a
 * platform where it fails is a platform worth knowing about — which is also why
 * this reports failure instead of throwing from a helper.
 *
 * The content is a moving colour gradient rather than noise: the tests verify
 * luma variance and channel spread on the decoded side, and flat noise would
 * pass those checks while a real photograph would not.
 */
object TestClips {

    /**
     * Writes an [width]x[height] H.264 MP4 at [fps] for [seconds] and returns it,
     * or null when the device has no AVC encoder (a rare but real configuration).
     */
    fun make(
        dir: File,
        name: String,
        width: Int,
        height: Int,
        fps: Int = 30,
        seconds: Int = 3,
    ): File? {
        val out = File(dir, name)
        if (out.exists() && out.length() > 0) return out
        dir.mkdirs()
        out.delete()

        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        return try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
                .apply {
                    setInteger(
                        MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
                    )
                    setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000)
                    setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                }
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec = encoder
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            val mux = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux
            var track = -1
            var muxing = false
            val info = MediaCodec.BufferInfo()
            val total = fps * seconds
            var submitted = 0
            var eosSent = false

            while (true) {
                if (!eosSent && submitted < total) {
                    val inIdx = encoder.dequeueInputBuffer(20_000)
                    if (inIdx >= 0) {
                        val buf = encoder.getInputBuffer(inIdx) ?: continue
                        buf.clear()
                        val yuv = frame(width, height, submitted, total)
                        buf.put(yuv)
                        encoder.queueInputBuffer(
                            inIdx, 0, yuv.size,
                            submitted * 1_000_000L / fps,
                            if (submitted == total - 1) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0,
                        )
                        submitted++
                        if (submitted == total) eosSent = true
                    }
                }

                when (val outIdx = encoder.dequeueOutputBuffer(info, 20_000)) {
                    MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (eosSent && submitted >= total) { /* keep draining */ }
                    }
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = mux.addTrack(encoder.outputFormat)
                        mux.start()
                        muxing = true
                    }
                    else -> {
                        if (outIdx < 0) continue
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                            info.size = 0
                        }
                        if (info.size > 0 && muxing && track >= 0) {
                            val buf = encoder.getOutputBuffer(outIdx)
                            if (buf != null) {
                                buf.position(info.offset)
                                buf.limit(info.offset + info.size)
                                mux.writeSampleData(track, buf, info)
                            }
                        }
                        encoder.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
            encoder.stop()
            if (muxing) mux.stop()
            if (out.length() > 0) out else null
        } catch (e: Exception) {
            out.delete()
            null
        } finally {
            runCatching { codec?.release() }
            runCatching { muxer?.release() }
        }
    }

    /**
     * One I420 frame with real colour and a moving band.
     *
     * The chroma planes must *vary*: an earlier version wrote neutral 128 for
     * both, which made a perfectly good clip grayscale and made the content
     * check on the decoded side fail — correctly, since a "colour" test that
     * never sees colour proves nothing. U and V now shift with the band so a
     * luma/chroma swap anywhere in the pipeline is visible.
     */
    private fun frame(width: Int, height: Int, index: Int, total: Int): ByteArray {
        val ySize = width * height
        val cSize = ySize / 4
        val out = ByteArray(ySize + 2 * cSize)
        val shift = (index * width / total)
        for (y in 0 until height) {
            for (x in 0 until width) {
                // A diagonal band plus a vertical gradient: compressible, but
                // with real spatial structure and real movement.
                val band = ((x + shift + y) % 128) < 64
                val base = (y * 255 / height)
                out[y * width + x] = (if (band) base else 255 - base).toByte()
            }
        }
        val cw = width / 2
        val ch = height / 2
        for (cy in 0 until ch) {
            for (cx in 0 until cw) {
                val i = cy * cw + cx
                // U pushes blue-yellow, V pushes red-cyan; both follow the same
                // moving diagonal as the luma band, offset by half a period.
                val phase = ((cx * 2 + shift + cy * 2) % 128)
                // Deliberately asymmetric: symmetric U/V around 128 cancels in
                // the channel means and reads as grey even though the chroma is
                // varying, which made this test pass over a black-and-white
                // picture. A net blue-red bias is what a colour photo has.
                val wave = (phase - 64) / 4
                out[ySize + i] = (128 + 34 + wave).coerceIn(0, 255).toByte()
                out[ySize + cSize + i] = (128 - 26 + wave).coerceIn(0, 255).toByte()
            }
        }
        return out
    }
}
