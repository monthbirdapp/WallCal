package com.monthbird.app.hub

import com.monthbird.app.hub.host.HeadlessHub
import dcc.v0.HubApi
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `/screens` end to end, over a real socket.
 *
 * The rules are unit-tested in `ScreenPolicyTest`; this covers the part those
 * cannot: that the routes are actually wired into the router table, that the
 * protobuf round-trips, and that a second panel appearing in the list is what a
 * controller would really receive.
 *
 * Uses the headless host with no controller paired, which is bootstrap mode —
 * the same open-window the app has before its first phone pairs. That is not a
 * loophole: the routes' authorisation is tested separately, and this test is
 * about the data.
 */
class ScreenRoutesTest {

    private lateinit var hub: HeadlessHub
    private lateinit var dir: File

    @BeforeTest
    fun start() {
        dir = File(System.getProperty("java.io.tmpdir"), "screens-${UUID.randomUUID()}")
        hub = HeadlessHub(dir, 0).start()
    }

    @AfterTest
    fun stop() {
        hub.stop()
        dir.deleteRecursively()
    }

    @Test
    fun theHubAlwaysListsItsOwnScreenFirst() {
        val list = getScreens()
        assertTrue(list.ok)
        assertEquals(1, list.screensCount)
        val local = list.screensList[0]
        assertTrue(local.local)
        assertEquals("local", local.id)
        // Its own panel is always live: it is the hub.
        assertTrue(local.online)
    }

    @Test
    fun aPanelThatRegistersAppearsInTheList() {
        register("panel-a", "Hallway", "data")
        val list = getScreens()
        assertEquals(2, list.screensCount)
        val panel = list.screensList.first { it.id == "panel-a" }
        assertEquals("Hallway", panel.name)
        assertEquals("data", panel.tier)
        assertFalse(panel.local)
        // Late but inside the presence window: the hub has answered this panel.
        assertTrue(panel.online)
    }

    @Test
    fun registeringTwiceDoesNotCreateTwoScreens() {
        register("panel-a", "Hallway", "data")
        // A reconnect re-sends the same registration; a duplicate entry would be
        // a list the household cannot act on, because there is no way to tell
        // which "Hallway" is the real one.
        register("panel-a", "Hallway", "frame")
        val list = getScreens()
        assertEquals(2, list.screensCount)
        assertEquals("frame", list.screensList.first { it.id == "panel-a" }.tier)
    }

    @Test
    fun aScreenKeepsItsOwnDisplaySettings() {
        register("panel-a", "Hallway", "data")
        val reply = post(
            "/screens/settings",
            HubApi.ScreenSettingsWrite.newBuilder()
                .setScreenId("panel-a")
                .setDesired(
                    HubApi.DesiredSettings.newBuilder()
                        .setSkin("paper")
                        .setDisplay(
                            HubApi.DesiredDisplay.newBuilder().setFontScale("1.3")
                        )
                )
                .build()
                .toByteArray(),
            HubApi.ScreenResponse.parser(),
        )
        assertTrue(reply.ok)
        val overrides = reply.screen.overridesList.associate { it.id to it.value }
        assertEquals("paper", overrides["skin"])
        // font_scale is a display setting, so it is stored as this screen's own
        // rather than being refused as a hub fact.
        assertEquals("1.3", overrides["font_scale"])
    }

    @Test
    fun aSecondScreenIsUnaffectedByTheFirstOnesSettings() {
        register("panel-a", "Hallway", "data")
        register("panel-b", "Kitchen", "data")
        post(
            "/screens/settings",
            HubApi.ScreenSettingsWrite.newBuilder()
                .setScreenId("panel-a")
                .setDesired(
                    HubApi.DesiredSettings.newBuilder()
                        .setDisplay(HubApi.DesiredDisplay.newBuilder().setFontScale("1.3"))
                )
                .build()
                .toByteArray(),
            HubApi.ScreenResponse.parser(),
        )
        val list = getScreens()
        val a = list.screensList.first { it.id == "panel-a" }
        val b = list.screensList.first { it.id == "panel-b" }
        assertEquals("1.3", a.overridesList.first { it.id == "font_scale" }.value)
        // The whole point: the other panel inherited nothing from this change.
        assertTrue(b.overridesList.isEmpty())
    }

    @Test
    fun householdFactsAreRefusedPerScreenWithWhereToSendThem() {
        register("panel-a", "Hallway", "data")
        val error = postError(
            "/screens/settings",
            HubApi.ScreenSettingsWrite.newBuilder()
                .setScreenId("panel-a")
                .setDesired(
                    HubApi.DesiredSettings.newBuilder().setAssistantEndpoint("https://example.test")
                )
                .build()
                .toByteArray(),
        )
        assertTrue(error.contains("assistant_endpoint"))
        // The message has to name the route that does own it.
        assertTrue(error.contains("/settings"))
    }

