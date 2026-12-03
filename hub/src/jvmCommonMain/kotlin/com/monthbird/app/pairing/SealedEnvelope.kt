package com.monthbird.app.pairing

import org.json.JSONObject
import java.util.Base64

/**
 * Sealed transport envelope: `{"mb_sealed":"<b64url ciphertext>"}`.
 *
 * Request and response bodies are encrypted with the recipient's public seal
 * key (ECIES via Tink), so a LAN sniffer or a relay sees only ciphertext. The
 * envelope is the outer body the signature covers; the plaintext inside is
 * what authors and verifies the semantic content.
 *
 * The AEAD associated data binds direction, method, path and sender
 * fingerprint, so a captured envelope cannot be replayed to another endpoint
 * or reflected back as a response.
 */
object SealedEnvelope {
    /** Request header that asks for (and marks) a sealed response. */
    const val HEADER = "X-MB-SEALED"
    const val KEY = "mb_sealed"

    fun requestContext(method: String, path: String, fingerprint: String): ByteArray =
        context("req", method, path, fingerprint)

    fun responseContext(method: String, path: String, fingerprint: String): ByteArray =
        context("res", method, path, fingerprint)

    private fun context(
        direction: String,
        method: String,
        path: String,
        fingerprint: String,
    ): ByteArray = "mb-sealed-v1|$direction|${method.uppercase()}|$path|$fingerprint"
        .toByteArray(Charsets.UTF_8)

    fun wrap(ciphertext: ByteArray): String =
        JSONObject().put(KEY, encode(ciphertext)).toString()

    fun isEnvelope(text: String): Boolean =
        runCatching { JSONObject(text).optString(KEY).isNotEmpty() }.getOrDefault(false)

    /** Ciphertext bytes from an envelope; null when the text is not one. */
    fun ciphertext(text: String): ByteArray? = runCatching {
        val raw = JSONObject(text).optString(KEY)
        if (raw.isEmpty()) null else Base64.getUrlDecoder().decode(raw)
    }.getOrNull()

    private fun encode(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
