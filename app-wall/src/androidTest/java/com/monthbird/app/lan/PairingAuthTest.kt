package com.monthbird.app.lan

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.monthbird.app.crypto.DeviceIdentity
import com.monthbird.app.control.ControlViewModel
import com.monthbird.app.data.SettingsStore
import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.pairing.Pairing
import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.pairing.PairingPayload
import com.monthbird.app.pairing.RequestAuth
import com.monthbird.app.pairing.SealedEnvelope
import com.monthbird.app.pairing.SignedRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Exercises the real HTTP surface: pair with a one-time secret, then prove
 * that unpaired and replayed requests are refused while signed requests work
 * and carry a wall signature.
 */
@RunWith(AndroidJUnit4::class)
class PairingAuthTest {

    private val port = 18734
    private val baseUrl = "http://127.0.0.1:$port"
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = SettingsStore.get(context)
    private val scope = CoroutineScope(Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private lateinit var server: ControlServer

    @Before
    fun setUp() {
        runBlocking {
            settings.clearPairing()
            settings.clearMemberProfiles()
            settings.resetCalendars()
            settings.setDeviceName("")
        }
        server = ControlServer(context, scope, port)
        server.start()
    }

    @After
    fun tearDown() {
        server.stop()
        runBlocking {
            settings.clearPairing()
            settings.clearMemberProfiles()
            settings.resetCalendars()
            settings.setDeviceName("")
        }
    }

    @Test
    fun controllerPairsWithScannedPayloadAndTalksSigned() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val wall = runBlocking { settings.identity() }
        val unitId = runBlocking { settings.unitId() }
        val secret = runBlocking { settings.rotatePairingSecret() }
        val wallPublic = wall.publicIdentity()
        val payload = PairingPayload(
            unitId = unitId,
            host = "127.0.0.1",
            port = port,
            wallSignKey = wallPublic.signKey,
            wallSealKey = wallPublic.sealKey,
            secret = secret,
        )

        val vm = ControlViewModel(app)
        vm.pairAndBind(payload)
        waitUntil { vm.online.value }
        assertEquals(unitId, vm.status.value?.unitId)
        assertTrue(vm.selected.value?.paired == true)

        // A signed mutation must land on the wall too.
        vm.setKeepScreenOn(false)
        waitUntil { runBlocking { settings.keepScreenOnFlow.first() } == false }
        Thread.sleep(300)
        assertEquals(null, vm.message.value)
        vm.setKeepScreenOn(true)
    }

    @Test
    fun rolesAreAssignedAndEnforced() {
        val wall = runBlocking { settings.identity() }
        val unitId = runBlocking { settings.unitId() }
        val wallPublic = wall.publicIdentity()
        fun payload(secret: String) = PairingPayload(
            unitId = unitId,
            host = "127.0.0.1",
            port = port,
            wallSignKey = wallPublic.signKey,
            wallSealKey = wallPublic.sealKey,
            secret = secret,
        )

        val owner = DeviceIdentity.generate()
        val editor = DeviceIdentity.generate()
        pairDevice(payload(runBlocking { settings.rotatePairingSecret() }), owner)
        pairDevice(payload(runBlocking { settings.rotatePairingSecret() }), editor)

        val stored = runBlocking { settings.pairedControllers() }
        assertEquals(
            ControllerRole.OWNER,
            stored.first { it.fingerprint == owner.publicIdentity().fingerprint() }.role,
        )
        assertEquals(
            ControllerRole.EDITOR,
            stored.first { it.fingerprint == editor.publicIdentity().fingerprint() }.role,
        )

        // An editor may write calendar events but not change wall settings.
        val event = JSONObject()
            .put("add", JSONObject()
                .put("id", "e-role")
                .put("title", "Roles")
                .put("kind", "event")
                .put("date", "2026-12-10")
                .put("all_day", false)
                .put("start_minute", 600))
        assertEquals(200, signedRequest(editor, "POST", "/events", event.toString()).first)
        assertEquals(
            403,
            signedRequest(editor, "POST", "/settings", """{"desired":{"brightness":80}}""").first,
        )
        // Member list is readable by every paired controller (owner picker for
        // subscriptions); only role changes require admin.
        assertEquals(200, signedRequest(editor, "GET", "/controllers", "").first)

        // The owner can promote the editor to admin, which unlocks settings.
        val promote = JSONObject()
            .put("fingerprint", editor.publicIdentity().fingerprint())
            .put("role", "admin")
        assertEquals(200, signedRequest(owner, "POST", "/controllers/role", promote.toString()).first)
        assertEquals(
            200,
            signedRequest(editor, "POST", "/settings", """{"desired":{"brightness":80}}""").first,
        )
    }

