package com.monthbird.app.lan

import com.google.protobuf.Message
import com.monthbird.app.crypto.DeviceIdentity
import com.monthbird.app.pairing.RequestAuth
import dcc.v0.HubApi
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

/**
 * Test-side LAN client.
 *
 * The hub speaks one schema now, so a test that wants to exercise an endpoint
 * builds the generated request message — the same class the app uses. Writing
 * JSON by hand in a test would be a second definition of the wire format, which
 * is exactly what this migration removed.
 */
class LanTestClient(
    private val baseUrl: String,
    private val client: OkHttpClient = OkHttpClient(),
) {
    private val proto = "application/x-protobuf".toMediaType()

    /** A signed GET, returning status and raw bytes. */
    fun get(phone: DeviceIdentity, path: String, accept: String = PROTO): Pair<Int, ByteArray> =
        send(phone, "GET", path, ByteArray(0), accept)

    /** A signed POST of a generated request message. */
    fun post(
        phone: DeviceIdentity,
        path: String,
        message: Message,
        accept: String = PROTO,
    ): Pair<Int, ByteArray> = send(phone, "POST", path, message.toByteArray(), accept)

    /**
     * A POST whose gate context is filled in for the caller.
     *
     * Tests care about the operation, not the idempotency key, so the helper
     * stamps a fresh one unless the test supplied its own.
     */
    fun postGated(
        phone: DeviceIdentity,
        path: String,
        baseRev: Long = 0L,
        build: (HubApi.WriteContext) -> Message,
    ): Pair<Int, ByteArray> {
        val context = HubApi.WriteContext.newBuilder()
            .setOpId(UUID.randomUUID().toString())
            .setBaseRev(baseRev)
            .build()
        return post(phone, path, build(context))
    }

    private fun send(
        phone: DeviceIdentity,
        method: String,
        path: String,
        body: ByteArray,
        accept: String,
    ): Pair<Int, ByteArray> {
        val signedPath = path.substringBefore('?')
        val signed = RequestAuth.sign(phone, method, signedPath, body)
        val builder = Request.Builder().url("$baseUrl$path")
            .addHeader("X-MB-FP", signed.fingerprint)
            .addHeader("X-MB-TS", signed.timestamp.toString())
            .addHeader("X-MB-NONCE", signed.nonce)
            .addHeader("X-MB-SIG", signed.signature)
            .addHeader("Accept", accept)
        if (method == "GET") {
            builder.get()
        } else {
            builder.post(body.toRequestBody(proto))
        }
        return client.newCall(builder.build()).execute().use { resp ->
            resp.code to (resp.body?.bytes() ?: ByteArray(0))
        }
    }

    companion object {
        /** Ask for the schema's JSON rendering; only tests read it. */
        const val JSON = "application/json"
        const val PROTO = "application/x-protobuf"

        fun HubApi.HubError.messageOf(bytes: ByteArray): String =
            runCatching { HubApi.HubError.parseFrom(bytes).message }.getOrDefault("")
    }
}
