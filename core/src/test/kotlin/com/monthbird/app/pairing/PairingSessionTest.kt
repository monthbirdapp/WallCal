package com.monthbird.app.pairing

import com.monthbird.app.crypto.DeviceIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingSessionTest {

    private val wallDevice = DeviceIdentity.generate()
    private val phoneDevice = DeviceIdentity.generate()
    private val payload = PairingPayload(
        unitId = "unit-42",
        host = "192.168.1.20",
        port = 8734,
        wallSignKey = wallDevice.publicIdentity().signKey,
        wallSealKey = wallDevice.publicIdentity().sealKey,
        secret = PairingPayload.newSecret(),
    )
    private val now = 1_700_000_000L

    @Test
    fun happyPathPairsBothSides() {
        val request = Pairing.request(payload, phoneDevice, "  Ada's phone  ", now)
        val controller = Pairing.verify(payload, wallDevice, request, now)
        assertNotNull(controller)
        assertEquals(phoneDevice.publicIdentity().fingerprint(), controller!!.fingerprint)
        assertEquals("Ada's phone", controller.name)
        assertEquals(phoneDevice.publicIdentity(), controller.publicIdentity())
    }

    @Test
    fun rejectsStaleOrFutureRequests() {
        val request = Pairing.request(payload, phoneDevice, "phone", now)
        assertNull(Pairing.verify(payload, wallDevice, request, now + 301))
        assertNull(Pairing.verify(payload, wallDevice, request, now - 301))
    }

    @Test
    fun rejectsWrongUnitSecretOrWall() {
        val request = Pairing.request(payload, phoneDevice, "phone", now)
        assertNull(Pairing.verify(payload.copy(unitId = "unit-43"), wallDevice, request, now))
        assertNull(
            Pairing.verify(
                payload.copy(secret = PairingPayload.newSecret()),
                wallDevice,
                request,
                now,
            )
        )
        assertNull(Pairing.verify(payload, DeviceIdentity.generate(), request, now))
    }

    @Test
    fun rejectsTamperedPhoneIdentity() {
        val request = Pairing.request(payload, phoneDevice, "phone", now)
        val swapped = request.copy(phoneSignKey = DeviceIdentity.generate().publicIdentity().signKey)
        assertNull(Pairing.verify(payload, wallDevice, swapped, now))
    }

    @Test
    fun signedRequestVerifiesAndRejectsTampering() {
        val phone = phoneDevice.publicIdentity()
        val body = """{"add":"x"}""".toByteArray()
        val signed = RequestAuth.sign(phoneDevice, "POST", "/events", body, now, "nonce-1")

        assertTrue(RequestAuth.verify(phone, "POST", "/events", body, signed, now + 5))
        assertFalse(RequestAuth.verify(phone, "POST", "/events", body + '!'.code.toByte(), signed, now + 5))
        assertFalse(RequestAuth.verify(phone, "GET", "/events", body, signed, now + 5))
        assertFalse(RequestAuth.verify(phone, "POST", "/events", body, signed, now + 301))
        assertFalse(
            RequestAuth.verify(
                phone,
                "POST",
                "/events",
                body,
                signed.copy(signature = signed.signature.dropLast(2) + "AA"),
                now + 5,
            )
        )
    }

    @Test
    fun replayGuardRejectsSecondUseOfSameNonce() {
        val guard = ReplayGuard()
        assertTrue(guard.accept("fp", "n1", now))
        assertFalse(guard.accept("fp", "n1", now + 1))
        assertTrue(guard.accept("fp", "n2", now + 1))
        assertTrue(guard.accept("other-fp", "n1", now + 1))
        // Once the window passes the nonce is forgotten.
        assertTrue(guard.accept("fp", "n1", now + 400))
    }
}
