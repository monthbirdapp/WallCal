package com.monthbird.app.hub.host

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

    private fun get(path: String): Pair<Int, JSONObject> {
        val conn = URL("http://127.0.0.1:${hub.boundPort}$path").openConnection()
            as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        val code = conn.responseCode
        val text = (if (code < 400) conn.inputStream else conn.errorStream)
            ?.readBytes()?.toString(Charsets.UTF_8).orEmpty()
        return code to JSONObject(text.ifBlank { "{}" })
    }

    @Test
    fun servesStatusWithoutPairing() {
        val (code, body) = get("/status")
        assertEquals(200, code)
        assertTrue(body.has("unit_id") || body.has("revision") || body.has("role"),
            "status carries the same fields the app does: $body")
    }

    @Test
    fun servesOccurrencePageForAMonth() {
        val (code, body) = get("/occurrences?from=2026-12-01&to=2026-12-31")
        assertEquals(200, code, "occurrence page answered: $body")
        // An empty hub is at revision 0, and proto3 omits zero-valued scalars,
        // so `revision` is absent exactly until the first write. What must be
        // present is the window the page was built for.
        assertTrue(body.has("from") && body.has("to"), "page states its window: $body")
        // CalendarDate is an object in the standard JSON mapping, not a string.
        assertEquals(2026, body.getJSONObject("from").getInt("year"))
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
