package com.monthbird.app.pairing

import com.monthbird.app.crypto.PublicIdentity
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * QR payload for first contact.
 *
 * The wall's public identity and a one-time pairing secret travel out of band
 * in the QR code; the phone proves it saw the secret with [PairingProof] when
 * it posts its own public identity. No certificate authority is involved.
 */
data class PairingPayload(
    val unitId: String,
    val host: String,
    val port: Int,
    val wallSignKey: String,
    val wallSealKey: String,
    /** Random 16-byte secret, base64url without padding. */
    val secret: String,
) {
    fun wallIdentity(): PublicIdentity = PublicIdentity(wallSignKey, wallSealKey)

    fun secretBytes(): ByteArray = Base64.getUrlDecoder().decode(secret)

    fun encode(): String = buildString {
        append(PREFIX)
        append("v=").append(VERSION)
        append("&id=").append(enc(unitId))
        append("&host=").append(enc(host))
        append("&port=").append(port)
        append("&sig=").append(enc(wallSignKey))
        append("&seal=").append(enc(wallSealKey))
        append("&s=").append(enc(secret))
    }

    companion object {
        const val PREFIX = "monthbird://pair?"
        const val VERSION = 1
        const val SECRET_BYTES = 16

        fun newSecret(): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(
                ByteArray(SECRET_BYTES).also { java.security.SecureRandom().nextBytes(it) }
            )

        /** New-format payload; null for legacy `host`/`port`-only codes. */
        fun parse(raw: String): PairingPayload? {
            if (!raw.startsWith(PREFIX)) return null
            val params = raw.removePrefix(PREFIX)
                .split('&')
                .mapNotNull {
                    val i = it.indexOf('=')
                    if (i <= 0) null else it.substring(0, i) to dec(it.substring(i + 1))
                }
                .toMap()
            if (params["v"]?.toIntOrNull() != VERSION) return null
            val unitId = params["id"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val host = params["host"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val port = params["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val sign = params["sig"]?.takeIf { it.isNotEmpty() } ?: return null
            val seal = params["seal"]?.takeIf { it.isNotEmpty() } ?: return null
            val secret = params["s"]?.takeIf { it.isNotEmpty() } ?: return null
            if (runCatching { Base64.getUrlDecoder().decode(secret) }.getOrNull()?.size != SECRET_BYTES) {
                return null
            }
            return PairingPayload(unitId, host, port, sign, seal, secret)
        }

        private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
        private fun dec(value: String): String = URLDecoder.decode(value, "UTF-8")
    }
}

/** Proof that the phone saw the one-time secret from the QR code. */
object PairingProof {
    /** Binds the unit, both identities and a timestamp so it cannot be replayed. */
    fun compute(
        secret: ByteArray,
        unitId: String,
        phone: PublicIdentity,
        wall: PublicIdentity,
        timestampSeconds: Long,
    ): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret, "HmacSHA256"))
        val transcript = buildString {
            append(unitId).append('\n')
            append(phone.fingerprint()).append('\n')
            append(wall.fingerprint()).append('\n')
            append(timestampSeconds)
        }
        return Base64.getUrlEncoder().withoutPadding()
            .encodeToString(mac.doFinal(transcript.toByteArray(Charsets.UTF_8)))
    }

    fun matches(expected: String, provided: String): Boolean =
        MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), provided.toByteArray(Charsets.UTF_8))
}
