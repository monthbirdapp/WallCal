package com.monthbird.app.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceIdentityTest {

    @Test
    fun signatureRoundTrip() {
        val wall = DeviceIdentity.generate()
        val data = "pair|unit-1|42".toByteArray()
        val sig = wall.sign(data)
        assertTrue(wall.verify(wall.publicIdentity(), data, sig))
    }

    @Test
    fun signatureRejectsTamperedDataAndWrongKey() {
        val wall = DeviceIdentity.generate()
        val other = DeviceIdentity.generate()
        val data = "payload".toByteArray()
        val sig = wall.sign(data)
        assertFalse(wall.verify(wall.publicIdentity(), "payload!".toByteArray(), sig))
        assertFalse(wall.verify(other.publicIdentity(), data, sig))
    }

    @Test
    fun sealedPayloadOnlyOpensOnRecipient() {
        val wall = DeviceIdentity.generate()
        val phone = DeviceIdentity.generate()
        val plain = "hello wall".toByteArray()
        val sealed = phone.seal(wall.publicIdentity(), plain)
        assertArrayEquals(plain, wall.open(sealed))
        assertNull(phone.open(sealed))
    }

    @Test
    fun sealedPayloadRejectsTampering() {
        val wall = DeviceIdentity.generate()
        val sealed = DeviceIdentity.generate().seal(wall.publicIdentity(), "x".toByteArray())
        sealed[sealed.lastIndex] = (sealed.last().toInt() xor 0xff).toByte()
        assertNull(wall.open(sealed))
    }

    @Test
    fun contextInfoMustMatch() {
        val wall = DeviceIdentity.generate()
        val sealed = DeviceIdentity.generate().seal(wall.publicIdentity(), "x".toByteArray(), "ctx-a".toByteArray())
        assertNull(wall.open(sealed, "ctx-b".toByteArray()))
        assertArrayEquals("x".toByteArray(), wall.open(sealed, "ctx-a".toByteArray()))
    }

    @Test
    fun publicIdentityEncodingIsStableAndRestorable() {
        val wall = DeviceIdentity.generate()
        val pub = wall.publicIdentity()
        val decoded = PublicIdentity.decode(pub.encode())
        assertEquals(pub, decoded)
        assertEquals(pub.fingerprint(), decoded!!.fingerprint())
        assertEquals(32, pub.fingerprint().length)
    }

    @Test
    fun restoredIdentitySignsForTheSameFingerprint() {
        val original = DeviceIdentity.generate()
        val (sign, seal) = original.exportPrivate()
        val restored = DeviceIdentity.restore(sign, seal)
        assertEquals(original.publicIdentity().fingerprint(), restored.publicIdentity().fingerprint())
        val data = "same device".toByteArray()
        assertTrue(restored.verify(original.publicIdentity(), data, original.sign(data)))
    }

    @Test
    fun differentDevicesHaveDifferentFingerprints() {
        assertNotEquals(
            DeviceIdentity.generate().publicIdentity().fingerprint(),
            DeviceIdentity.generate().publicIdentity().fingerprint(),
        )
    }
}
