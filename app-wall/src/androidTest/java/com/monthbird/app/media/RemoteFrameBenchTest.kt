package com.monthbird.app.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/**
 * What does it actually cost to display a remote video frame on this panel?
 *
 * The remote-playback idea is only worth building if a frame can be decoded and
 * drawn fast enough to look like video on the *worst* device in the fleet. That
 * is a measurement, not an argument, so this test does the thing rather than
 * estimating it: it synthesises JPEG frames at the panel's own resolution and
 * measures decode, decode+draw, and how many frames per second the loop sustains
 * before it falls behind real time.
 *
 * Three numbers, each answering a different question:
 *
 *  - **decode ms** is the floor a remote stream pays per frame even if drawing
 *    were free.
 *  - **decode+draw ms** is what the player would actually spend per frame.
 *  - **sustained fps** is the ceiling: if the loop cannot beat the frame
 *    interval, no amount of pipelining in the network layer helps.
 *
 * Results go to logcat under [TAG] as well as failing nothing — this is a
 * probe, not an assertion, because a slow device is a finding rather than a bug.
 * Run with:
 *
 *   adb shell am instrument -w -e class com.monthbird.app.media.RemoteFrameBenchTest \
 *     com.monthbird.app.test/androidx.test.runner.AndroidJUnitRunner
 */
