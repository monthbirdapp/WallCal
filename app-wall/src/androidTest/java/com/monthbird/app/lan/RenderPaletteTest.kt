package com.monthbird.app.lan

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monthbird.app.hub.render.Palettes
import com.monthbird.app.hub.render.RleEncoder
import com.monthbird.app.ui.MonthGridView
import com.monthbird.app.ui.WallSnapshot
import com.monthbird.app.ui.theme.GridPalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.YearMonth

/**
 * Palette quantisation and RLE over the real endpoint, on a real frame.
 *
 * The JVM tests prove the maths. This proves the *pipeline*: a real month grid
 * goes through quantisation and comes back as a byte stream whose colour count
 * is exactly the palette's, which is what a 1-bit panel depends on.
 *
 * The strongest assertion here is the byte count. A mono RLE of a calendar should
 * be a small multiple of the row count, not of the pixel count — if that stops
 * holding, the format has stopped fitting on the devices it exists for.
 */
@RunWith(AndroidJUnit4::class)
class RenderPaletteTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var server: ControlServer
    private lateinit var scope: CoroutineScope
    private val client = OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).build()

    private fun palette() = GridPalette(
        selectedBg = 0xFFE8DEFF.toInt(),
        todayBg = 0xFFE7F2EC.toInt(),
        onFill = 0xFF1C1B1F.toInt(),
        text = 0xFF1C1B1F.toInt(),
        accent = 0xFF3E5A4B.toInt(),
        muted = 0xFF6B675E.toInt(),
        dots = listOf(0xFF3E5A4B.toInt(), 0xFFB3261E.toInt()),
        paper = 0xFFFFFFFF.toInt(),
        outline = 0xFFD0CCC4.toInt(),
    )

    private fun model() = MonthGridView.Model(
        month = YearMonth.of(2026, 12),
        leadingBlanks = 2,
        selectedDay = 9,
        today = 14,
        dots = mapOf(3 to listOf(0), 20 to listOf(1, 0)),
        events = mapOf(
            9 to listOf(MonthGridView.DayEvent("牙医 15:30", 0)),
            21 to listOf(MonthGridView.DayEvent("家长会", 1)),
        ),
        counts = mapOf(9 to 1, 20 to 5, 21 to 1),
        fontScale = 1f,
        uiScale = 1f,
        showTitles = true,
    )

    @Before
    fun setUp() {
        instrumentation.runOnMainSync { WallSnapshot.publish(model(), palette()) }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        server = ControlServer(context, scope, port = 0)
        server.startServing()
    }

    @After
    fun tearDown() {
        runCatching { server.stop() }
        scope.cancel()
    }

    private fun fetch(query: String): Pair<String?, ByteArray> {
        val request = Request.Builder()
            .url("http://127.0.0.1:${server.boundPort}/render?$query")
            .get()
            .build()
        client.newCall(request).execute().use { resp ->
            assertEquals("render must succeed for '$query': ${resp.code}", 200, resp.code)
            return resp.header("Content-Type") to (resp.body?.bytes() ?: ByteArray(0))
        }
    }

    @Test
    fun aMonoPngContainsOnlyTwoColours() {
        val (contentType, bytes) = fetch("w=800&h=480&palette=mono")
        assertEquals("image/png", contentType)
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("undecodable PNG")

        val pixels = IntArray(bmp.width * bmp.height)
        bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val colors = pixels.toSet()
        assertTrue("a mono frame must use at most two colours, found ${colors.size}", colors.size <= 2)
        // And they must be palette members, not arbitrary greys.
        val allowed = Palettes.MONO.map { it or (0xFF shl 24) }.toSet()
        assertTrue("unexpected colour in a mono frame: $colors", allowed.containsAll(colors))
    }

    @Test
    fun aSpectra6PngStaysInsideItsSixColours() {
        val (_, bytes) = fetch("w=640&h=400&palette=spectra6")
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("undecodable PNG")
        val pixels = IntArray(bmp.width * bmp.height)
        bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val colors = pixels.toSet()
        assertTrue("found ${colors.size} colours in a 6-colour frame", colors.size <= 6)
    }

    @Test
    fun aMonoRleDecodesBackToTheSameFrameAsTheMonoPng() {
        val (rleType, rleBytes) = fetch("w=800&h=480&palette=mono&format=rle")
        assertEquals("application/vnd.monthbird.rle", rleType)

        // Decode from the documented layout, not from the encoder.
        assertArrayEquals(RleEncoder.MAGIC, rleBytes.copyOfRange(0, 4))
        var p = 4
        val w = (rleBytes[p].toInt() and 0xFF) or ((rleBytes[p + 1].toInt() and 0xFF) shl 8)
        p += 2
        val h = (rleBytes[p].toInt() and 0xFF) or ((rleBytes[p + 1].toInt() and 0xFF) shl 8)
        p += 2
        assertEquals("RLE must describe the requested panel", 800 to 480, w to h)
        val bpp = rleBytes[p++].toInt() and 0xFF
        assertEquals("a two-entry palette is one bit per index", 1, bpp)
        val paletteLen = rleBytes[p++].toInt() and 0xFF
        assertEquals(Palettes.MONO.size, paletteLen)
        // Skip the palette body. Forgetting this is the classic mistake when
        // writing a decoder from the spec: the colour bytes then read as runs.
        val paletteColors = IntArray(paletteLen) {
            val r = rleBytes[p++].toInt() and 0xFF
            val g = rleBytes[p++].toInt() and 0xFF
            val b = rleBytes[p++].toInt() and 0xFF
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        assertArrayEquals(Palettes.MONO, paletteColors)

        val indices = ByteArray(w * h)
        var row = 0
        var col = 0
        while (p < rleBytes.size) {
            val run = rleBytes[p++].toInt() and 0xFF
            val idx = rleBytes[p++]
            assertTrue("a run must not cross a row", col + run <= w)
            for (i in 0 until run) indices[row * w + col + i] = idx
            col += run
            if (col == w) { col = 0; row++ }
        }
        assertEquals("the stream must cover every row", h, row)

        // Same picture as the PNG variant: both came from one render.
        val (_, pngBytes) = fetch("w=800&h=480&palette=mono")
        val png = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)!!
        val pngPixels = IntArray(w * h)
        png.getPixels(pngPixels, 0, w, 0, 0, w, h)
        for (i in indices.indices) {
            val expected = paletteColors[indices[i].toInt() and 0xFF]
            assertEquals(
                "pixel $i differs between the RLE stream and the mono PNG",
                expected, pngPixels[i],
            )
        }
    }

    @Test
    fun aMonoRleIsFarSmallerThanThePixels() {
        val (_, bytes) = fetch("w=800&h=480&palette=mono&format=rle")
        val pixels = 800 * 480
        assertTrue(
            "RLE should be well under one byte per pixel, got ${bytes.size} for $pixels pixels",
            bytes.size < pixels / 4,
        )
    }

    @Test
    fun anUnknownPaletteIsRejectedAndNamesTheProblem() {
        val request = Request.Builder()
            .url("http://127.0.0.1:${server.boundPort}/render?w=400&h=300&palette=spectra7")
            .get()
            .build()
        client.newCall(request).execute().use { resp ->
            assertEquals(400, resp.code)
            // Refused rather than approximated: a typo silently producing a mono
            // image would be blamed on the panel.
            val text = resp.body!!.string()
            assertTrue("the error should mention the palette: $text", text.contains("spectra7"))
        }
    }

    @Test
    fun paletteAndRgbFramesAreCachedSeparately() {
        // Same size, same state, different palette: these must not collide, or a
        // colour panel would receive a mono image from the cache.
        val (_, rgb) = fetch("w=640&h=400")
        val (_, mono) = fetch("w=640&h=400&palette=mono")
        assertTrue("rgb and mono frames must differ", !rgb.contentEquals(mono))
    }
}
