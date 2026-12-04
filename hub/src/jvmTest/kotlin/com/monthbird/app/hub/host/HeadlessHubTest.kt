package com.monthbird.app.hub.host

import dcc.v0.HubApi
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Proves a hub can serve the real protocol with no Android in the loop.
 *
 * The value here is not coverage of individual routes — those have their own
 * tests — but that the whole stack (JDK HTTP server, request handler, file
 * store) answers the same wire format a phone already speaks. If this passes,
 * moving the hub to a NAS is a deployment question, not a rewrite.
 */
class HeadlessHubTest {

    private lateinit var root: File
    private lateinit var hub: HeadlessHub

    @BeforeTest
    fun start() {
        root = File(System.getProperty("java.io.tmpdir"), "hub-http-${UUID.randomUUID()}")
        // Port 0: let the OS pick, so parallel test runs never collide.
        hub = HeadlessHub(root, port = 0).start()
    }

    @AfterTest
    fun stop() {
        hub.stop()
        root.deleteRecursively()
    }

    private fun get(path: String, accept: String? = null): Pair<Int, JSONObject> {
        val (code, bytes) = fetch(path, accept)
        val text = bytes.toString(Charsets.UTF_8)
        return code to JSONObject(text.ifBlank { "{}" })
    }

    private fun fetch(path: String, accept: String?): Pair<Int, ByteArray> {
        val conn = URL("http://127.0.0.1:${hub.boundPort}$path").openConnection()
            as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        if (accept != null) conn.setRequestProperty("Accept", accept)
        val code = conn.responseCode
        val bytes = (if (code < 400) conn.inputStream else conn.errorStream)
            ?.readBytes() ?: ByteArray(0)
        return code to bytes
    }

    @Test
    fun servesStatusWithoutPairing() {
        val (code, body) = get("/status")
        assertEquals(200, code)
        assertTrue(body.has("unit_id") || body.has("revision") || body.has("role"),
            "status carries the same fields the app does: $body")
    }

    @Test
    fun speaksTheSameSchemaToAProgrammaticClient() {
        // The point of a headless hub is that it is not a second protocol: a
        // phone's protobuf request must decode against the published contract.
        val (code, bytes) = fetch("/status", "application/x-protobuf")
        assertEquals(200, code)
        val status = HubApi.StatusSnapshot.parseFrom(bytes)
        assertEquals(1, status.protocolVersion)
        assertTrue(
            status.unitId.isNotBlank(),
            "a hub without Android still reports its unit: ${status.unitId}",
        )
    }

    @Test
    fun servesOccurrencePageForAMonth() {
        val (code, bytes) = fetch("/occurrences?from=2026-12-01&to=2026-12-31", "application/x-protobuf")
        assertEquals(200, code)
        val page = HubApi.OccurrencePage.parseFrom(bytes)
        assertEquals(2026, page.from.year)
        assertEquals(12, page.from.month)
        assertEquals(31, page.to.day)
    }

    @Test
    fun frameInsetsSurviveAProtocolWrite() {
        // The whole point of putting edge insets on the protocol: a controller
        // tunes them while someone watches the wall. This exercises the real
        // route, the real store and the real status response, so a wall that
        // reports one value and lays out with another cannot ship.
        val stored = kotlinx.coroutines.runBlocking { hub.store.edgeInsetsFlow.first() }
        assertTrue(stored.isEmpty(), "a fresh hub has no stored insets: $stored")

        val write = HubApi.SettingsWrite.newBuilder()
            .setDesired(
                HubApi.DesiredSettings.newBuilder().setDisplay(
                    HubApi.DesiredDisplay.newBuilder().setEdgeLeft(36)
                )
            )
            .build()
        val (code, _) = post("/settings", write.toByteArray())
        assertTrue(code < 400, "settings write rejected with $code")

        val after = kotlinx.coroutines.runBlocking { hub.store.edgeInsetsFlow.first() }
        // Only the left edge was sent; the other three keep the default, which
        // is zero since occlusion became a per-device setting rather than a
        // blanket 24 dp (see HubProtocol.DEFAULT_EDGE_INSETS).
        assertEquals(listOf(36, 0, 0, 0), after)

        val (_, statusBytes) = fetch("/status", "application/x-protobuf")
        val display = HubApi.StatusSnapshot.parseFrom(statusBytes).reported.display
        assertEquals(36, display.edgeLeft)
        assertEquals(0, display.edgeTop)
        assertEquals(0, display.edgeRight)
        assertEquals(0, display.edgeBottom)
    }

    @Test
    fun frameInsetsRejectAnAbsurdValue() {
        val write = HubApi.SettingsWrite.newBuilder()
            .setDesired(
                HubApi.DesiredSettings.newBuilder().setDisplay(
                    HubApi.DesiredDisplay.newBuilder().setEdgeBottom(400)
                )
            )
            .build()
        val (code, _) = post("/settings", write.toByteArray())
        assertEquals(400, code, "an inset larger than the panel is a typo")
    }

    private fun post(path: String, body: ByteArray): Pair<Int, ByteArray> {
        val conn = URL("http://127.0.0.1:${hub.boundPort}$path").openConnection()
            as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        conn.setRequestProperty("Content-Type", "application/x-protobuf")
        conn.setRequestProperty("Accept", "application/x-protobuf")
        conn.outputStream.use { it.write(body) }
        val code = conn.responseCode
        val bytes = (if (code < 400) conn.inputStream else conn.errorStream)
            ?.readBytes() ?: ByteArray(0)
        return code to bytes
    }

    @Test
    fun unknownRouteIsFourOhFour() {
        assertEquals(404, get("/nope").first)
    }

    @Test
    fun stateSurvivesARestart() {
        // Write through the store the way a route would, then reopen the port.
        kotlinx.coroutines.runBlocking { hub.store.setDeviceName("Hallway") }
        hub.stop()
        val reopened = HeadlessHub(root, port = 0).start()
        try {
            val name = kotlinx.coroutines.runBlocking { reopened.store.deviceName() }
            assertEquals("Hallway", name, "a hub is a machine that keeps its state")
        } finally {
            reopened.stop()
            // Leaves hub in a stopped state for AfterTest's stop().
            hub = reopened
        }
    }
}