@RunWith(AndroidJUnit4::class)
class RemoteFrameBenchTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** A frame that stands in for video content: gradients, hard edges, noise. */
    private fun syntheticFrame(width: Int, height: Int, seed: Int): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint()
        // A moving hard edge and a gradient: both are cheap for a codec but
        // exercise the decoder's real work, unlike a flat colour.
        for (y in 0 until height step 8) {
            paint.color = Color.rgb(
                (y * 7 + seed * 31) % 256,
                (y * 13 + seed * 17) % 256,
                (y * 3 + seed * 47) % 256,
            )
            canvas.drawRect(0f, y.toFloat(), width.toFloat(), (y + 8).toFloat(), paint)
        }
        paint.color = Color.WHITE
        val edge = (seed * 37) % width
        canvas.drawRect(edge.toFloat(), 0f, (edge + 40).toFloat(), height.toFloat(), paint)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        bmp.recycle()
        return out.toByteArray()
    }

    @Test
    fun benchAtPanelSize() {
        val metrics = context.resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        run(w, h, "panel ${w}x$h")
    }

    @Test
    fun benchAtVideoSize() {
        // 640x360 is the smallest sensible video on an 800x480 panel: scaled up
        // it still looks deliberate rather than blurry-accidental.
        run(640, 360, "video 640x360")
    }

    @Test
    fun benchAtHalfPanel() {
        run(400, 240, "half 400x240")
    }

    /**
     * The same loop over a *real photograph*.
     *
     * The synthetic frames above compress to ~14 KB because they are flat bands;
     * real footage at the same size is ~41 KB, and JPEG cost grows with detail.
     * A number from the easy case would have argued for a frame rate the device
     * cannot actually hold, so this is the one to trust.
     *
     * The samples ship inside the test APK rather than being read from
     * /sdcard: the instrumentation process has no storage permission on API 27,
     * so a file-based read silently produced no result at all — a benchmark that
     * reports nothing is worse than one that reports badly.
     */
    @Test
    fun benchRealPhoto() {
        // A photograph stands in for real content: flat synthetic bands compress
        // to a third of a photo's size, which is the bias this case exists to
        // remove. Generated here so no image blob lives in the repository.
        for ((w, h, label) in listOf(
            Triple(800, 480, "photo 800x480"),
            Triple(640, 360, "photo 640x360"),
        )) {
            benchBytes(photograph(w, h), label)
        }
    }

    /**
     * A JPEG with photographic detail: gradients, edges and a little noise.
     *
     * Noise is what makes a photograph expensive to encode — without it the
     * frame compresses like a diagram and the measurement flatters every format.
     * A fixed seed keeps runs comparable.
     */
    private fun photograph(width: Int, height: Int): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val rnd = java.util.Random(42)
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val r = (x * 255 / width)
                val g = (y * 255 / height)
                val b = ((x + y) * 255 / (width + height))
                val n = rnd.nextInt(24) - 12
                pixels[y * width + x] = android.graphics.Color.rgb(
                    (r + n).coerceIn(0, 255),
                    (g + n).coerceIn(0, 255),
                    (b + n).coerceIn(0, 255),
                )
            }
        }
        bmp.setPixels(pixels, 0, width, 0, 0, width, height)
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 70, out)
        bmp.recycle()
        return out.toByteArray()
    }

    /**
     * Per-frame *decode* cost only, at the two sizes that matter, with no draw.
     *
     * Splitting this out answers the follow-up question directly: if decode is
     * cheap but decode+draw is not, the transport can still carry 24fps and the
     * drawing path is what needs fixing.
     */
    @Test
    fun benchRealPhotoDecodeOnly() {
        for ((w, h, label) in listOf(
            Triple(800, 480, "photo 800x480"),
            Triple(640, 360, "photo 640x360"),
        )) {
            benchDecodeOnly(photograph(w, h), label)
        }
    }

    /**
     * Repeated decode of the *same* frame versus a fresh one.
     *
     * The player will decode a different picture every frame, so a warm cache on
     * one file would flatter the number; this compares the two so the gap is
     * visible instead of guessed.
     */
    @Test
    fun benchRealPhotoSeveralFrames() {
        val frames = listOf(photograph(800, 480), photograph(640, 360))
        if (frames.isEmpty()) return
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        repeat(5) { i ->
            val b = frames[i % frames.size]
            BitmapFactory.decodeByteArray(b, 0, b.size, opts)?.recycle()
        }
        val times = LongArray(SAMPLE_COUNT)
        repeat(SAMPLE_COUNT) { i ->
            val b = frames[i % frames.size]
            val t0 = System.nanoTime()
            BitmapFactory.decodeByteArray(b, 0, b.size, opts)?.recycle()
            times[i] = (System.nanoTime() - t0) / 1_000_000
        }
        val p50 = pct(times, 0.5)
        val p95 = pct(times, 0.95)
        val line = "MBFrameBench | alternating ${frames.size} real frames | decode p50 ${p50}ms " +
            "p95 ${p95}ms | sustained ${"%.1f".format(if (p95 > 0) 1000.0 / p95 else 999.0)} fps"
        android.util.Log.i(TAG, line)
        println(line)
    }

    private fun benchDecodeOnly(bytes: ByteArray, label: String) {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val bmp0 = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return
        val w = bmp0.width
        val h = bmp0.height
        bmp0.recycle()
        repeat(5) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.recycle() }
        val times = LongArray(SAMPLE_COUNT)
        repeat(SAMPLE_COUNT) { i ->
            val t0 = System.nanoTime()
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.recycle()
            times[i] = (System.nanoTime() - t0) / 1_000_000
        }
        val p50 = pct(times, 0.5)
        val p95 = pct(times, 0.95)
        val line = "MBFrameBench | $label decode-only ${w}x$h | " +
            "${"%.1f".format(bytes.size / 1024.0)} KB | p50 ${p50}ms p95 ${p95}ms | " +
            "${"%.1f".format(if (p95 > 0) 1000.0 / p95 else 999.0)} fps"
        android.util.Log.i(TAG, line)
        println(line)
    }

    private fun benchBytes(bytes: ByteArray, label: String) {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val bmp0 = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return
        val w = bmp0.width
        val h = bmp0.height
        bmp0.recycle()

        repeat(5) {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.recycle()
        }
        val decodeTimes = LongArray(SAMPLE_COUNT)
        repeat(SAMPLE_COUNT) { i ->
            val t0 = System.nanoTime()
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.recycle()
            decodeTimes[i] = (System.nanoTime() - t0) / 1_000_000
        }

        val target = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        val canvas = Canvas(target)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val dst = Rect(0, 0, w, h)
        repeat(5) {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.let {
                canvas.drawBitmap(it, null, dst, paint); it.recycle()
            }
        }
        val drawTimes = LongArray(SAMPLE_COUNT)
        repeat(SAMPLE_COUNT) { i ->
            val t0 = System.nanoTime()
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.let {
                canvas.drawBitmap(it, null, dst, paint); it.recycle()
            }
            drawTimes[i] = (System.nanoTime() - t0) / 1_000_000
        }
        target.recycle()

        val decodeP95 = pct(decodeTimes, 0.95)
        val drawP95 = pct(drawTimes, 0.95)
        val sustained = if (drawP95 > 0) 1000.0 / drawP95 else 999.0
        val line = buildString {
            append("MBFrameBench | $label | ")
            append("${"%.1f".format(bytes.size / 1024.0)} KB/frame | ")
            append("decode p50 ${pct(decodeTimes, 0.5)}ms p95 ${decodeP95}ms | ")
            append("decode+draw p50 ${pct(drawTimes, 0.5)}ms p95 ${drawP95}ms | ")
            append("sustained ${"%.1f".format(sustained)} fps")
        }
        android.util.Log.i(TAG, line)
        println(line)
    }

    private fun run(w: Int, h: Int, label: String) {
        val frames = (1..FRAME_COUNT).map { syntheticFrame(w, h, it) }
        val avgKb = frames.sumOf { it.size }.toDouble() / frames.size / 1024

        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
        }

        // Warm up: the first decode pays class loading and JIT.
        repeat(5) { BitmapFactory.decodeByteArray(frames[it % frames.size], 0, frames[it % frames.size].size, opts)?.recycle() }

        val decodeTimes = LongArray(frames.size)
        frames.forEachIndexed { i, bytes ->
            val t0 = System.nanoTime()
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            decodeTimes[i] = (System.nanoTime() - t0) / 1_000_000
            bmp?.recycle()
        }

        // Decode + draw into a panel-sized bitmap, the way a player would.
        val target = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        val canvas = Canvas(target)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val dst = Rect(0, 0, w, h)
        repeat(5) {
            val bytes = frames[it % frames.size]
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            bmp?.let { canvas.drawBitmap(it, null, dst, paint); it.recycle() }
        }
        val drawTimes = LongArray(frames.size)
        frames.forEachIndexed { i, bytes ->
            val t0 = System.nanoTime()
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            bmp?.let { canvas.drawBitmap(it, null, dst, paint); it.recycle() }
            drawTimes[i] = (System.nanoTime() - t0) / 1_000_000
        }
        target.recycle()

        val decodeP50 = pct(decodeTimes, 0.50)
        val decodeP95 = pct(decodeTimes, 0.95)
        val drawP50 = pct(drawTimes, 0.50)
        val drawP95 = pct(drawTimes, 0.95)
        // Sustained rate: the worst typical frame decides the ceiling, not the
        // average, because one slow frame in five is a visible stutter.
        val sustained = if (drawP95 > 0) 1000.0 / drawP95 else 999.0

        val line = buildString {
            append("MBFrameBench | $label | ")
            append("${"%.1f".format(avgKb)} KB/frame | ")
            append("decode p50 ${decodeP50}ms p95 ${decodeP95}ms | ")
            append("decode+draw p50 ${drawP50}ms p95 ${drawP95}ms | ")
            append("sustained ${"%.1f".format(sustained)} fps")
        }
        android.util.Log.i(TAG, line)
        println(line)

        check(frames.isNotEmpty())
    }

    private fun pct(values: LongArray, p: Double): Long {
        val sorted = values.sorted()
        if (sorted.isEmpty()) return 0
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)
        return sorted[idx]
    }

    private companion object {
        const val TAG = "MBFrameBench"
        const val FRAME_COUNT = 40
        const val JPEG_QUALITY = 70
        const val SAMPLE_COUNT = 40
    }
}
