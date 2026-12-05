package com.monthbird.app.hub

import com.monthbird.app.crypto.DeviceIdentity
import com.monthbird.app.hub.host.HeadlessHub
import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.pairing.PairedController
import com.monthbird.app.pairing.RequestAuth
import dcc.v0.HubApi
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A signed request arriving through a reverse proxy with a path prefix.
 *
 * This is *the* failure a tunnelled hub has, and it cannot be caught by a
 * prefix-only test: the client signs the route it calls (`/status`), the proxy
 * forwards `/wall/status`, and the hub verifies whatever it is handed. If the
 * prefix is not stripped before verification, every request behind the tunnel
 * is a 401 while the same request on the LAN works — one of those bugs that
 * reads as "the tunnel is broken" and gets debugged at the wrong layer.
 *
 * The test therefore pairs a controller, signs for `/status`, sends it to
 * `/wall/status` with `X-Forwarded-Prefix: /wall`, and asserts it is accepted.
 */
class PrefixedSignedRequestTest {

    private lateinit var hub: HeadlessHub
    private lateinit var dir: File
    private lateinit var identity: DeviceIdentity
    private lateinit var controller: PairedController

    @BeforeTest
    fun start() {
        dir = File(System.getProperty("java.io.tmpdir"), "prefix-${UUID.randomUUID()}")
        hub = HeadlessHub(dir, 0).start()
        identity = DeviceIdentity.generate()
        controller = PairedController(
            fingerprint = identity.publicIdentity().fingerprint(),
            signKey = identity.publicIdentity().signKey,
            sealKey = identity.publicIdentity().sealKey,
            name = "phone",
            pairedAt = System.currentTimeMillis() / 1000,
            role = ControllerRole.OWNER,
        )
        // Pairing turns on authentication: with no controller the hub is in
        // bootstrap mode and would accept anything, which proves nothing.
        runBlocking { hub.store.addPairedController(controller) }
    }

    @AfterTest
    fun stop() {
        hub.stop()
        dir.deleteRecursively()
    }

    @Test
    fun aSignedRequestThroughAPrefixIsAccepted() {
        val (status, body) = get("/wall/status", signedPath = "/status", prefix = "/wall")
        assertEquals(200, status, "prefixed signed request should be accepted: $body")
    }

    @Test
    fun aSignedRequestWithoutThePrefixIsStillAccepted() {
        // The LAN path: no prefix, nothing stripped.
        val (status, _) = get("/status", signedPath = "/status", prefix = null)
        assertEquals(200, status)
    }

    @Test
    fun aRequestWhoseSignatureCoversAPrefixedPathIsRejected() {
        // Proves the previous test is not passing by accident: if a client
        // signed the public URL, the hub — which strips the prefix — would see
        // a signature over a different string and refuse it.
        val (status, _) = get("/wall/status", signedPath = "/wall/status", prefix = "/wall")
        assertTrue(status == 401 || status == 403, "expected a refusal, got $status")
    }

    @Test
    fun aWriteThroughAPrefixIsAccepted() {
        // A POST is unsealed before routing, and unsealing binds the path too.
        // A prefix that survives into the unseal context breaks writes the same
        // way it breaks reads, so it is worth its own case.
        val desire = HubApi.DesiredSettings.newBuilder().setSkin("mono").build()
        val body = HubApi.SettingsWrite.newBuilder().setDesired(desire).build().toByteArray()
        val (status, reply) = post("/wall/settings", "/settings", "/wall", body)
        assertEquals(200, status, "prefixed signed write should be accepted: $reply")
    }

    // ---- helpers -----------------------------------------------------------

    private fun signedHeaders(path: String, body: ByteArray): Map<String, String> {
        val signed = RequestAuth.sign(identity, "GET", path, body)
        return mapOf(
            "X-MB-FP" to signed.fingerprint,
            "X-MB-TS" to signed.timestamp.toString(),
            "X-MB-NONCE" to signed.nonce,
            "X-MB-SIG" to signed.signature,
        )
    }

    private fun get(
        urlPath: String,
        signedPath: String,
        prefix: String?,
    ): Pair<Int, String> {
        val conn = open(urlPath, "GET", prefix)
        signedHeaders(signedPath, ByteArray(0)).forEach(conn::setRequestProperty)
        val code = conn.responseCode
        val text = (if (code < 400) conn.inputStream else conn.errorStream)
            ?.readBytes()?.toString(Charsets.UTF_8).orEmpty()
        return code to text
    }

    private fun post(
        urlPath: String,
        signedPath: String,
        prefix: String?,
        body: ByteArray,
    ): Pair<Int, String> {
        val conn = open(urlPath, "POST", prefix)
        // Sign the *wire* bytes, which is the unsealed body here: the test sends
        // plaintext, and the hub only unseals when a SealedEnvelope wrapper is
        // present. Signing is over what travels.
        val signed = RequestAuth.sign(identity, "POST", signedPath, body)
        conn.setRequestProperty("X-MB-FP", signed.fingerprint)
        conn.setRequestProperty("X-MB-TS", signed.timestamp.toString())
        conn.setRequestProperty("X-MB-NONCE", signed.nonce)
        conn.setRequestProperty("X-MB-SIG", signed.signature)
        conn.setRequestProperty("Content-Type", "application/x-protobuf")
        conn.setRequestProperty("Accept", "application/x-protobuf")
        conn.doOutput = true
        conn.outputStream.use { it.write(body) }
        val code = conn.responseCode
        val text = (if (code < 400) conn.inputStream else conn.errorStream)
            ?.readBytes()?.toString(Charsets.UTF_8).orEmpty()
        return code to text
    }

    private fun open(path: String, method: String, prefix: String?): HttpURLConnection {
        val url = URI("http://127.0.0.1:${hub.boundPort}$path").toURL()
        return (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5_000
            readTimeout = 5_000
            if (prefix != null) setRequestProperty("X-Forwarded-Prefix", prefix)
        }
    }
}