    @Test
    fun profilesSubscriptionsAndDeviceName() {
        val wall = runBlocking { settings.identity() }
        val unitId = runBlocking { settings.unitId() }
        val wallPublic = wall.publicIdentity()
        fun payload(secret: String) = PairingPayload(
            unitId = unitId,
            host = "127.0.0.1",
            port = port,
            wallSignKey = wallPublic.signKey,
            wallSealKey = wallPublic.sealKey,
            secret = secret,
        )
        val owner = DeviceIdentity.generate()
        val other = DeviceIdentity.generate()
        pairDevice(payload(runBlocking { settings.rotatePairingSecret() }), owner)
        pairDevice(payload(runBlocking { settings.rotatePairingSecret() }), other)
        val ownerFp = owner.publicIdentity().fingerprint()
        val otherFp = other.publicIdentity().fingerprint()

        // Colours are unique per member, so pick free slots: earlier tests in
        // this process leave other paired members behind.
        val usedColors = runBlocking { settings.memberProfiles() }
            .filter { it.fingerprint != ownerFp && it.fingerprint != otherFp }
            .map { it.colorIndex }
            .toSet()
        val ownerColor = (0 until MemberProfile.COLOR_COUNT)
            .first { it !in usedColors }
        val otherColor = (0 until MemberProfile.COLOR_COUNT)
            .first { it !in usedColors && it != ownerColor }

        // Per-wall appearance: name, avatar, family role, colour.
        assertEquals(
            200,
            signedRequest(owner, "POST", "/profile", JSONObject()
                .put("display_name", "Alice")
                .put("avatar", "🐰")
                .put("family_role", "Mom")
                .put("color_index", ownerColor)
                .toString()).first,
        )
        assertEquals(
            200,
            signedRequest(other, "POST", "/profile", JSONObject()
                .put("display_name", "Bob")
                .put("family_role", "Dad")
                .put("color_index", otherColor)
                .toString()).first,
        )

        // A colour already held by another member is rejected, not silently
        // shared: two members with one colour break the timeline columns.
        assertEquals(
            400,
            signedRequest(other, "POST", "/profile", JSONObject()
                .put("color_index", ownerColor)
                .toString()).first,
        )

        // Wall device name: owner can rename, a plain editor cannot.
        assertEquals(
            200,
            signedRequest(owner, "POST", "/device/name", """{"name":"Kitchen"}""").first,
        )
        assertEquals(
            403,
            signedRequest(other, "POST", "/device/name", """{"name":"Hallway"}""").first,
        )

        // A subscription belongs to its owner and inherits that member colour.
        assertEquals(
            200,
            signedRequest(owner, "POST", "/feeds", JSONObject()
                .put("url", "http://127.0.0.1:1/work.ics")
                .put("name", "Work")
                .put("owner_fp", ownerFp)
                .toString()).first,
        )

        val status = JSONObject(signedRequest(owner, "GET", "/status", "").second)
        assertEquals("Kitchen", status.getString("device_name"))
        val members = status.getJSONArray("members")
        val ownerJson = (0 until members.length())
            .map { members.getJSONObject(it) }
            .first { it.getString("fingerprint") == ownerFp }
        assertEquals("Alice", ownerJson.getString("display_name"))
        assertEquals("Mom", ownerJson.getString("family_role"))
        assertEquals(ownerColor, ownerJson.getInt("color_index"))
        val otherJson = (0 until members.length())
            .map { members.getJSONObject(it) }
            .first { it.getString("fingerprint") == otherFp }
        assertEquals("Bob", otherJson.getString("display_name"))
        assertEquals(otherColor, otherJson.getInt("color_index"))

        val subs = status.getJSONArray("subscriptions")
        assertEquals(1, subs.length())
        assertEquals(ownerFp, subs.getJSONObject(0).getString("owner_fp"))
        assertEquals("Work", subs.getJSONObject(0).getString("name"))
        assertEquals(ownerColor, subs.getJSONObject(0).getInt("color_index"))

        // The caller's own profile is echoed for the profile editor.
        assertEquals("Alice", status.getJSONObject("me").getString("display_name"))
    }

