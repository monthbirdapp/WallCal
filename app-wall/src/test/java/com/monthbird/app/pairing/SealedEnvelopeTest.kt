package com.monthbird.app.pairing

import com.monthbird.app.crypto.DeviceIdentity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SealedEnvelopeTest {

    @Test
    fun roundTripBindsDirectionMethodAndPath() {
        val wall = DeviceIdentity.generate()
        val phone = DeviceIdentity.generate()
        val plain = """{"ok":true}""".toByteArray()

        val ctx = SealedEnvelope.requestContext("POST", "/settings", "fp1")
        val envelope = SealedEnvelope.wrap(wall.seal(phone.publicIdentity(), plain, ctx))
        assertTrue(SealedEnvelope.isEnvelope(envelope))

        val cipher = SealedEnvelope.ciphertext(envelope)
        assertNotNull(cipher)
        assertArrayEquals(plain, phone.open(cipher!!, ctx))

        // A different endpoint or direction must not decrypt.
        assertNull(
            phone.open(cipher, SealedEnvelope.requestContext("POST", "/feeds", "fp1"))
        )
        assertNull(
            phone.open(cipher, SealedEnvelope.responseContext("POST", "/settings", "fp1"))
        )
        // Nor can a third device open it.
        assertNull(DeviceIdentity.generate().open(cipher, ctx))
    }

    @Test
    fun tamperedEnvelopeIsNotAnEnvelope() {
        assertFalse(SealedEnvelope.isEnvelope("{}"))
        assertFalse(SealedEnvelope.isEnvelope("not json"))
        assertNull(SealedEnvelope.ciphertext("{}"))
        assertNull(SealedEnvelope.ciphertext("{\"mb_sealed\":\"???\"}"))
    }
}
