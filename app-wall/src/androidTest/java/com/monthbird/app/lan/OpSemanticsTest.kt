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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * Write-path semantics shared by every mutation: an `op_id` replay must apply
 * once, and a stale `base_rev` must be refused instead of overwriting a change
 * another device made first.
 */
@RunWith(AndroidJUnit4::class)
class OpSemanticsTest {

    private val port = 18736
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

    /** Op ids and event ids must not collide with a previous run's journal. */
    private val runId = java.util.UUID.randomUUID().toString().take(8)

    @Before
    fun setUp() {
        runBlocking {
            settings.clearPairing()
            settings.clearMemberProfiles()
            settings.resetCalendars()
            settings.setBrightness(100)
        }
        server = ControlServer(context, scope, port)
        server.start()
        owner = DeviceIdentity.generate()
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
        pairDevice(payload, owner)
    }

    @After
    fun tearDown() {
        server.stop()
        runBlocking {
            settings.clearPairing()
            settings.clearMemberProfiles()
            settings.resetCalendars()
            settings.setBrightness(100)
        }
    }

    @Test
    fun replayedEventOpAppliesOnce() {
        val event = JSONObject()
            .put("id", "evt-op-$runId")
            .put("title", "Once")
            .put("kind", "event")
            .put("date", "2026-12-11")
            .put("all_day", false)
            .put("start_minute", 600)
            .put("duration_minutes", 30)
            .put("calendar_id", "family")
        val body = JSONObject()
            .put("op_id", "op-evt-$runId")
            .put("add", event)

        val first = signedRequest(owner, "POST", "/events", body.toString())
        assertEquals(200, first.first)
        val rev = JSONObject(first.second).getLong("revision")

        // Same op id, same body: the wall must not create a second event.
        val replay = signedRequest(owner, "POST", "/events", body.toString())
        assertEquals(200, replay.first)
        assertEquals(rev, JSONObject(replay.second).getLong("revision"))

        val events = JSONObject(signedRequest(owner, "GET", "/events", "").second)
            .getJSONArray("events")
        val matching = (0 until events.length()).count {
            events.getJSONObject(it).optString("id") == "evt-op-$runId"
        }
        assertEquals(1, matching)
    }

    @Test
    fun staleBaseRevIsRefusedAndFreshOneApplies() {
        val current = statusRevision()
        assertTrue("need a non-zero revision", current > 0)

        val stale = JSONObject()
            .put("op_id", "op-set-stale-$runId")
            .put("base_rev", current - 1)
            .put("desired", JSONObject().put("brightness", 42))
        val refused = signedRequest(owner, "POST", "/settings", stale.toString())
        assertEquals(409, refused.first)
        assertEquals(current, JSONObject(refused.second).getLong("revision"))
        assertEquals(100, reportedBrightness())

        val fresh = JSONObject()
            .put("op_id", "op-set-fresh-$runId")
            .put("base_rev", current)
            .put("desired", JSONObject().put("brightness", 42))
        assertEquals(200, signedRequest(owner, "POST", "/settings", fresh.toString()).first)
        assertEquals(42, reportedBrightness())
    }

    @Test
    fun replayedSettingsOpDoesNotApplyASecondPayload() {
        val first = JSONObject()
            .put("op_id", "op-set-once-$runId")
            .put("desired", JSONObject().put("brightness", 55))
        assertEquals(200, signedRequest(owner, "POST", "/settings", first.toString()).first)
        assertEquals(55, reportedBrightness())
        val rev = statusRevision()

        // A retry with the same op id but a different body must be treated as
        // a duplicate, not as a new desired state.
        val second = JSONObject()
            .put("op_id", "op-set-once-$runId")
            .put("desired", JSONObject().put("brightness", 66))
        assertEquals(200, signedRequest(owner, "POST", "/settings", second.toString()).first)
        assertEquals(55, reportedBrightness())
        assertEquals(rev, statusRevision())
    }

    private fun statusRevision(): Long =
        JSONObject(signedRequest(owner, "GET", "/status", "").second).getLong("revision")

    private fun reportedBrightness(): Int = JSONObject(
        signedRequest(owner, "GET", "/status", "").second
    ).getJSONObject("reported").getInt("brightness")

    private fun pairDevice(payload: PairingPayload, phone: DeviceIdentity) {
        val request = Pairing.request(payload, phone, "test phone")
        val pairBody = JSONObject()
            .put("unit_id", request.unitId)
            .put("name", request.name)
            .put("sign_key", request.phoneSignKey)
            .put("seal_key", request.phoneSealKey)
            .put("timestamp", request.timestamp)
            .put("proof", request.proof)
        val response = client.newCall(
            Request.Builder()
                .url("$baseUrl/pair")
                .post(pairBody.toString().toByteArray().toRequestBody("application/json".toMediaType()))
                .build()
        ).execute()
        response.use { assertEquals(200, it.code) }
    }

    private fun signedRequest(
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
}
