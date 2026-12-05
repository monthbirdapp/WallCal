package com.monthbird.app.media

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * The receiving half, against a real hub.
 *
 * The benchmark measured `BitmapFactory` decoding a JPEG that this test wrote;
 * this measures the whole other side — connect, parse multipart, decode, hand
 * back a bitmap — against the actual `GET /media/stream` on this device's own
 * hub. A frame-size assertion would not have caught a parser that drops the
 * first byte of every frame; a decoded bitmap with plausible content does.
 *
 * Requires the wall to be running in the wall role with at least one clip, which
 * is why it skips rather than fails when the stream is not there: a test that
 * fails on an unconfigured device teaches people to ignore it.
 */
@RunWith(AndroidJUnit4::class)
class MjpegStreamTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun clipsOnWall(): Int = runCatching {
        val conn = java.net.URL("http://127.0.0.1:8734/media/clips")
            .openConnection() as java.net.HttpURLConnection
        conn.connectTimeout = 3000
        conn.readTimeout = 3000
        val body = conn.inputStream.bufferedReader().readText()
        Regex("\"clips\":\\[(.*?)]").find(body)?.groupValues?.get(1)
            ?.split(',')?.count { it.isNotBlank() } ?: 0
    }.getOrDefault(0)

    @Test
    fun receivesAndDecodesRealFrames() {
        if (clipsOnWall() == 0) {
            println("MBStreamTest | skipped: no clips on this hub")
            return
        }
        val frames = AtomicInteger(0)
        val firstWidth = AtomicInteger(0)
        val firstHeight = AtomicInteger(0)
        val firstLumaVar = AtomicReference(0.0)
        val firstChannels = AtomicReference("")
        val error = AtomicReference("")
        val got3 = CountDownLatch(3)

        val stream = MjpegStream(
            url = "http://127.0.0.1:8734/media/stream?fps=10&max=20",
            baseUrl = "http://127.0.0.1:8734",
        )
        try {
            stream.start(
                onFrame = { frame ->
                    val n = frames.incrementAndGet()
                    if (n == 1) {
                        val bmp = frame.bitmap
                        firstWidth.set(bmp.width)
                        firstHeight.set(bmp.height)
                        val px = IntArray(bmp.width * bmp.height)
                        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                        val luma = px.map {
                            ((it shr 16 and 0xFF) * 299 + (it shr 8 and 0xFF) * 587 +
                                (it and 0xFF) * 114) / 1000
                        }
                        val mean = luma.average()
                        firstLumaVar.set(luma.map { (it - mean) * (it - mean) }.average())
                        firstChannels.set(
                            "${px.sumOf { it shr 16 and 0xFF } / px.size}/" +
                                "${px.sumOf { it shr 8 and 0xFF } / px.size}/" +
                                "${px.sumOf { it and 0xFF } / px.size}",
                        )
                    }
                    got3.countDown()
                },
                onError = { error.set(it) },
            )
            got3.await(20, TimeUnit.SECONDS)
        } finally {
            stream.close()
        }

        val line = "MBStreamTest | frames=${frames.get()} size=${firstWidth.get()}x${firstHeight.get()} " +
            "lumaVar=${"%.0f".format(firstLumaVar.get())} channels=${firstChannels.get()} err='${error.get()}'"
        android.util.Log.i("MBStreamTest", line)
        println(line)

        assertTrue("no frames arrived (error: ${error.get()})", frames.get() >= 3)
        assertTrue(
            "frame is empty: ${firstWidth.get()}x${firstHeight.get()}",
            firstWidth.get() > 0 && firstHeight.get() > 0,
        )
        // Content, not just shape: a parser that mis-aligns bytes by one
        // produces a frame of the right size with no detail at all.
        assertTrue(
            "frame looks flat (luma var ${firstLumaVar.get()})",
            firstLumaVar.get() > 200.0,
        )
    }
}