    @Test
    fun calendarTreeBindingSharingAndRoles() {
        val wall = runBlocking { settings.identity() }
        val unitId = runBlocking { settings.unitId() }
        val wallPublic = wall.publicIdentity()
        fun payload(secret: String) = PairingPayload(
            unitId = unitId,
            host = "127.0.0.1",
            port = port,
            wallSignKey = wallPublic.signKey,
            wallSealKey = wallPublic.sealKey,
            secret = secret,
        )
        val owner = DeviceIdentity.generate()
        val editor = DeviceIdentity.generate()
        val viewer = DeviceIdentity.generate()
        pairDevice(payload(runBlocking { settings.rotatePairingSecret() }), owner)
        pairDevice(payload(runBlocking { settings.rotatePairingSecret() }), editor)
        pairDevice(payload(runBlocking { settings.rotatePairingSecret() }), viewer)
        val ownerFp = owner.publicIdentity().fingerprint()
        val editorFp = editor.publicIdentity().fingerprint()
        val viewerFp = viewer.publicIdentity().fingerprint()
        assertEquals(
            200,
            signedRequest(owner, "POST", "/controllers/role", JSONObject()
                .put("fingerprint", viewerFp)
                .put("role", "viewer")
                .toString()).first,
        )

        // Owner binds an ICS child under the family root.
        val bind = JSONObject()
            .put("name", "School")
            .put("kind", "ics")
            .put("url", "http://127.0.0.1:1/school.ics")
            .put("parent_id", "family")
        val bindBody = signedRequest(owner, "POST", "/calendars/bind", bind.toString()).second
        val school = JSONObject(bindBody).getJSONObject("calendar")
        val schoolId = school.getString("id")
        assertEquals("child", school.getString("state"))
        assertEquals("family", school.getString("parent_id"))
        assertEquals("owner", school.getString("access"))

        // The same source cannot be bound twice on one wall.
        assertEquals(409, signedRequest(owner, "POST", "/calendars/bind", bind.toString()).first)

        // An editor may bind their own calendar below the family root.
        val editorBind = JSONObject()
            .put("name", "Editor local")
            .put("kind", "local")
            .put("parent_id", "family")
        val editorCalendar = JSONObject(
            signedRequest(editor, "POST", "/calendars/bind", editorBind.toString()).second
        ).getJSONObject("calendar")
        assertEquals(editorFp, editorCalendar.getString("owner_fp"))
        assertEquals("edit", editorCalendar.getString("access"))

        // A child can never become a parent.
        assertEquals(
            400,
            signedRequest(owner, "POST", "/calendars/bind", JSONObject()
                .put("name", "Nested")
                .put("kind", "local")
                .put("parent_id", schoolId)
                .toString()).first,
        )

        // A viewer may not bind anything.
        assertEquals(
            403,
            signedRequest(viewer, "POST", "/calendars/bind", JSONObject()
                .put("name", "Viewer local")
                .put("kind", "local")
                .put("parent_id", "family")
                .toString()).first,
        )

        // Owner shares the child with the editor (edit) and viewer (edit, but
        // the viewer's wall role caps it at READ).
        assertEquals(
            200,
            signedRequest(owner, "POST", "/calendars/share", JSONObject()
                .put("id", schoolId)
                .put("grantee_fp", editorFp)
                .put("access", "edit")
                .toString()).first,
        )
        assertEquals(
            200,
            signedRequest(owner, "POST", "/calendars/share", JSONObject()
                .put("id", schoolId)
                .put("grantee_fp", viewerFp)
                .put("access", "edit")
                .toString()).first,
        )

        assertEquals(
            "edit",
            calendarById(signedRequest(editor, "GET", "/calendars", "").second, schoolId)
                ?.getString("access"),
        )
        assertEquals(
            "read",
            calendarById(signedRequest(viewer, "GET", "/calendars", "").second, schoolId)
                ?.getString("access"),
        )

        // The editor cannot re-share: their effective access on the child is EDIT.
        assertEquals(
            403,
            signedRequest(editor, "POST", "/calendars/share", JSONObject()
                .put("id", schoolId)
                .put("grantee_fp", viewerFp)
                .put("access", "read")
                .toString()).first,
        )

        // The family root can never be unbound; a child can.
        assertEquals(
            403,
            signedRequest(owner, "POST", "/calendars/unbind", """{"id":"family"}""").first,
        )
        assertEquals(
            200,
            signedRequest(owner, "POST", "/calendars/unbind", JSONObject()
                .put("id", schoolId)
                .toString()).first,
        )
        assertNull(calendarById(signedRequest(owner, "GET", "/calendars", "").second, schoolId))
    }

