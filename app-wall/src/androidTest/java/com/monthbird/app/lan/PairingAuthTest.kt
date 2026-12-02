package com.monthbird.app.lan

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.monthbird.app.crypto.DeviceIdentity
import com.monthbird.app.control.ControlViewModel
import com.monthbird.app.data.SettingsStore
import com.monthbird.app.pairing.Pairing
import com.monthbird.app.pairing.PairingPayload
import com.monthbird.app.pairing.RequestAuth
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
        runBlocking { settings.clearPairing() }
        server = ControlServer(context, scope, port)
        server.start()
    }

    @After
    fun tearDown() {
        server.stop()
        runBlocking { settings.clearPairing() }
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

    private fun waitUntil(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        assertTrue("condition not met within ${timeoutMs}ms", condition())
    }

    @Test
    fun pairThenSignedRequestWorksAndReplayIsRejected() {        val wall = runBlocking { settings.identity() }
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
