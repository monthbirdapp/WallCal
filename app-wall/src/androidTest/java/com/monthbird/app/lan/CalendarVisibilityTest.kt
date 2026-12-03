package com.monthbird.app.lan

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.monthbird.app.crypto.DeviceIdentity
import com.monthbird.app.data.SettingsStore
import com.monthbird.app.pairing.Pairing
import com.monthbird.app.pairing.PairingPayload
import com.monthbird.app.pairing.RequestAuth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * Visibility spec: a calendar is either on the shared wall or private to its
 * owner. Binding is sharing; a child follows its parent; the family root can
 * never be hidden; feed URLs only reach the owner/admin.
 */
@RunWith(AndroidJUnit4::class)
class CalendarVisibilityTest {

    private val port = 18738
    private val baseUrl = "http://127.0.0.1:$port"
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val settings = SettingsStore.get(context)
    private val scope = CoroutineScope(Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private lateinit var server: ControlServer
    private lateinit var owner: DeviceIdentity
    private lateinit var other: DeviceIdentity
    private val runId = java.util.UUID.randomUUID().toString().take(8)

    @Before
    fun setUp() {
        runBlocking {
            settings.clearPairing()
            settings.clearMemberProfiles()
            settings.resetCalendars()
        }
        server = ControlServer(context, scope, port)
        server.start()
        owner = DeviceIdentity.generate()
        other = DeviceIdentity.generate()
        val wall = runBlocking { settings.identity() }
        val unitId = runBlocking { settings.unitId() }
        val wallPublic = wall.publicIdentity()
        fun payload() = PairingPayload(
            unitId = unitId,
            host = "127.0.0.1",
            port = port,
            wallSignKey = wallPublic.signKey,
            wallSealKey = wallPublic.sealKey,
            secret = runBlocking { settings.rotatePairingSecret() },
        )
        pairDevice(payload(), owner)
        pairDevice(payload(), other)
    }

    @After
    fun tearDown() {
        server.stop()
        runBlocking {
            settings.clearPairing()
            settings.clearMemberProfiles()
            settings.resetCalendars()
        }
    }

    @Test
    fun privateCalendarIsInvisibleToOtherMembersButVisibleToOwner() {
        val cal = bind(owner, """{"name":"Private-$runId","kind":"local"}""")
        assertEquals("main", cal.getString("state"))
        assertFalse("a phone's own calendar starts private", cal.getBoolean("on_wall"))
        val calId = cal.getString("id")

        val event = JSONObject()
            .put("id", "evt-$runId")
            .put("title", "Secret")
            .put("kind", "event")
            .put("date", "2026-12-15")
            .put("all_day", true)
            .put("calendar_id", calId)
        assertEquals(
            200,
            signed(owner, "POST", "/events", JSONObject().put("add", event).toString()).first,
        )

        // The owner still sees the calendar and its event.
        val ownerStatus = JSONObject(signed(owner, "GET", "/status", "").second)
        assertTrue(calendarIds(ownerStatus).contains(calId))
        assertTrue(eventIds(ownerStatus).contains("evt-$runId"))
        assertTrue(eventIds(JSONObject(signed(owner, "GET", "/events", "").second)).contains("evt-$runId"))

        // Another paired member does not, through any read path.
        val otherStatus = JSONObject(signed(other, "GET", "/status", "").second)
        assertFalse(calendarIds(otherStatus).contains(calId))
        assertFalse(eventIds(otherStatus).contains("evt-$runId"))
        assertFalse(eventIds(JSONObject(signed(other, "GET", "/events", "").second)).contains("evt-$runId"))
        val occ = decodePage(signedBytes(other, "/occurrences?from=2026-12-01&to=2026-12-31"))
        assertTrue(occ.occurrencesList.none { it.localId == "evt-$runId" })

        // Toggling it on the wall shares it with everyone.
        assertEquals(
            200,
            signed(
                owner, "POST", "/calendars/visibility",
                JSONObject().put("id", calId).put("on_wall", true).toString(),
            ).first,
        )
        val sharedStatus = JSONObject(signed(other, "GET", "/status", "").second)
        assertTrue(calendarIds(sharedStatus).contains(calId))
        assertTrue(eventIds(sharedStatus).contains("evt-$runId"))
    }

    @Test
    fun childFollowsParentAndRootCannotBeHidden() {
        val privateCalendar = bind(owner, """{"name":"Mine-$runId","kind":"local"}""")
        val child = bind(
            owner,
            JSONObject()
                .put("name", "Child-$runId")
                .put("kind", "local")
                .put("parent_id", privateCalendar.getString("id"))
                .toString(),
        )
        assertFalse(child.getBoolean("on_wall"))

        val publicChild = bind(
            owner,
            JSONObject()
                .put("name", "Family child-$runId")
                .put("kind", "local")
                .put("parent_id", "family")
                .toString(),
        )
        assertTrue(publicChild.getBoolean("on_wall"))
        assertEquals(
            "child calendars follow their parent",
            400,
            signed(
                owner, "POST", "/calendars/visibility",
                JSONObject().put("id", publicChild.getString("id")).put("on_wall", false).toString(),
            ).first,
        )
        assertEquals(
            "the family calendar is always shown",
            403,
            signed(
                owner, "POST", "/calendars/visibility",
                """{"id":"family","on_wall":false}""",
            ).first,
        )
    }

    @Test
    fun feedUrlOnlyReachesOwnerOrAdmin() {
        val child = bind(
            owner,
            JSONObject()
                .put("name", "School-$runId")
                .put("kind", "ics")
                .put("url", "http://127.0.0.1:1/secret-$runId.ics")
                .put("parent_id", "family")
                .toString(),
        )
        assertEquals("http://127.0.0.1:1/secret-$runId.ics", child.getString("url"))

        val ownerSubs = JSONObject(signed(owner, "GET", "/status", "").second)
            .getJSONArray("subscriptions")
        val ownerUrl = (0 until ownerSubs.length())
            .map { ownerSubs.getJSONObject(it) }
            .firstOrNull { it.getString("id") == child.getString("id") }
            ?.getString("url")
        assertEquals("http://127.0.0.1:1/secret-$runId.ics", ownerUrl)

        // An editor can see the calendar and its events, but not the bearer URL.
        val otherSubs = JSONObject(signed(other, "GET", "/status", "").second)
            .getJSONArray("subscriptions")
        val otherUrl = (0 until otherSubs.length())
            .map { otherSubs.getJSONObject(it) }
            .firstOrNull { it.getString("id") == child.getString("id") }
            ?.getString("url")
        assertEquals("", otherUrl)

        // Only the owner (or an admin of an already-shared calendar) decides
        // visibility; a plain editor cannot move someone else's calendar.
        val shared = bind(
            owner,
            """{"name":"Shared-$runId","kind":"local","on_wall":true}""",
        )
        assertEquals(
            403,
            signed(
                other, "POST", "/calendars/visibility",
                JSONObject().put("id", shared.getString("id")).put("on_wall", false).toString(),
            ).first,
        )
    }

    private fun calendarIds(status: JSONObject): Set<String> {
        val arr = status.getJSONArray("calendars")
        return (0 until arr.length()).map { arr.getJSONObject(it).getString("id") }.toSet()
    }

    private fun eventIds(statusOrList: JSONObject): Set<String> {
        val root = statusOrList.optJSONObject("reported") ?: statusOrList
        val arr = root.optJSONArray("local_events")
            ?: statusOrList.optJSONArray("events")
            ?: return emptySet()
        return (0 until arr.length()).map { arr.getJSONObject(it).optString("id") }.toSet()
    }

    private fun bind(phone: DeviceIdentity, body: String): JSONObject =
        JSONObject(signed(phone, "POST", "/calendars/bind", body).second)
            .getJSONObject("calendar")

    private fun pairDevice(payload: PairingPayload, phone: DeviceIdentity) {
        val request = Pairing.request(payload, phone, "test phone")
        val pairBody = JSONObject()
            .put("unit_id", request.unitId)
            .put("name", request.name)
            .put("sign_key", request.phoneSignKey)
            .put("seal_key", request.phoneSealKey)
            .put("timestamp", request.timestamp)
            .put("proof", request.proof)
        client.newCall(
            Request.Builder()
                .url("$baseUrl/pair")
                .post(pairBody.toString().toByteArray().toRequestBody("application/json".toMediaType()))
                .build()
        ).execute().use { assertEquals(200, it.code) }
    }

    private fun signed(
        phone: DeviceIdentity,
        method: String,
        path: String,
        body: String,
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
        return client.newCall(builder.build()).execute().use { resp ->
            resp.code to (resp.body?.string() ?: "")
        }
    }

    /** The page as the controller fetches it: protobuf in, generated class out. */
    private fun signedBytes(phone: DeviceIdentity, path: String): ByteArray {
        val signed = RequestAuth.sign(phone, "GET", path.substringBefore('?'), ByteArray(0))
        val builder = Request.Builder().url("$baseUrl$path")
            .get()
            .addHeader("X-MB-FP", signed.fingerprint)
            .addHeader("X-MB-TS", signed.timestamp.toString())
            .addHeader("X-MB-NONCE", signed.nonce)
            .addHeader("X-MB-SIG", signed.signature)
            .addHeader("Accept", "application/x-protobuf")
        return client.newCall(builder.build()).execute().use { resp ->
            resp.body?.bytes() ?: ByteArray(0)
        }
    }

    private fun decodePage(bytes: ByteArray): dcc.v0.HubApi.OccurrencePage =
        dcc.v0.HubApi.OccurrencePage.parseFrom(bytes)
}
