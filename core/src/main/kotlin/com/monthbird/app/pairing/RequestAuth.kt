package com.monthbird.app.pairing

import com.monthbird.app.crypto.DeviceIdentity
import com.monthbird.app.crypto.PublicIdentity
import java.security.MessageDigest
import java.util.Base64

/** Headers a paired controller sends with every request. */
data class SignedRequest(
    val fingerprint: String,
    val timestamp: Long,
    val nonce: String,
    val signature: String,
)

/**
 * Request-level mutual authentication: the controller signs
 * `method + path + timestamp + nonce + body hash` with its paired key and the
 * wall checks it against the stored public key. Freshness and replay checks
 * live in [ReplayGuard] so the HTTP layer stays simple.
 */
object RequestAuth {
    const val MAX_SKEW_SECONDS = 300L
    const val NONCE_BYTES = 16

    fun newNonce(): String =
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(NONCE_BYTES).also { java.security.SecureRandom().nextBytes(it) })

    fun bodyHash(body: ByteArray): String =
        com.monthbird.app.crypto.Hex.encode(
            MessageDigest.getInstance("SHA-256").digest(body)
        )

    fun canonical(
        method: String,
        path: String,
        timestamp: Long,
        nonce: String,
        bodyHash: String,
    ): ByteArray = buildString {
        append(method.uppercase()).append('\n')
        append(path).append('\n')
        append(timestamp).append('\n')
        append(nonce).append('\n')
        append(bodyHash)
    }.toByteArray(Charsets.UTF_8)

    fun sign(
        identity: DeviceIdentity,
        method: String,
        path: String,
        body: ByteArray,
        timestamp: Long = System.currentTimeMillis() / 1000,
        nonce: String = newNonce(),
    ): SignedRequest {
        val payload = canonical(method, path, timestamp, nonce, bodyHash(body))
        return SignedRequest(
            fingerprint = identity.publicIdentity().fingerprint(),
            timestamp = timestamp,
            nonce = nonce,
            signature = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(identity.sign(payload)),
        )
    }

    fun verify(
        peer: PublicIdentity,
        method: String,
        path: String,
        body: ByteArray,
        request: SignedRequest,
        nowSeconds: Long = System.currentTimeMillis() / 1000,
    ): Boolean {
        if (request.fingerprint != peer.fingerprint()) return false
        if (!isFresh(request.timestamp, nowSeconds)) return false
        val payload = canonical(method, path, request.timestamp, request.nonce, bodyHash(body))
        val signature = runCatching {
            Base64.getUrlDecoder().decode(request.signature)
        }.getOrNull() ?: return false
        return DeviceIdentity.verifyWith(peer, payload, signature)
    }

    fun isFresh(timestamp: Long, nowSeconds: Long): Boolean =
        kotlin.math.abs(nowSeconds - timestamp) <= MAX_SKEW_SECONDS
}

/**
 * Bounded replay cache: a nonce is accepted once per fingerprint inside the
 * freshness window. Kept small and pruned on every call.
 */
class ReplayGuard(
    private val windowSeconds: Long = RequestAuth.MAX_SKEW_SECONDS,
) {
    private val seen = HashMap<String, Long>()

    @Synchronized
    fun accept(fingerprint: String, nonce: String, nowSeconds: Long): Boolean {
        if (nonce.isEmpty()) return false
        seen.entries.removeAll { it.value < nowSeconds }
        val key = "$fingerprint:$nonce"
        if (seen.containsKey(key)) return false
        seen[key] = nowSeconds + windowSeconds
        return true
    }
}
