package com.monthbird.app.media

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Turns a clip into a sequence of JPEG frames a decoder-less screen can draw.
 *
 * The premise this rests on was measured, not assumed. On the 1 GB reference
 * panel a remote receiver decodes a 800x480 JPEG in 13-14 ms (p95), against a
 * 41.7 ms budget at 24 fps, and the same frame is 41 KB — about 10 Mbit/s at
 * 30 fps against a 43 Mbit/s observed link. So the transport is JPEG, and the
 * interesting question moved to this side: can the *sender* produce frames
 * faster than real time?
 *
 * The path is deliberately short:
 *
 * ```
 * MediaExtractor -> MediaCodec (H.264) -> NV21 bytes -> YuvImage -> JPEG
 * ```
 *
 * No Bitmap is allocated per frame. The decoder's output plane *is* NV21 once
 * the chroma stride is handled, and [YuvImage] compresses it straight from
 * memory. Going through a Bitmap would add a full ARGB copy per frame — 1.5 MB
 * of copy at panel size — to reach an encoder that accepts the YUV the decoder
 * already produced. On a 1 GB device that copy is the difference between
 * keeping up and not.
 *
 * Two constraints on the codec, both learned from devices:
 *
 *  - **Colour format is negotiated, not requested.** Panels disagree (the
 *    MT8167S offers `COLOR_FormatYUV420Flexible`, some rockchips only semi/planar
 *    constants). [pickColorFormat] reads the codec's capabilities and picks the
 *    first format this class can convert; asking for one that is not there
 *    fails at `configure` with a message that names no alternative.
 *  - **The decoder must not drop frames for a still watcher.** `KEY_OPERATING_RATE`
 *    is left at its default; the wall is the only consumer and it needs every
 *    frame it paid for.
 *
 * The class is a one-shot stream: [open] prepares, [next] yields frames at the
 * clip's own pace, [close] releases the codec. A loop is the caller's job
 * because "loop the clip" is a screensaver policy, not a decoding detail.
 */