    @Test
    fun clearingAnOverrideReturnsTheScreenToTheHub() {
        register("panel-a", "Hallway", "data")
        post(
            "/screens/settings",
            HubApi.ScreenSettingsWrite.newBuilder()
                .setScreenId("panel-a")
                .setDesired(HubApi.DesiredSettings.newBuilder().setSkin("mono"))
                .build()
                .toByteArray(),
            HubApi.ScreenResponse.parser(),
        )
        val cleared = post(
            "/screens/settings",
            HubApi.ScreenSettingsWrite.newBuilder()
                .setScreenId("panel-a")
                .addClear("skin")
                .build()
                .toByteArray(),
            HubApi.ScreenResponse.parser(),
        )
        assertTrue(cleared.screen.overridesList.isEmpty())
    }

    @Test
    fun theHubsOwnPanelIsNotEditableThroughTheScreenRoute() {
        val error = postError(
            "/screens/settings",
            HubApi.ScreenSettingsWrite.newBuilder()
                .setScreenId("local")
                .setDesired(HubApi.DesiredSettings.newBuilder().setSkin("mono"))
                .build()
                .toByteArray(),
        )
        assertTrue(error.contains("/settings"))
    }

    @Test
    fun aForgottenScreenDisappearsAndTheLocalPanelCannotBeForgotten() {
        register("panel-a", "Hallway", "data")
        val acked = post(
            "/screens/remove",
            HubApi.ScreenIdRequest.newBuilder().setId("panel-a").build().toByteArray(),
            HubApi.AckResponse.parser(),
        )
        assertTrue(acked.ok)
        assertEquals(1, getScreens().screensCount)

        val error = postError(
            "/screens/remove",
            HubApi.ScreenIdRequest.newBuilder().setId("local").build().toByteArray(),
        )
        assertTrue(error.contains("local"))
    }

    @Test
    fun renderNodeSurvivesAsAHubSetting() {
        // It is a node, not a per-panel choice, so it goes through /settings.
        post(
            "/settings",
            HubApi.SettingsWrite.newBuilder()
                .setDesired(HubApi.DesiredSettings.newBuilder().setRenderNode("nas.local:8734"))
                .build()
                .toByteArray(),
            HubApi.AckResponse.parser(),
        )
        val status = get("/status", HubApi.StatusSnapshot.parser())
        assertEquals("nas.local:8734", status.reported.renderNode)
    }

    // ---- helpers -----------------------------------------------------------

    private fun register(id: String, name: String, tier: String) {
        val reply = post(
            "/screens",
            HubApi.ScreenRegister.newBuilder()
                .setId(id).setName(name).setTier(tier).build().toByteArray(),
            HubApi.ScreenResponse.parser(),
        )
        assertTrue(reply.ok)
    }

    private fun getScreens(): HubApi.ScreenListResponse =
        get("/screens", HubApi.ScreenListResponse.parser())

    private fun <T : com.google.protobuf.Message> get(
        path: String,
        parser: com.google.protobuf.Parser<T>,
    ): T {
        val conn = open(path, "GET")
        assertEquals(200, conn.responseCode, "GET $path")
        return parser.parseFrom(conn.inputStream.readBytes())
    }

    private fun <T : com.google.protobuf.Message> post(
        path: String,
        body: ByteArray,
        parser: com.google.protobuf.Parser<T>,
    ): T {
        val conn = open(path, "POST")
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/x-protobuf")
        conn.outputStream.use { it.write(body) }
        assertEquals(200, conn.responseCode, "POST $path: ${errorBody(conn)}")
        return parser.parseFrom(conn.inputStream.readBytes())
    }

    /** The hub's error message, from a non-2xx reply. */
    private fun postError(path: String, body: ByteArray): String {
        val conn = open(path, "POST")
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/x-protobuf")
        conn.outputStream.use { it.write(body) }
        assertTrue(conn.responseCode >= 400, "expected a refusal")
        return HubApi.HubError.parseFrom(conn.errorStream.readBytes()).message
    }

    private fun errorBody(conn: HttpURLConnection): String =
        runCatching { conn.errorStream?.readBytes()?.toString(Charsets.UTF_8) }.getOrNull().orEmpty()

    private fun open(path: String, method: String): HttpURLConnection {
        val url = URI("http://127.0.0.1:${hub.boundPort}$path").toURL()
        return (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5_000
            readTimeout = 5_000
            // Ask for protobuf explicitly: JSON is the human-debugging default.
            setRequestProperty("Accept", "application/x-protobuf")
        }
    }
}
