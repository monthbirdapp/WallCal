package com.monthbird.app.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Can this device *produce* the remote frames, not just display them?
 *
 * The receiving half was measured first and looked comfortable: 14 ms per
 * 800x480 JPEG at p95. That says nothing about the sending half, which has to
 * decode H.264 *and* compress the result, and does it on the same 1 GB panel
 * that will also be running the calendar. A stream whose sender cannot keep up
 * is half a feature, so this measures the real pipeline end to end:
 *
 * ```
 * MP4 -> MediaCodec -> NV21 -> YuvImage -> JPEG bytes
 * ```
 *
 * Three numbers per size:
 *
 *  - **frame ms p95** is the per-frame cost; 33.3 ms is the 30 fps bar.
 *  - **KB/frame** is what the link has to carry, at the quality the module
 *    would use.
 *  - **fps** is the rate the loop actually reaches, which is what the screensaver
 *    would get after everything else has taken its share.
 *
 * The clips are generated test footage (a slow zoom over a real photograph), not
 * synthetic gradients: the earlier round showed flat synthetic content
 * under-reports JPEG cost by three times, and the same trap applies to encode.
 */
@RunWith(AndroidJUnit4::class)
class FrameEncoderBenchTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun encodeRealClips() {
        val dir = instrumentation.targetContext.cacheDir
        for ((name, w, h) in listOf(
            Triple("gen800d.mp4", 800, 480),
            Triple("gen640d.mp4", 640, 360),
        )) {
            // Generated on the device rather than shipped: a committed MP4 is a
            // blob nobody reviews, and the encoder that makes it is the same
            // API this test is measuring.
            val file = TestClips.make(dir, name, w, h) ?: continue
            benchClip(file.absolutePath, "clip ${w}x$h")
        }
    }

    private fun benchClip(path: String, label: String) {
        val encoder = FrameEncoder(path, quality = 60)
        assertTrue("$label: could not open", encoder.open())
        val times = ArrayList<Long>(200)
        val sizes = ArrayList<Int>(200)
        val start = System.nanoTime()
        var frames = 0
        try {
            // 120 frames is four seconds at 30 fps: long enough to include the
            // decoder's startup burst and its steady state, short enough that a
            // failure is quick.
            while (frames < 120) {
                val t0 = System.nanoTime()
                val jpeg = encoder.next() ?: break
                times.add((System.nanoTime() - t0) / 1_000_000)
                sizes.add(jpeg.size)
                frames++
            }
        } finally {
            encoder.close()
        }
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        if (times.isEmpty()) return
        val p50 = pct(times, 0.5)
        val p95 = pct(times, 0.95)
        val avgKb = sizes.sum() / sizes.size / 1024.0
        val fps = if (elapsedMs > 0) frames * 1000.0 / elapsedMs else 0.0
        val line = "MBEncodeBench | $label | ${"%.1f".format(avgKb)} KB/frame | " +
            "frame p50 ${p50}ms p95 ${p95}ms | ${"%.1f".format(fps)} fps " +
            "($frames frames in ${elapsedMs}ms) | " +
            "link @30fps ${"%.1f".format(avgKb * 30 * 8 / 1024)} Mbit/s"
        android.util.Log.i(TAG, line)
        println(line)
    }

    /**
     * Decoding the *first* frame is the cost the screensaver pays when it cuts
     * to a clip; a cold decoder that takes 400 ms means a visible gap.
     */
    @Test
    fun coldStartCost() {
        val dir = instrumentation.targetContext.cacheDir
        val file = TestClips.make(dir, "gen800d.mp4", 800, 480) ?: return
        val t0 = System.nanoTime()
        val encoder = FrameEncoder(file.absolutePath, quality = 60)
        val opened = encoder.open()
        val first = if (opened) encoder.next() else null
        val ms = (System.nanoTime() - t0) / 1_000_000
        encoder.close()
        val line = "MBEncodeBench | cold start (open + first frame) ${ms}ms, " +
            "first frame ${first?.size?.div(1024) ?: 0} KB"
        android.util.Log.i(TAG, line)
        println(line)
    }

    /**
     * A fast pipeline that produces garbage is worse than a slow one.
     *
     * The MT8167S advertises a private colour format (`0x7f000001`) alongside
     * YV12, and a naive "first supported" pick lands on the private one and
     * yields a frame that decodes, is the right size, and is visually wrong.
     * Size checks cannot catch that, so this asserts on the *content*: a moving
     * clip must produce frames whose pixels actually vary, and whose luma is not
     * the flat green of a chroma/luma mix-up.
     */
    @Test
    fun framesHaveRealContent() {
        val dir = instrumentation.targetContext.cacheDir
        val file = TestClips.make(dir, "gen800d.mp4", 800, 480) ?: return
        val encoder = FrameEncoder(file.absolutePath, quality = 60)
        if (!encoder.open()) return
        val jpegs = ArrayList<ByteArray>()
        try {
            repeat(8) { encoder.next()?.let { jpegs.add(it) } }
        } finally {
            encoder.close()
        }
        assertTrue("no frames produced", jpegs.isNotEmpty())

        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val first = BitmapFactory.decodeByteArray(jpegs[0], 0, jpegs[0].size, opts)
        assertTrue("first frame does not decode as JPEG", first != null)
        val bmp = first!!
        assertTrue("frame size ${bmp.width}x${bmp.height} is not 800x480", bmp.width == 800 && bmp.height == 480)

        // Content check: sample a grid and require real variation. A luma/chroma
        // mix-up produces a mostly one-hue image, and a wrong stride produces
        // clean diagonal bands — both have almost no independent colour spread.
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        val rVals = pixels.map { (it shr 16) and 0xFF }
        val gVals = pixels.map { (it shr 8) and 0xFF }
        val bVals = pixels.map { it and 0xFF }
        val luma = pixels.map { ((it shr 16 and 0xFF) * 299 + (it shr 8 and 0xFF) * 587 + (it and 0xFF) * 114) / 1000 }
        val lumaMean = luma.average()
        val lumaVar = luma.map { (it - lumaMean) * (it - lumaMean) }.average()
        val rMean = rVals.average()
        val gMean = gVals.average()
        val bMean = bVals.average()

        // Coloured photo content: the three channels must differ meaningfully.
        val channelSpread = maxOf(rMean, gMean, bMean) - minOf(rMean, gMean, bMean)
        assertTrue(
            "channels are nearly identical (r=$rMean g=$gMean b=$bMean): chroma is missing",
            channelSpread > 3.0,
        )
        assertTrue(
            "luma variance ${"%.1f".format(lumaVar)} is too low for a photograph: frame is flat",
            lumaVar > 200.0,
        )

        // And a later frame must differ from the first: a cached/duplicated
        // buffer would still pass every check above.
        if (jpegs.size > 3) {
            val later = BitmapFactory.decodeByteArray(jpegs[3], 0, jpegs[3].size, opts)
            if (later != null) {
                val laterPixels = IntArray(w * h)
                later.getPixels(laterPixels, 0, w, 0, 0, w, h)
                val diff = pixels.indices.count { kotlin.math.abs(pixels[it] - laterPixels[it]) > 8 }
                assertTrue(
                    "frame 4 is identical to frame 1: the decoder is not advancing",
                    diff > w * h / 100,
                )
            }
        }

        val line = "MBEncodeBench | content check OK | r/g/b means " +
            "${rMean.toInt()}/${gMean.toInt()}/${bMean.toInt()} | luma var ${"%.0f".format(lumaVar)}"
        android.util.Log.i(TAG, line)
        println(line)
    }

    private fun pct(values: List<Long>, p: Double): Long {
        val sorted = values.sorted()
        if (sorted.isEmpty()) return 0
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)
        return sorted[idx]
    }

    private companion object {
        const val TAG = "MBEncodeBench"
    }
}