    @Test
    fun revisionJournalSyncAndLive() {
        val wall = runBlocking { settings.identity() }
        val unitId = runBlocking { settings.unitId() }
        val wallPublic = wall.publicIdentity()
        val payload = PairingPayload(
            unitId = unitId,
            host = "127.0.0.1",
            port = port,
            wallSignKey = wallPublic.signKey,
            wallSealKey = wallPublic.sealKey,
            secret = runBlocking { settings.rotatePairingSecret() },
        )
        val owner = DeviceIdentity.generate()
        pairDevice(payload, owner)
        val ownerFp = owner.publicIdentity().fingerprint()

        val baseRev = JSONObject(signedRequest(owner, "GET", "/status", "").second)
            .getLong("revision")
        val suffix = System.currentTimeMillis().toString().takeLast(8)
        val eventId = "e-sync-$suffix"
        val opId = "op-sync-$suffix"
        val eventBody = JSONObject()
            .put("id", eventId)
            .put("title", "Sync test")
            .put("kind", "event")
            .put("date", "2026-12-10")
            .put("all_day", true)
        val add = JSONObject()
            .put("add", eventBody)
            .put("op_id", opId)
        val (addCode, addBody) = signedRequest(owner, "POST", "/events", add.toString())
        assertEquals(addBody, 200, addCode)
        val addResponse = JSONObject(addBody)
        val changedRev = addResponse.getLong("revision")
        assertEquals(baseRev + 1, changedRev)

        // Delta names the event and is not a snapshot.
        val sync = JSONObject(
            signedRequest(owner, "GET", "/sync?since=$baseRev", "").second
        )
        assertEquals(false, sync.getBoolean("snapshot_required"))
        assertEquals(changedRev, sync.getLong("revision"))
        val changes = sync.getJSONArray("changes")
        assertTrue((0 until changes.length()).any {
            val c = changes.getJSONObject(it)
            c.getString("entity_id") == eventId && c.getString("action") == "upsert"
        })

        // Replaying the same op id must not duplicate the event or bump again.
        val (replayCode, replayBody) = signedRequest(owner, "POST", "/events", add.toString())
        assertEquals(replayBody, 200, replayCode)
        val replay = JSONObject(replayBody)
        assertEquals(changedRev, replay.getLong("revision"))
        val events = JSONObject(signedRequest(owner, "GET", "/events", "").second)
            .getJSONArray("events")
        val matching = (0 until events.length())
            .map { events.getJSONObject(it) }
            .filter { it.getString("id") == eventId }
        assertEquals(1, matching.size)
        assertEquals("family", matching.first().getString("calendar_id"))
        assertEquals(ownerFp, matching.first().getString("actor_fp"))

        // Already-changed long-poll returns immediately; an idle one times out.
        val liveNow = JSONObject(
            signedRequest(owner, "GET", "/live?since=$baseRev&wait=3", "").second
        )
        assertEquals(true, liveNow.getBoolean("changed"))
        val liveIdle = JSONObject(
            signedRequest(owner, "GET", "/live?since=$changedRev&wait=1", "").second
        )
        assertEquals(false, liveIdle.getBoolean("changed"))
    }

