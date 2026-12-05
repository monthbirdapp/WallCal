package com.monthbird.app.hub.relay

import com.monthbird.app.crypto.DeviceIdentity
import com.monthbird.app.crypto.PublicIdentity
import com.monthbird.app.pairing.RequestAuth
import com.monthbird.app.pairing.SealedEnvelope
import com.monthbird.app.net.HubAddress
import java.net.HttpURLConnection
import java.net.URI

/**
 * Forwards to the parent exactly as a controller would, with this hub's identity.
 *
 * The sub-hub is a client of the parent: it signs each request, seals the body
 * and verifies the reply against the parent's pinned keys. Reusing the phone's
 * protocol rather than inventing a hub-to-hub one is deliberate — a second
 * protocol would need a second threat model, a second replay guard and a second
 * way to be wrong, and the parent would have to trust two kinds of caller.
 *
 * What this class does *not* do: retry, queue, or decide what to forward. A
 * failure is returned as a failure so the caller can serve a cached copy or
 * refuse a write; retrying inside here would make a WAN hiccup look like a slow
 * success and hide the staleness the client must be told about.
 */
class HttpRelayClient(
    private val identity: DeviceIdentity,
    /** Where the parent is, as a URL or host:port. */
    private val parent: HubAddress,
    private val parentSignKey: String,
    private val parentSealKey: String,
    private val connectTimeoutMs: Int = 4_000,
    private val readTimeoutMs: Int = 10_000,
) : RelayClient {

    @Volatile
    private var reachable: Boolean = false

    override fun isConfigured(): Boolean =
        parentSignKey.isNotBlank() && parentSealKey.isNotBlank()

    override fun parentReachable(): Boolean = reachable

    override fun send(request: RelayRequest): RelayResponse {
        if (!isConfigured()) return RelayResponse.Failed("no parent is paired", 0)
        val signedPath = request.path.substringBefore('?')
        val recipient = PublicIdentity(parentSignKey, parentSealKey)
        val fingerprint = identity.publicIdentity().fingerprint()

        // Seal first, then sign the envelope: the signature covers the bytes on
        // the wire, which is what the parent verifies.
        val sealable = request.method == "POST" && request.path != "/photo"
        val wire = if (sealable) {
            val cipher = identity.seal(
                recipient,
                request.body,
                SealedEnvelope.requestContext(request.method, signedPath, fingerprint),
            )
            SealedEnvelope.wrap(cipher).toByteArray(Charsets.UTF_8)
        } else request.body

        val signed = RequestAuth.sign(identity, request.method, signedPath, wire)
        return runCatching {
            val url = parent.url(request.path + request.query)
            val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = request.method
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("X-MB-FP", signed.fingerprint)
                setRequestProperty("X-MB-TS", signed.timestamp.toString())
                setRequestProperty("X-MB-NONCE", signed.nonce)
                setRequestProperty("X-MB-SIG", signed.signature)
                if (sealable) setRequestProperty(SealedEnvelope.HEADER, "1")
                // The caller's encoding, not ours: the answer is relayed
                // verbatim to that caller, and a JSON request behind a sub-hub
                // must not turn into protobuf on the way. Protobuf is the
                // fallback because it is what the app speaks.
                setRequestProperty(
                    "Accept",
                    request.headers["Accept"]?.takeIf { it.isNotBlank() }
                        ?: "application/x-protobuf",
                )
                if (request.method != "GET") {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/x-protobuf")
                }
            }
            if (request.method != "GET") conn.outputStream.use { it.write(wire) }

            val status = conn.responseCode
            val raw = (if (status < 400) conn.inputStream else conn.errorStream)
                ?.readBytes() ?: ByteArray(0)
            val sealedReply = conn.getHeaderField(SealedEnvelope.HEADER) == "1"
            val plain = if (sealedReply) {
                val cipher = SealedEnvelope.ciphertext(String(raw, Charsets.UTF_8))
                if (cipher == null) {
                    reachable = false
                    return RelayResponse.Failed("sealed reply malformed", status)
                }
                identity.open(
                    cipher,
                    SealedEnvelope.responseContext(request.method, signedPath, fingerprint),
                ) ?: run {
                    reachable = false
                    return RelayResponse.Failed("cannot open the parent's reply", status)
                }
            } else raw

            if (!verifyParent(conn, plain, signed.nonce)) {
                // Reaching *something* that cannot prove it is the parent is not
                // "reachable": a relay that trusts an impostor would serve a
                // household someone else's calendar.
                reachable = false
                return RelayResponse.Failed("parent signature invalid", status)
            }
            reachable = true
            RelayResponse.Ok(
                status = status,
                body = plain,
                contentType = conn.contentType ?: "application/x-protobuf",
                headers = emptyMap(),
            )
        }.getOrElse {
            reachable = false
            RelayResponse.Failed(it.message ?: it::class.simpleName ?: "unreachable")
        }
    }

    /** Same check a controller makes: a fresh timestamp and a valid signature. */
    private fun verifyParent(conn: HttpURLConnection, body: ByteArray, nonce: String): Boolean {
        val timestamp = conn.getHeaderField("X-MB-WALL-TS")?.toLongOrNull() ?: return false
        val signature = conn.getHeaderField("X-MB-WALL-SIG") ?: return false
        val now = System.currentTimeMillis() / 1000
        if (!RequestAuth.isFresh(timestamp, now)) return false
        val payload = "$timestamp\n$nonce\n${RequestAuth.bodyHash(body)}".toByteArray(Charsets.UTF_8)
        val bytes = runCatching { java.util.Base64.getUrlDecoder().decode(signature) }.getOrNull()
            ?: return false
        return DeviceIdentity.verifyWith(
            PublicIdentity(parentSignKey, parentSealKey), payload, bytes,
        )
    }
}
