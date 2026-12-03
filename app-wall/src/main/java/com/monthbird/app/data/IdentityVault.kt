package com.monthbird.app.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Wraps the long-lived Tink keysets with a non-exportable Android Keystore key.
 *
 * Before this, `identity_sign` / `identity_seal` sat in DataStore as plain
 * text: safe from other apps, but readable by anything that can read the app's
 * files (root, a full backup, an unlocked ADB debug build). The Keystore key
 * never leaves secure hardware where the OEM provides it, so the stored blobs
 * are useless off-device.
 *
 * The wrapped value is `base64url(iv || ciphertext || tag)`; the IV is random
 * per write, so the same keyset never produces the same blob twice.
 */
class IdentityVault {

    companion object {
        private const val TAG = "MBIdentity"
        private const val KEY_ALIAS = "monthbird-identity-v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128

        /** True when the platform provides the Keystore this vault needs. */
        fun available(): Boolean = runCatching {
            KeyStore.getInstance("AndroidKeyStore").load(null)
            true
        }.getOrDefault(false)
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore",
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                // No user-auth requirement: the wall refreshes feeds and serves
                // the LAN socket while the screen is off.
                .setUserAuthenticationRequired(false)
                .build()
        )
        return generator.generateKey()
    }

    /** Encrypt one keyset string; throws when the Keystore is unusable. */
    fun wrap(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val blob = cipher.iv + ciphertext
        return Base64.encodeToString(blob, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    /** Decrypt a blob written by [wrap]; null when it cannot be opened. */
    fun unwrap(blob: String): String? = runCatching {
        val raw = Base64.decode(blob, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        if (raw.size <= IV_BYTES) return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            secretKey(),
            GCMParameterSpec(TAG_BITS, raw, 0, IV_BYTES),
        )
        String(cipher.doFinal(raw, IV_BYTES, raw.size - IV_BYTES), Charsets.UTF_8)
    }.onFailure { Log.w(TAG, "identity blob unreadable: ${it.javaClass.simpleName}") }
        .getOrNull()
}