    @Test
    fun localEventsUpsertUpdateDeleteAndExpandIntoAPage() {
        val wall = runBlocking { settings.identity() }
        val payload = PairingPayload(
            unitId = runBlocking { settings.unitId() },
            host = "127.0.0.1",
            port = port,
            wallSignKey = wall.publicIdentity().signKey,
            wallSealKey = wall.publicIdentity().sealKey,
            secret = runBlocking { settings.rotatePairingSecret() },
        )
        val owner = DeviceIdentity.generate()
        pairDevice(payload, owner)

        val suffix = System.currentTimeMillis().toString().takeLast(8)
        val id = "e-page-$suffix"
        fun event(title: String) = JSONObject()
            .put("id", id)
            .put("title", title)
            .put("kind", "event")
            .put("date", "2026-12-10")
            .put("all_day", true)
            .put("calendar_id", "family")

        // Add: reaches the wall's in-memory snapshot before the disk write is
        // observable anywhere else, which is what makes the grid update in
        // the next frame.
        val addBody = JSONObject()
            .put("add", event("Page add"))
            .put("op_id", "op-page-add-$suffix")
        val started = System.nanoTime()
        val (addCode, addResponse) = signedRequest(owner, "POST", "/events", addBody.toString())
        val commitMs = (System.nanoTime() - started) / 1_000_000
        println("event commit over LAN: ${commitMs}ms")
        assertEquals(200, addCode)
        assertTrue("event commit took ${commitMs}ms", commitMs < 500)
        val revAfterAdd = JSONObject(addResponse).getLong("revision")
        assertTrue(
            "wall memory did not see the event immediately",
            settings.localEventsSnapshot().any { it.id == id },
        )

        // Update uses the same id and must not create a second row.
        val updateBody = JSONObject()
            .put("update", event("Page update"))
            .put("op_id", "op-page-update-$suffix")
        val (updateCode, updateResponse) = signedRequest(owner, "POST", "/events", updateBody.toString())
        assertEquals(200, updateCode)
        assertTrue(JSONObject(updateResponse).getLong("revision") > revAfterAdd)
        val stored = JSONObject(signedRequest(owner, "GET", "/events", "").second)
            .getJSONArray("events")
            .let { arr -> (0 until arr.length()).map { arr.getJSONObject(it) } }
            .filter { it.getString("id") == id }
        assertEquals(1, stored.size)
        assertEquals("Page update", stored.first().getString("title"))

        // The range page returns the expanded row with provenance. Asked for in
        // protobuf, because that is what the controller asks for: the test
        // should exercise the product's encoding, not a compatibility path.
        val (pageStatus, pageBytes) = signedRequestBytes(
            owner,
            "/occurrences?from=2026-12-01&to=2027-01-01&zone=UTC",
            "application/x-protobuf",
        )
        assertEquals(200, pageStatus)
        val page = dcc.v0.HubApi.OccurrencePage.parseFrom(pageBytes)
        assertEquals(com.monthbird.app.ics.OccurrenceExpander.VERSION, page.algo)
        val occurrences = page.occurrencesList.filter { it.localId == id }
        assertEquals(1, occurrences.size)
        assertEquals(
            java.time.LocalDate.of(2026, 12, 10),
            java.time.LocalDate.of(
                occurrences.first().day.year,
                occurrences.first().day.month,
                occurrences.first().day.day,
            ),
        )
        assertEquals("Page update", occurrences.first().title)

        // Delete removes it from both the store and the page.
        val removeBody = JSONObject()
            .put("remove", id)
            .put("op_id", "op-page-remove-$suffix")
        assertEquals(200, signedRequest(owner, "POST", "/events", removeBody.toString()).first)
        val (afterStatus, afterBytes) = signedRequestBytes(
            owner,
            "/occurrences?from=2026-12-01&to=2027-01-01&zone=UTC",
            "application/x-protobuf",
        )
        assertEquals(200, afterStatus)
        val afterDelete = dcc.v0.HubApi.OccurrencePage.parseFrom(afterBytes)
        assertTrue(afterDelete.occurrencesList.none { it.localId == id })
    }

    private fun calendarById(body: String, id: String): JSONObject? {
        val arr = JSONObject(body).optJSONArray("calendars") ?: return null
        return (0 until arr.length())
            .map { arr.getJSONObject(it) }
            .firstOrNull { it.optString("id") == id }
    }

    private fun pairDevice(payload: PairingPayload, phone: DeviceIdentity) {
        val request = Pairing.request(payload, phone, "test phone")
        val pairBody = JSONObject()
            .put("unit_id", request.unitId)
            .put("name", request.name)
            .put("sign_key", request.phoneSignKey)
            .put("seal_key", request.phoneSealKey)
            .put("timestamp", request.timestamp)
            .put("proof", request.proof)
        assertEquals(200, post("/pair", pairBody.toString().toByteArray()).first)
    }