class FrameEncoder(
    private val path: String,
    /** 0-100; 60 keeps 800x480 real content near 30-35 KB. */
    private val quality: Int = 60,
) {

    private var extractor: MediaExtractor? = null
    private var codec: MediaCodec? = null
    private var trackIndex = -1
    private var format: MediaFormat? = null
    private var colorFormat = 0
    private var width = 0
    private var height = 0
    private var frameDurationUs = 33_333L

    /** Set once the input port has been told to drain; the extractor stays put. */
    private var eosQueued = false

    /** Reused so a long clip does not allocate one buffer per frame. */
    private val nv21 = ByteArrayHolder()

    val frameSize: Pair<Int, Int> get() = width to height

    /**
     * Prepares the decoder. Returns false when the file cannot be decoded at
     * all — the caller reports that rather than starting a stream that will
     * yield nothing.
     */
    fun open(): Boolean {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(path)
            val track = (0 until ex.trackCount).firstOrNull { i ->
                ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("video/") == true
            } ?: run { ex.release(); return false }
            ex.selectTrack(track)
            trackIndex = track
            val fmt = ex.getTrackFormat(track)
            format = fmt
            width = fmt.getInteger(MediaFormat.KEY_WIDTH)
            height = fmt.getInteger(MediaFormat.KEY_HEIGHT)
            frameDurationUs = (fmt.getInteger(MediaFormat.KEY_FRAME_RATE).takeIf { it > 0 }
                ?.let { 1_000_000L / it }) ?: 33_333L

            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: return false
            val decoder = MediaCodec.createDecoderByType(mime)
            colorFormat = pickColorFormat(decoder, mime)
            android.util.Log.i(
                "MBFrameEncoder",
                "opened $path ${width}x$height mime=$mime colorFormat=0x${colorFormat.toString(16)} " +
                    "supported=${decoder.codecInfo.getCapabilitiesForType(mime).colorFormats.map { "0x" + it.toString(16) }}",
            )
            decoder.configure(fmt, null, null, 0)
            decoder.start()
            extractor = ex
            codec = decoder
            true
        } catch (e: Exception) {
            runCatching { ex.release() }
            false
        }
    }

    /**
     * The next frame's JPEG bytes, or null at end of stream.
     *
     * **Null means end, not "nothing yet".** This loop keeps polling while the
     * decoder is merely slow; an earlier version returned on the first
     * `TRY_AGAIN_LATER`, and on the MT8167S — whose OMX component takes about
     * two seconds to come up — that read as "clip finished" before a single
     * frame had been produced. The two conditions are opposite and must not
     * share a return value.
     *
     * [timeoutUs] bounds the *whole* call, so a decoder that has genuinely
     * wedged still gives the request thread its time back.
     */
    fun next(timeoutUs: Long = 8_000_000): ByteArray? {
        val decoder = codec ?: return null
        val ex = extractor ?: return null
        val info = MediaCodec.BufferInfo()
        val deadline = System.nanoTime() + timeoutUs * 1_000

        while (System.nanoTime() < deadline) {
            val inIdx = decoder.dequeueInputBuffer(10_000)
            if (inIdx >= 0) {
                val buf = decoder.getInputBuffer(inIdx) ?: ByteBuffer.allocate(0)
                val size = if (eosQueued) -1 else ex.readSampleData(buf, 0)
                if (size < 0) {
                    decoder.queueInputBuffer(
                        inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                    )
                    eosQueued = true
                } else {
                    decoder.queueInputBuffer(inIdx, 0, size, ex.sampleTime, 0)
                    ex.advance()
                }
            }

            when (val outIdx = decoder.dequeueOutputBuffer(info, 10_000)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> continue
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val out = decoder.outputFormat
                    width = out.getInteger(MediaFormat.KEY_WIDTH)
                    height = out.getInteger(MediaFormat.KEY_HEIGHT)
                }
                else -> {
                    if (outIdx < 0) continue
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        decoder.releaseOutputBuffer(outIdx, false)
                        return null
                    }
                    return try {
                        compress(decoder, outIdx, info)
                    } finally {
                        decoder.releaseOutputBuffer(outIdx, false)
                    }
                }
            }
        }
        return null
    }

    private fun compress(decoder: MediaCodec, outIdx: Int, info: MediaCodec.BufferInfo): ByteArray? {
        if (width <= 0 || height <= 0) return null
        if (colorFormat == MediaCodecInfo_ColorFormatYuv420Flexible) {
            // Flexible is an *Image*, not a byte layout: the codec announces row
            // and pixel strides that may pad the luma to a 16-pixel boundary.
            // Reading it as flat I420 is what produces a diagonal smear, so this
            // path goes through the stride-aware plane reader.
            return compressImage(decoder, outIdx)
        }
        val buf = decoder.getOutputBuffer(outIdx) ?: return null
        buf.position(info.offset)
        buf.limit(info.offset + info.size)

        val yuv = when (colorFormat) {
            MediaCodecInfo_ColorFormatYuv420SemiPlanar,
            MediaCodecInfo_ColorFormatNv12 -> semiPlanarToNv21(buf)
            MediaCodecInfo_ColorFormatYuv420Planar -> planarToNv21(buf)
            else -> null
        } ?: return null

        return jpegOf(yuv)
    }

    private fun jpegOf(yuv: ByteArray): ByteArray? {
        val out = ByteArrayOutputStream(yuv.size / 3)
        runCatching {
            YuvImage(yuv, ImageFormat.NV21, width, height, null)
                .compressToJpeg(Rect(0, 0, width, height), quality, out)
        }.onFailure { return null }
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }

    /**
     * Flexible output, read through the plane strides the codec reported.
     *
     * The two chroma planes are interleaved into NV21 one row at a time, honouring
     * `rowStride` and `pixelStride` rather than assuming them equal to `width`.
     */
    private fun compressImage(decoder: MediaCodec, outIdx: Int): ByteArray? {
        val image = runCatching { decoder.getOutputImage(outIdx) }.getOrNull() ?: return null
        val w = image.width
        val h = image.height
        val planes = image.planes
        if (planes.size < 3) return null
        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]
        val yBuf = yPlane.buffer
        val yRow = yPlane.rowStride
        val yPix = if (yPlane.pixelStride > 0) yPlane.pixelStride else 1

        val ySize = w * h
        val cSize = (w / 2) * (h / 2)
        val arr = nv21.get(ySize + 2 * cSize)

        var o = 0
        for (row in 0 until h) {
            val base = row * yRow
            for (col in 0 until w) {
                arr[o++] = yBuf.get(base + col * yPix)
            }
        }

        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val uRow = uPlane.rowStride
        val vRow = vPlane.rowStride
        val uPix = if (uPlane.pixelStride > 0) uPlane.pixelStride else 1
        val vPix = if (vPlane.pixelStride > 0) vPlane.pixelStride else 1
        val cw = w / 2
        val ch = h / 2
        // Re-read and reset width/height to the image's own: a decoder may hand
        // back a size that differs from what configure() was told (cropping),
        // and YuvImage trusts the numbers it is given.
        val savedW = width
        val savedH = height
        width = w
        height = h
        o = ySize
        for (row in 0 until ch) {
            for (col in 0 until cw) {
                arr[o++] = vBuf.get(row * vRow + col * vPix)
                arr[o++] = uBuf.get(row * uRow + col * uPix)
            }
        }
        val jpeg = jpegOf(arr)
        width = savedW
        height = savedH
        return jpeg
    }

    /** I420 -> NV21: interleave U/V and copy the planes out. */
    private fun planarToNv21(buf: ByteBuffer): ByteArray? {
        val ySize = width * height
        val cSize = ySize / 4
        if (buf.remaining() < ySize + 2 * cSize) return null
        val arr = nv21.get(ySize + 2 * cSize)
        buf.get(arr, 0, ySize)
        val u = ByteArray(cSize)
        val v = ByteArray(cSize)
        buf.get(u)
        buf.get(v)
        var o = ySize
        for (i in 0 until cSize) {
            arr[o++] = v[i]
            arr[o++] = u[i]
        }
        return arr
    }

    /** NV12 -> NV21: the two chroma planes swap, nothing else moves. */
    private fun semiPlanarToNv21(buf: ByteBuffer): ByteArray? {
        val ySize = width * height
        if (buf.remaining() < ySize + ySize / 2) return null
        val arr = nv21.get(ySize + ySize / 2)
        buf.get(arr, 0, ySize)
        var i = ySize
        while (i + 1 < arr.size) {
            val a = buf.get()
            val b = buf.get()
            // NV12 is U first; NV21 is V first.
            arr[i] = b
            arr[i + 1] = a
            i += 2
        }
        return arr
    }

    fun close() {
        codec?.let { c ->
            runCatching { c.stop() }
            runCatching { c.release() }
        }
        codec = null
        extractor?.let { runCatching { it.release() } }
        extractor = null
    }

    private class ByteArrayHolder {
        private var data = ByteArray(0)
        fun get(size: Int): ByteArray {
            if (data.size < size) data = ByteArray(size)
            return data
        }
    }

    private companion object {
        const val MediaCodecInfo_ColorFormatYuv420Flexible = 0x7F420888
        const val MediaCodecInfo_ColorFormatYuv420SemiPlanar = 21
        const val MediaCodecInfo_ColorFormatYuv420Planar = 19
        const val MediaCodecInfo_ColorFormatNv12 = 0x7F000789

        /**
         * Chooses a colour format this class can convert.
         *
         * Prefers planar (simplest to interleave), then NV12, then flexible.
         * Requesting a constant the codec does not list raises at configure
         * with no hint of what it does support, so the list is read first.
         */
        fun pickColorFormat(codec: MediaCodec, mime: String): Int {
            val caps = codec.codecInfo.getCapabilitiesForType(mime)
            val supported = caps.colorFormats.toSet()
            return when {
                MediaCodecInfo_ColorFormatYuv420Planar in supported ->
                    MediaCodecInfo_ColorFormatYuv420Planar
                MediaCodecInfo_ColorFormatNv12 in supported ->
                    MediaCodecInfo_ColorFormatNv12
                MediaCodecInfo_ColorFormatYuv420SemiPlanar in supported ->
                    MediaCodecInfo_ColorFormatYuv420SemiPlanar
                MediaCodecInfo_ColorFormatYuv420Flexible in supported ->
                    MediaCodecInfo_ColorFormatYuv420Flexible
                else -> supported.firstOrNull() ?: MediaCodecInfo_ColorFormatYuv420Flexible
            }
        }
    }
}
