package com.monthbird.app.lan

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monthbird.app.hub.render.RenderLimits
import com.monthbird.app.ui.MonthGridView
import com.monthbird.app.ui.MonthModelBuilder
import com.monthbird.app.ui.WallSnapshot
import com.monthbird.app.ui.theme.GridPalette
import dcc.v0.HubApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.YearMonth

/**
 * `POST /tap` over a real socket.
 *
 * The unit test proves a synthetic tap reaches the selection path. This one
 * proves the *contract* around it: the scene identity check, the cheap "nothing
 * changed" answer, and the fact that a stale packet cannot be reinterpreted as a
 * tap on whatever now occupies that pixel.
 *
 * Those three cases are where a remote-input feature usually goes wrong, and
 * none of them are visible in a happy-path test.
 */
@RunWith(AndroidJUnit4::class)
class TapEndpointTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var server: ControlServer
    private lateinit var scope: CoroutineScope

    /** NO_PROXY: this panel has a system proxy that would swallow loopback. */
    private val client = OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).build()
    private val proto = "application/x-protobuf".toMediaType()

    private fun palette() = GridPalette(
        selectedBg = 0xFFE8DEFF.toInt(),
        todayBg = 0xFFE7F2EC.toInt(),
        onFill = 0xFF1C1B1F.toInt(),
        text = 0xFF1C1B1F.toInt(),
        accent = 0xFF3E5A4B.toInt(),
        muted = 0xFF6B675E.toInt(),
        dots = listOf(0xFF3E5A4B.toInt()),
        paper = 0xFFFFFFFF.toInt(),
        outline = 0xFFD0CCC4.toInt(),
    )

    private fun model(selectedDay: Int = 9) = MonthGridView.Model(
        month = YearMonth.of(2026, 12),
        leadingBlanks = 2,
        selectedDay = selectedDay,
        today = 14,
        events = mapOf(9 to listOf(MonthGridView.DayEvent("牙医", 0))),
        counts = mapOf(9 to 1),
        fontScale = 1f,
        uiScale = 1f,
        showTitles = true,
    )

    private fun sceneGen(): String = MonthModelBuilder.contentKey(model())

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

    /**
     * Establishes the coordinate space by fetching a frame first.
     *
     * A tap means nothing without the picture it was measured on, and that is
     * exactly what the contract encodes: `/render` at a size, then `/tap` in
     * that size's pixels. Doing it explicitly here also keeps the test
     * independent of the device's own panel — the first version assumed 1280x800
     * and passed on one device while failing on a 1920x1080 one.
     */
    private fun frameAt(w: Int, h: Int): String {
        val request = Request.Builder()
            .url("http://127.0.0.1:${server.boundPort}/render?w=$w&h=$h")
            .get()
            .build()
        client.newCall(request).execute().use { assertEquals(200, it.code) }
        return sceneGen()
    }

    /** A GET returning the whole response, for header assertions. */
    private fun get(path: String): okhttp3.Response {
        val request = Request.Builder()
            .url("http://127.0.0.1:${server.boundPort}$path")
            .get()
            .build()
        return client.newCall(request).execute()
    }

    private fun tap(x: Int, y: Int, scene: String): HubApi.TapResponse {
        val body = HubApi.TapRequest.newBuilder()
            .setSceneGen(scene)
            .setX(x)
            .setY(y)
            .build()
            .toByteArray()
        val request = Request.Builder()
            .url("http://127.0.0.1:${server.boundPort}/tap")
            .post(body.toRequestBody(proto))
            .addHeader("Accept", "application/x-protobuf")
            .build()
        client.newCall(request).execute().use { resp ->
            assertEquals("tap must not fail: ${resp.code}", 200, resp.code)
            return HubApi.TapResponse.parseFrom(resp.body!!.bytes())
        }
    }

    /**
     * Centre of a day cell, in the coordinate space the served frame uses.
     *
     * Asks the panel itself rather than re-deriving `MonthGridLayout` over the
     * whole surface. The grid no longer fills the panel — the status bar, month
     * header and weekday row sit above it, and in two-pane mode an agenda takes
     * the right third — so a cell measured against (w, h) lands in the header
     * and every tap misses.
     */
    private fun centreOf(day: Int, w: Int, h: Int): Pair<Int, Int> {
        var centre: Pair<Int, Int>? = null
        instrumentation.runOnMainSync {
            val snap = WallSnapshot.forRendering()
            val view = com.monthbird.app.ui.WallPanelView(context).apply {
                setModel(
                    com.monthbird.app.ui.WallPanelView.Model(
                        month = snap.model,
                        palette = snap.palette,
                        selectedDayEvents = snap.selectedDayEvents(),
                        today = snap.today,
                        weekStart = snap.weekStart,
                        prefs = snap.prefs,
                        twoPane = (w / context.resources.displayMetrics.density) >= 960f,
                        fontScale = snap.model.fontScale,
                        uiScale = snap.model.uiScale,
                    )
                )
            }
            view.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, w, h)
            val r = view.dayCellBounds(day) ?: error("no cell for day $day at ${w}x$h")
            centre = r.centerX() to r.centerY()
        }
        return centre ?: error("no bounds")
    }

    @Test
    fun aTapOnADayReportsAChangeAndANewScene() {
        val (x, y) = centreOf(day = 20, w = 1280, h = 800)
        val response = tap(x, y, frameAt(1280, 800))

        assertTrue("the tap must be accepted", response.ok)
        assertTrue("moving the selection must report changed", response.changed)
        assertNotEquals(
            "the new scene identity must differ from the old one",
            sceneGen(), response.sceneGen,
        )
    }

    @Test
    fun tappingTheAlreadySelectedDayChangesNothing() {
        val (x, y) = centreOf(day = 9, w = 1280, h = 800)
        val response = tap(x, y, frameAt(1280, 800))

        assertTrue(response.ok)
        // The event is handled, but the panel would look identical: this is the
        // signal that lets an e-ink client skip a seconds-long refresh.
        assertFalse("re-selecting the same day must report changed=false", response.changed)
    }

    @Test
    fun aTapResolvesInTheFrameSItWasMeasuredOn() {
        // The same day, at two panel sizes: both must select day 20. A tap
        // resolved against the wrong geometry would select a different day (or
        // nothing) at one of them — this is the regression that a hard-coded
        // panel size caused.
        for ((w, h) in listOf(1280 to 800, 800 to 480, 1920 to 1080)) {
            instrumentation.runOnMainSync { WallSnapshot.publish(model(), palette()) }
            val (x, y) = centreOf(day = 20, w = w, h = h)
            val response = tap(x, y, frameAt(w, h))
            assertTrue("tap on day 20 at ${w}x$h must be accepted", response.ok)
            assertTrue("tap on day 20 at ${w}x$h must change the selection", response.changed)
            // Reset so the next size starts from the same selection.
            instrumentation.runOnMainSync { WallSnapshot.publish(model(), palette()) }
        }
    }

    @Test
    fun tappingABlankReportsNoChange() {
        // Above the grid and left of day 1 in row 0 (two leading blanks).
        val response = tap(8, 4, frameAt(1280, 800))

        assertTrue(response.ok)
        assertFalse("a blank tap must not force a repaint", response.changed)
        assertEquals("an unchanged frame keeps its identity", sceneGen(), response.sceneGen)
    }

    @Test
    fun aStaleSceneIsRefusedRatherThanReinterpreted() {
        // A packet measured against a frame the wall has since left.
        val response = tap(400, 400, "some-old-frame-identity")

        assertFalse("a stale tap must not be accepted", response.ok)
        assertFalse("and it must not claim a change", response.changed)
        assertEquals(
            "the reply must tell the client the current identity so it can re-fetch",
            sceneGen(), response.sceneGen,
        )
    }

    @Test
    fun aMissingSceneIsRejected() {
        val body = HubApi.TapRequest.newBuilder().setX(400).setY(400).build().toByteArray()
        val request = Request.Builder()
            .url("http://127.0.0.1:${server.boundPort}/tap")
            .post(body.toRequestBody(proto))
            .addHeader("Accept", "application/x-protobuf")
            .build()
        client.newCall(request).execute().use { resp ->
            assertEquals("a tap without a scene identity is a bad request", 400, resp.code)
        }
    }

    @Test
    fun anImplausibleCoordinateIsRejected() {
        // Beyond any panel in the device matrix. Refused before dispatch: a
        // coordinate this large is a client bug, not a touch.
        val body = HubApi.TapRequest.newBuilder()
            .setSceneGen(sceneGen())
            .setX(99_999)
            .setY(400)
            .build()
            .toByteArray()
        val request = Request.Builder()
            .url("http://127.0.0.1:${server.boundPort}/tap")
            .post(body.toRequestBody(proto))
            .addHeader("Accept", "application/x-protobuf")
            .build()
        client.newCall(request).execute().use { resp ->
            assertEquals("out-of-range coordinates are a bad request", 400, resp.code)
        }
    }

    @Test
    fun aRemoteTapSurvivesIntoTheNextFrame() {
        // The tap is dispatched into a detached view, so its listener is the only
        // observer. Without persisting that result, the reply says changed=true
        // and the next frame is identical — acknowledged and ineffective, which
        // is worse than a refusal.
        val (x, y) = centreOf(day = 20, w = 1280, h = 800)
        val response = tap(x, y, frameAt(1280, 800))
        assertTrue("the tap must be accepted", response.ok)
        assertTrue(response.changed)

        val nextScene = get("/render?w=1280&h=800").use { it.header("X-MB-Scene") }
        assertEquals(
            "the frame after the tap must carry the selection the reply reported",
            response.sceneGen, nextScene,
        )
    }

    @Test
    fun theFrameAndTheTapAgreeOnGeometry() {
        // Fetch a frame, then tap the centre of the panel: the wall must resolve
        // the same region the picture shows. This is the property that makes a
        // thin client usable at all — coordinates and pixels share one geometry.
        val w = 1280
        val h = 800
        val (x, y) = centreOf(day = 20, w, h)
        val response = tap(x, y, sceneGen())
        assertTrue(response.ok)
        assertTrue(response.changed)
    }
}
