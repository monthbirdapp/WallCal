package com.monthbird.app.lan

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monthbird.app.ui.MonthGridView
import com.monthbird.app.ui.WallPanelView
import com.monthbird.app.ui.OffscreenRender
import com.monthbird.app.ui.WallSnapshot
import com.monthbird.app.ui.theme.GridPalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.YearMonth

/**
 * `GET /render` over a real socket, against the real renderer.
 *
 * The unit test in `OffscreenRenderTest` proves the pixels are the wall's. This
 * one proves the *endpoint* delivers them: a real `ControlServer` on a real
 * port, a real HTTP client, PNG bytes on the wire, and a decode that matches the
 * frame the renderer produced directly.
 *
 * It deliberately runs unpaired. With no controller paired the hub is in
 * bootstrap mode, so `/render` is reachable without a signature — which is
 * exactly the situation of a factory-fresh wall and the only one in which a
 * headless test can exercise the route without a pairing handshake. The auth
 * rule itself is covered by `PairingAuthTest`; what is unverified here is only
 * "does a paired caller also get a frame", which is the same code path plus the
 * gate every other route already passes.
 */
@RunWith(AndroidJUnit4::class)
class RenderEndpointTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var server: ControlServer
    private lateinit var scope: CoroutineScope

    /**
     * `NO_PROXY` is not optional. A device configured with a system proxy (this
     * reference panel has `127.0.0.1:7890` from years of debugging tooling)
     * routes even a loopback request through it, and the failure reads
     * "Failed to connect to 127.0.0.1:7890" — a proxy problem disguised as a
     * connection problem. A LAN protocol must never consult the proxy settings
     * of an unrelated tool.
     */
    private val client = OkHttpClient.Builder()
        .proxy(java.net.Proxy.NO_PROXY)
        .build()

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
        dots = mapOf(3 to listOf(0), 7 to listOf(1)),
        events = mapOf(9 to listOf(MonthGridView.DayEvent("牙医", 0))),
        counts = mapOf(9 to 1),
        fontScale = 1f,
        uiScale = 1f,
        showTitles = true,
    )

    @Before
    fun setUp() {
        // The renderer reads a snapshot published by the composition; with no
        // wall UI in this test, publish one directly.
        instrumentation.runOnMainSync {
            WallSnapshot.publish(model(), palette())
        }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        // Port 0 asks the OS for a free one: the wall may already be listening
        // on 8734 on a device that has been configured.
        server = ControlServer(context, scope, port = 0)
        server.startServing()
    }

    @After
    fun tearDown() {
        runCatching { server.stop() }
        scope.cancel()
    }

    private fun get(path: String): okhttp3.Response {
        val port = server.boundPort
        assertTrue("server must have bound a port", port > 0)
        val request = Request.Builder().url("http://127.0.0.1:$port$path").get().build()
        return client.newCall(request).execute()
    }

    @Test
    fun rendersPngAtTheRequestedSize() {
        get("/render?w=800&h=480").use { resp ->
            assertEquals(200, resp.code)
            assertEquals("image/png", resp.header("Content-Type"))
            val body = resp.body?.bytes() ?: error("empty body")
            assertTrue("expected a real image, got ${body.size} bytes", body.size > 2048)

            val bitmap = BitmapFactory.decodeByteArray(body, 0, body.size)
            assertTrue("PNG must decode", bitmap != null)
            assertEquals(800, bitmap!!.width)
            assertEquals(480, bitmap.height)
            // The grid paints no background, so the centre of the panel can
            // legitimately be transparent (a day number sits near the top of
            // its cell). Count what was actually painted rather than probing a
            // single point.
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val painted = pixels.count { android.graphics.Color.alpha(it) != 0 }
            assertTrue("the frame must contain painted pixels, got $painted", painted > 1000)
        }
    }

    @Test
    fun defaultsToTheHostPanelWhenSizeIsOmitted() {
        val metrics = context.resources.displayMetrics
        get("/render").use { resp ->
            assertEquals(200, resp.code)
            val bitmap = BitmapFactory.decodeByteArray(
                resp.body!!.bytes(), 0, resp.body!!.contentLength().toInt(),
            ) ?: return@use
            assertEquals(metrics.widthPixels, bitmap.width)
            assertEquals(metrics.heightPixels, bitmap.height)
        }
    }

    @Test
    fun aRepeatRequestIsServedFromCacheAndIsByteIdentical() {
        val first = get("/render?w=640&h=400").use { it.body!!.bytes() }
        val second = get("/render?w=640&h=400").use { it.body!!.bytes() }
        assertTrue("identical requests must return identical bytes", first.contentEquals(second))
    }

    @Test
    fun aDifferentSizeIsNotServedFromTheSameCacheEntry() {
        val small = get("/render?w=400&h=300").use { it.body!!.bytes() }
        val large = get("/render?w=900&h=600").use { it.body!!.bytes() }
        assertTrue("a cached 400x300 frame must not answer a 900x600 request", !small.contentEquals(large))
    }

    @Test
    fun anImpossibleSizeIsRejected() {
        get("/render?w=0&h=400").use { assertEquals(400, it.code) }
        get("/render?w=100000&h=400").use { assertEquals(400, it.code) }
    }

    @Test
    fun anUnknownFormatIsRejectedAndSaysWhatIsAvailable() {
        get("/render?w=400&h=300&format=tiff").use { resp ->
            assertEquals(400, resp.code)
            val text = resp.body!!.string()
            assertTrue("the error must list supported formats: $text", text.contains("png"))
        }
    }

    @Test
    fun everyFrameCarriesTheSceneIdentityATapMustQuote() {
        // A display-only client cannot derive this — it never sees the model —
        // so without the header a screen could show a frame and never act on it.
        get("/render?w=800&h=480").use { resp ->
            assertEquals(200, resp.code)
            val scene = resp.header("X-MB-Scene")
            assertTrue("every frame must publish its scene identity", !scene.isNullOrBlank())
            // The CORS exposure is what lets a browser read it at all.
            assertTrue(
                "a browser must be allowed to read the header: " +
                    resp.header("Access-Control-Expose-Headers"),
                resp.header("Access-Control-Expose-Headers")?.contains("X-MB-Scene") == true,
            )
        }
    }

    @Test
    fun theSceneIdentityDoesNotDependOnPanelSize() {
        // Two panels at different resolutions are looking at the same moment of
        // the same wall; a tap from either must be accepted, so the identity must
        // not fold in size, palette or format.
        val small = get("/render?w=400&h=300").use { it.header("X-MB-Scene") }
        val large = get("/render?w=900&h=600").use { it.header("X-MB-Scene") }
        val mono = get("/render?w=400&h=300&palette=mono").use { it.header("X-MB-Scene") }
        assertEquals("size must not change the scene identity", small, large)
        assertEquals("palette must not change the scene identity", small, mono)
    }

    @Test
    fun aPreflightIsAnsweredForCrossOriginClients() {
        // A browser cannot POST application/x-protobuf cross-origin without
        // asking first; refusing the preflight would make the real request
        // unreachable rather than merely unauthorised.
        val port = server.boundPort
        val request = Request.Builder()
            .url("http://127.0.0.1:$port/tap")
            .method("OPTIONS", null)
            .addHeader("Origin", "http://example.invalid")
            .addHeader("Access-Control-Request-Method", "POST")
            .addHeader("Access-Control-Request-Headers", "content-type")
            .build()
        client.newCall(request).execute().use { resp ->
            assertTrue("a preflight must succeed, got ${resp.code}", resp.code in 200..204)
            assertEquals("*", resp.header("Access-Control-Allow-Origin"))
            assertTrue(
                resp.header("Access-Control-Allow-Methods")?.contains("POST") == true,
            )
            assertTrue(
                resp.header("Access-Control-Allow-Headers")?.contains("Content-Type") == true,
            )
        }
    }

    @Test
    fun theFrameIsTheSamePixelsAsADirectOffscreenRender() {
        // The strongest claim: what came over HTTP equals what the View draws.
        val viaHttp = get("/render?w=1280&h=800").use { it.body!!.bytes() }
        val decoded = BitmapFactory.decodeByteArray(viaHttp, 0, viaHttp.size) ?: error("undecodable")

        var direct: android.graphics.Bitmap? = null
        instrumentation.runOnMainSync {
            // The same composite the route draws. Comparing against a bare
            // MonthGridView would pass while the served frame was missing the
            // status bar, the weekday row and the agenda — the exact gap this
            // test exists to catch.
            // Built from the same snapshot the route uses, not from the test's
            // own model(): the route's panel takes today/weekStart/prefs off
            // the published snapshot, so a hand-built one would differ in the
            // header (which prints today) and the comparison would fail for a
            // reason unrelated to pixels.
            val snap = com.monthbird.app.ui.WallSnapshot.forRendering()
            val view = WallPanelView(context).apply {
                setModel(
                    WallPanelView.Model(
                        month = snap.model,
                        palette = snap.palette,
                        selectedDayEvents = snap.selectedDayEvents(),
                        today = snap.today,
                        weekStart = snap.weekStart,
                        prefs = snap.prefs,
                        twoPane = (1280 / context.resources.displayMetrics.density) >= 960f,
                        fontScale = snap.model.fontScale,
                        uiScale = snap.model.uiScale,
                    )
                )
            }
            direct = OffscreenRender.toBitmap(view, 1280, 800)
        }
        val frame = direct ?: error("offscreen render produced nothing")

        assertEquals(frame.width, decoded.width)
        assertEquals(frame.height, decoded.height)
        val a = IntArray(frame.width * frame.height)
        val b = IntArray(decoded.width * decoded.height)
        frame.getPixels(a, 0, frame.width, 0, 0, frame.width, frame.height)
        decoded.getPixels(b, 0, decoded.width, 0, 0, decoded.width, decoded.height)
        assertTrue("HTTP frame must equal a direct offscreen render", a.contentEquals(b))
    }
}