    /** Signs an arbitrary request exactly the way the controller does. */
    private fun signedRequest(
        phone: DeviceIdentity,
        method: String,
        path: String,
        body: String,
        accept: String = "application/json",
    ): Pair<Int, String> {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val signed = RequestAuth.sign(phone, method, path.substringBefore('?'), bytes)
        val builder = Request.Builder().url("$baseUrl$path")
        if (method == "GET") {
            builder.get()
        } else {
            builder.post(bytes.toRequestBody("application/json".toMediaType()))
        }
        builder.addHeader("X-MB-FP", signed.fingerprint)
            .addHeader("X-MB-TS", signed.timestamp.toString())
            .addHeader("X-MB-NONCE", signed.nonce)
            .addHeader("X-MB-SIG", signed.signature)
            .addHeader("Accept", accept)
        return client.newCall(builder.build()).execute().use { resp ->
            resp.code to (resp.body?.string() ?: "")
        }
    }

    /**
     * Same request, but returns raw bytes.
     *
     * A protobuf page does not survive a String round trip, so the page tests
     * use this instead of [signedRequest] and decode with the generated class.
     */
    private fun signedRequestBytes(
        phone: DeviceIdentity,
        path: String,
        accept: String,
    ): Pair<Int, ByteArray> {
        val signed = RequestAuth.sign(phone, "GET", path.substringBefore('?'), ByteArray(0))
        val builder = Request.Builder().url("$baseUrl$path")
            .get()
            .addHeader("X-MB-FP", signed.fingerprint)
            .addHeader("X-MB-TS", signed.timestamp.toString())
            .addHeader("X-MB-NONCE", signed.nonce)
            .addHeader("X-MB-SIG", signed.signature)
            .addHeader("Accept", accept)
        return client.newCall(builder.build()).execute().use { resp ->
            resp.code to (resp.body?.bytes() ?: ByteArray(0))
        }
    }

    @Test
    fun sealedRequestAndResponse() {
        val wall = runBlocking { settings.identity() }
        val unitId = runBlocking { settings.unitId() }
        val wallPublic = wall.publicIdentity()
        fun payload(secret: String) = PairingPayload(
            unitId = unitId,
            host = "127.0.0.1",
            port = port,
            wallSignKey = wallPublic.signKey,
            wallSealKey = wallPublic.sealKey,
            secret = secret,
        )
        val phone = DeviceIdentity.generate()
        pairDevice(payload(runBlocking { settings.rotatePairingSecret() }), phone)
        val fp = phone.publicIdentity().fingerprint()

        // No colour here: this test is about transport sealing, and colours
        // are unique per member (earlier tests leave members behind).
        val plain = JSONObject()
            .put("display_name", "Sealed")
            .toString()
        val requestCtx = SealedEnvelope.requestContext("POST", "/profile", fp)
        val wire = SealedEnvelope.wrap(
            phone.seal(wallPublic, plain.toByteArray(Charsets.UTF_8), requestCtx),
        ).toByteArray(Charsets.UTF_8)
        val signed = RequestAuth.sign(phone, "POST", "/profile", wire)
        val builder = Request.Builder().url("$baseUrl/profile")
            .post(wire.toRequestBody("application/json".toMediaType()))
            .addHeader("X-MB-FP", signed.fingerprint)
            .addHeader("X-MB-TS", signed.timestamp.toString())
            .addHeader("X-MB-NONCE", signed.nonce)
            .addHeader("X-MB-SIG", signed.signature)
            .addHeader(SealedEnvelope.HEADER, "1")

        // Local crypto sanity: the wall identity must open what the phone seals.
        val sanityCipher = phone.seal(
            wallPublic, plain.toByteArray(Charsets.UTF_8), requestCtx,
        )
        assertNotNull(wall.open(sanityCipher, requestCtx))

        client.newCall(builder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            assertEquals("sealed POST failed: $raw", 200, resp.code)
            assertEquals("1", resp.header(SealedEnvelope.HEADER))
            assertTrue("response must not expose plaintext", !raw.contains("Sealed"))
            val cipher = SealedEnvelope.ciphertext(raw)
            assertNotNull(cipher)
            val opened = phone.open(
                cipher!!,
                SealedEnvelope.responseContext("POST", "/profile", fp),
            ) ?: error("response did not open")
            val json = JSONObject(String(opened, Charsets.UTF_8))
            assertEquals("Sealed", json.getJSONObject("profile").getString("display_name"))
        }
    }

