package com.monthbird.app.crypto

import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.PublicKeySign
import com.google.crypto.tink.PublicKeyVerify
import com.google.crypto.tink.config.TinkConfig
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.hybrid.HybridKeyTemplates
import com.google.crypto.tink.signature.SignatureKeyTemplates
import java.security.MessageDigest
import java.util.Base64

/**
 * A device's public identity: one Ed25519 key for signatures and one ECIES
 * P-256 keyset for sealing payloads. Both are serialized Tink public keysets,
 * so the peer only needs this value (no CA, no certificate chain).
 */
data class PublicIdentity(val signKey: String, val sealKey: String) {

    /** Stable short identifier derived from both public keys. */
    fun fingerprint(): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$signKey\n$sealKey".toByteArray(Charsets.UTF_8))
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }

    fun encode(): String = "$signKey.$sealKey"

    companion object {
        fun decode(raw: String): PublicIdentity? {
            val i = raw.indexOf('.')
            if (i <= 0 || i == raw.lastIndex) return null
            val sign = raw.substring(0, i)
            val seal = raw.substring(i + 1)
            if (sign.isEmpty() || seal.isEmpty()) return null
            return PublicIdentity(sign, seal)
        }
    }
}

/**
 * Long-lived key material for one device. Kept as serialized Tink keysets;
 * [com.monthbird.app.crypto.DeviceIdentity.generate] creates a fresh identity
 * and the caller is responsible for storing the private strings securely
 * (Android Keystore wrapping in the app layer).
 */
class DeviceIdentity private constructor(
    private val signPrivateKey: String,
    private val sealPrivateKey: String,
) {
    private val signHandle: KeysetHandle by lazy {
        TinkProtoKeysetFormat.parseKeyset(b64d(signPrivateKey), InsecureSecretKeyAccess.get())
    }

    private val sealHandle: KeysetHandle by lazy {
        TinkProtoKeysetFormat.parseKeyset(b64d(sealPrivateKey), InsecureSecretKeyAccess.get())
    }

    fun publicIdentity(): PublicIdentity = PublicIdentity(
        signKey = b64e(TinkProtoKeysetFormat.serializeKeysetWithoutSecret(signHandle.publicKeysetHandle)),
        sealKey = b64e(TinkProtoKeysetFormat.serializeKeysetWithoutSecret(sealHandle.publicKeysetHandle)),
    )

    fun sign(data: ByteArray): ByteArray =
        signHandle.getPrimitive(PublicKeySign::class.java).sign(data)

    fun verify(sender: PublicIdentity, data: ByteArray, signature: ByteArray): Boolean = runCatching {
        publicHandle(sender.signKey).getPrimitive(PublicKeyVerify::class.java).verify(signature, data)
        true
    }.getOrDefault(false)

    /** Encrypts to [recipient]; the output carries an ephemeral key. */
    fun seal(recipient: PublicIdentity, plaintext: ByteArray, context: ByteArray = ByteArray(0)): ByteArray =
        publicHandle(recipient.sealKey).getPrimitive(HybridEncrypt::class.java)
            .encrypt(plaintext, context)

    /** Decrypts a payload sealed to this identity; null when it is not for us. */
    fun open(ciphertext: ByteArray, context: ByteArray = ByteArray(0)): ByteArray? = runCatching {
        sealHandle.getPrimitive(HybridDecrypt::class.java).decrypt(ciphertext, context)
    }.getOrNull()

    /** Serialized private keysets for storage; treat as secret. */
    fun exportPrivate(): Pair<String, String> = signPrivateKey to sealPrivateKey

    companion object {
        init {
            TinkConfig.register()
        }

        fun generate(): DeviceIdentity {
            val sign = KeysetHandle.generateNew(SignatureKeyTemplates.ED25519)
            val seal = KeysetHandle.generateNew(HybridKeyTemplates.ECIES_P256_HKDF_HMAC_SHA256_AES128_GCM)
            return DeviceIdentity(
                signPrivateKey = b64e(TinkProtoKeysetFormat.serializeKeyset(sign, InsecureSecretKeyAccess.get())),
                sealPrivateKey = b64e(TinkProtoKeysetFormat.serializeKeyset(seal, InsecureSecretKeyAccess.get())),
            )
        }

        fun restore(signPrivateKey: String, sealPrivateKey: String): DeviceIdentity =
            DeviceIdentity(signPrivateKey, sealPrivateKey)

        /** Signature check against a public identity only (no private key needed). */
        fun verifyWith(peer: PublicIdentity, data: ByteArray, signature: ByteArray): Boolean =
            runCatching {
                publicHandle(peer.signKey).getPrimitive(PublicKeyVerify::class.java)
                    .verify(signature, data)
                true
            }.getOrDefault(false)

        private fun publicHandle(key: String): KeysetHandle =
            TinkProtoKeysetFormat.parseKeysetWithoutSecret(b64d(key))
    }
}

private fun b64e(bytes: ByteArray): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

private fun b64d(text: String): ByteArray =
    Base64.getUrlDecoder().decode(text)
