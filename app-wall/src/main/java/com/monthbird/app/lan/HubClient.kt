package com.monthbird.app.lan

import android.content.Context
import com.monthbird.app.control.WallDevice
import com.monthbird.app.pairing.RequestAuth
import com.monthbird.app.pairing.SealedEnvelope
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import java.util.concurrent.TimeUnit

/**
 * One signed, sealed round trip against a hub.
 *
 * Extracted from `ControlViewModel` because a mirror screen needs exactly the
 * same thing, and two copies of the protocol would drift in the way that is
 * hardest to notice: one would keep working against an older hub while the other
 * started failing, and the failure would look like a wall problem rather than a
 * client problem.
 *
 * What this class owns, and nothing else does:
 *
 *  - **Signing.** Every request carries the device fingerprint, a timestamp, a
 *    nonce and a signature over those plus the body hash. Signatures cover the
 *    bytes on the wire.
 *  - **Sealing.** A POST body is encrypted for the hub before it is signed, so
 *    the signature is over ciphertext and a proxy cannot alter either.
 *  - **Opening the reply.** A sealed response is opened before verification
 *    fails, because the hub seals error bodies too and a 409 carries the
 *    revision the caller must read.
 *  - **Verifying the hub.** The reply signature is checked against the pinned
 *    identity, so a mirror cannot be fed a frame by an impostor at the same
 *    address.
 *
 * Deliberately not here: retry, backoff, caching and "what a tap means". Those
 * are policy, they differ between a controller and a mirror, and they are tested
 * without a network in `MirrorPolicy`.
 */
class HubClient(
    private val context: Context,
    private val device: WallDevice,
    connectTimeoutSeconds: Long = 5,
    readTimeoutSeconds: Long = 10,
) {

    companion object {
        val PROTO: MediaType = "application/x-protobuf".toMediaType()

        /** A tap's scene identity travels as a header, never inside the body. */
        const val SCENE_HEADER = "X-MB-Scene"
    }

    /** Non-2xx reply; the hub's error text is already unsealed. */
    class Failure(val code: Int, val body: ByteArray) : Exception("HTTP $code")

    private val http = OkHttpClient.Builder()
        .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
        .build()

    /** A GET whose reply is protobuf, JSON or an image, depending on the path. */
    suspend fun get(
        path: String,
        accept: String = PROTO.toString(),
        sealedReply: Boolean = true,
        onResponse: ((okhttp3.Response) -> Unit)? = null,
    ): ByteArray = call("GET", path, ByteArray(0), PROTO, accept, sealedReply, onResponse)

    /** A POST with a protobuf body. */
    suspend fun post(
        path: String,
        body: ByteArray,
        contentType: MediaType = PROTO,
        sealedReply: Boolean = true,
    ): ByteArray = call("POST", path, body, contentType, PROTO.toString(), sealedReply, null)

    private suspend fun call(
        method: String,
        path: String,
        body: ByteArray,
        contentType: MediaType,
        accept: String,
        sealedReply: Boolean,
        onResponse: ((okhttp3.Response) -> Unit)?,
    ): ByteArray {
        val builder = Request.Builder().url(device.address.url(path))
        // Query params are pagination hints; sign and seal the path alone, or a
        // `?since=` that the hub normalises differently would break the
        // signature's context string.
        val signedPath = path.substringBefore('?')
        val identity = com.monthbird.app.data.SettingsStore.get(context).identity()
        val fingerprint = identity.publicIdentity().fingerprint()
        val sealable = !device.wallSealKey.isNullOrBlank() && path != "/pair"

        // Sign the bytes that travel: seal first, then sign the envelope.
        var wireBody = body
        if (sealable && sealedReply && method == "POST" && path != "/photo") {
            val recipient = com.monthbird.app.crypto.PublicIdentity(
                device.wallSignKey.orEmpty(), device.wallSealKey.orEmpty(),
            )
            val cipher = identity.seal(
                recipient, body,
                SealedEnvelope.requestContext(method, signedPath, fingerprint),
            )
            wireBody = SealedEnvelope.wrap(cipher).toByteArray(Charsets.UTF_8)
        }

        val signed = RequestAuth.sign(identity, method, signedPath, wireBody)
        builder.addHeader("X-MB-FP", signed.fingerprint)
        builder.addHeader("X-MB-TS", signed.timestamp.toString())
        builder.addHeader("X-MB-NONCE", signed.nonce)
        builder.addHeader("X-MB-SIG", signed.signature)
        if (sealable && sealedReply) builder.addHeader(SealedEnvelope.HEADER, "1")
        builder.header("Accept", accept)

        if (method == "GET") {
            builder.get()
        } else {
            builder.method(method, wireBody.toRequestBody(contentType))
        }

        http.newCall(builder.build()).execute().use { resp ->
            onResponse?.invoke(resp)
            // Bytes, not text: a page may be protobuf and decoding it to a String
            // corrupts it irreversibly.
            val raw = resp.body?.bytes() ?: ByteArray(0)
            val plain = if (resp.header(SealedEnvelope.HEADER) == "1") {
                val cipher = SealedEnvelope.ciphertext(String(raw, Charsets.UTF_8))
                    ?: error("sealed response malformed")
                identity.open(
                    cipher,
                    SealedEnvelope.responseContext(method, signedPath, fingerprint),
                ) ?: error("cannot open sealed response")
            } else raw
            if (!verifyHub(resp, plain, signed.nonce)) error("hub signature invalid")
            if (!resp.isSuccessful) throw Failure(resp.code, plain)
            return plain
        }
    }

    /**
     * Verifies the hub's reply against the pinned identity.
     *
     * An unpaired device has nothing to verify against, which is the legacy case
     * and is accepted. A paired one that fails this check is not talking to the
     * hub it paired with — refusing is the whole reason the keys are pinned.
     */
    private fun verifyHub(response: okhttp3.Response, body: ByteArray, nonce: String): Boolean {
        val signKey = device.wallSignKey ?: return true
        val sealKey = device.wallSealKey ?: return true
        val timestamp = response.header("X-MB-WALL-TS")?.toLongOrNull() ?: return false
        val signature = response.header("X-MB-WALL-SIG") ?: return false
        val now = System.currentTimeMillis() / 1000
        if (!RequestAuth.isFresh(timestamp, now)) return false
        val digest = RequestAuth.bodyHash(body)
        val payload = "$timestamp\n$nonce\n$digest".toByteArray(Charsets.UTF_8)
        val bytes = runCatching { java.util.Base64.getUrlDecoder().decode(signature) }.getOrNull()
            ?: return false
        return com.monthbird.app.crypto.DeviceIdentity.verifyWith(
            com.monthbird.app.crypto.PublicIdentity(signKey, sealKey),
            payload,
            bytes,
        )
    }
}