    private fun waitUntil(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        assertTrue("condition not met within ${timeoutMs}ms", condition())
    }

    @Test
    fun pairThenSignedRequestWorksAndReplayIsRejected() {
        val wall = runBlocking { settings.identity() }
        val unitId = runBlocking { settings.unitId() }
        val secret = runBlocking { settings.rotatePairingSecret() }
        val wallPublic = wall.publicIdentity()
        val payload = PairingPayload(
            unitId = unitId,
            host = "127.0.0.1",
            port = port,
            wallSignKey = wallPublic.signKey,
            wallSealKey = wallPublic.sealKey,
            secret = secret,
        )

        val phone = DeviceIdentity.generate()
        val request = Pairing.request(payload, phone, "test phone")
        val pairBody = JSONObject()
            .put("unit_id", request.unitId)
            .put("name", request.name)
            .put("sign_key", request.phoneSignKey)
            .put("seal_key", request.phoneSealKey)
            .put("timestamp", request.timestamp)
            .put("proof", request.proof)
        val pairResponse = post("/pair", pairBody.toString().toByteArray())
        assertEquals(200, pairResponse.first)
        assertTrue(pairResponse.second.contains("\"ok\":true"))
        assertTrue(runBlocking { settings.pairedControllers() }.any { it.fingerprint == phone.publicIdentity().fingerprint() })

        // Once paired, an unsigned request is refused.
        val unsigned = get("/status", emptyMap())
        assertEquals(401, unsigned.first)

        // Signed request succeeds and the wall signs its response.
        val signed = RequestAuth.sign(phone, "GET", "/status", ByteArray(0))
        val headers = mapOf(
            "X-MB-FP" to signed.fingerprint,
            "X-MB-TS" to signed.timestamp.toString(),
            "X-MB-NONCE" to signed.nonce,
            "X-MB-SIG" to signed.signature,
        )
        val (status, body) = getWithHeaders("/status", headers)
        assertEquals(200, status)
        assertTrue(body.contains("\"unit_id\":"))
        assertTrue(verifyWallSignature(wallPublic, signed, body))

        // Same nonce again: replay refused.
        assertEquals(401, getWithHeaders("/status", headers).first)
    }

    private fun verifyWallSignature(
        wall: com.monthbird.app.crypto.PublicIdentity,
        request: SignedRequest,
        body: String,
    ): Boolean {
        // Headers were read from the last response in getWithHeaders; re-sign
        // logic mirrors ControlServer.signResponse.
        val last = lastResponseHeaders ?: return false
        val ts = last["X-MB-WALL-TS"]?.toLongOrNull() ?: return false
        val sig = last["X-MB-WALL-SIG"] ?: return false
        val digest = RequestAuth.bodyHash(body.toByteArray(Charsets.UTF_8))
        val payload = "$ts\n${request.nonce}\n$digest".toByteArray(Charsets.UTF_8)
        val bytes = runCatching { Base64.getUrlDecoder().decode(sig) }.getOrNull() ?: return false
        return DeviceIdentity.verifyWith(wall, payload, bytes)
    }

    private var lastResponseHeaders: Map<String, String>? = null

    private fun post(path: String, body: ByteArray): Pair<Int, String> {
        val request = Request.Builder()
            .url("$baseUrl$path")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        return client.newCall(request).execute().use { resp ->
            resp.code to (resp.body?.string() ?: "")
        }
    }

    private fun get(path: String, headers: Map<String, String>): Pair<Int, String> =
        getWithHeaders(path, headers)

    private fun getWithHeaders(path: String, headers: Map<String, String>): Pair<Int, String> {
        val builder = Request.Builder().url("$baseUrl$path").get()
        headers.forEach { (k, v) -> builder.addHeader(k, v) }
        return client.newCall(builder.build()).execute().use { resp ->
            lastResponseHeaders = resp.headers.names().associateWith { name ->
                resp.headers[name].orEmpty()
            }
            resp.code to (resp.body?.string() ?: "")
        }
    }
}
