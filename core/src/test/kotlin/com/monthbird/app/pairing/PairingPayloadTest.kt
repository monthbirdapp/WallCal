package com.monthbird.app.pairing

import com.monthbird.app.crypto.DeviceIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingPayloadTest {

    private fun payload(): PairingPayload {
        val wall = DeviceIdentity.generate().publicIdentity()
        return PairingPayload(
            unitId = "unit-abc",
            host = "192.168.1.20",
            port = 8734,
            wallSignKey = wall.signKey,
            wallSealKey = wall.sealKey,
            secret = PairingPayload.newSecret(),
        )
    }

    @Test
    fun encodeParseRoundTrip() {
        val original = payload()
        val parsed = PairingPayload.parse(original.encode())
        assertEquals(original, parsed)
        assertEquals(original.wallIdentity().fingerprint(), parsed!!.wallIdentity().fingerprint())
    }

    @Test
    fun legacyHostPortCodeIsNotANewPayload() {
        assertNull(PairingPayload.parse("monthbird://pair?host=192.168.1.20&port=8734"))
    }

    @Test
    fun rejectsWrongVersionOrMissingFields() {
        val encoded = payload().encode()
        assertNull(PairingPayload.parse(encoded.replace("v=1", "v=2")))
        assertNull(PairingPayload.parse(encoded.replace("&id=unit-abc", "")))
        assertNull(PairingPayload.parse(encoded.replace("&port=8734", "&port=0")))
        assertNull(PairingPayload.parse(encoded.replace("&s=", "&s=bad")))
        assertNull(PairingPayload.parse("https://example.com"))
    }

    @Test
    fun secretIsSixteenBytes() {
        assertEquals(PairingPayload.SECRET_BYTES, payload().secretBytes().size)
        assertFalse(payload().secret == payload().secret)
    }

    @Test
    fun proofMatchesOnlyWithSameTranscriptAndSecret() {
        val wall = DeviceIdentity.generate().publicIdentity()
        val phone = DeviceIdentity.generate().publicIdentity()
        val secret = payload().secretBytes()
        val proof = PairingProof.compute(secret, "unit-abc", phone, wall, 1_700_000_000)

        assertTrue(PairingProof.matches(
            proof,
            PairingProof.compute(secret, "unit-abc", phone, wall, 1_700_000_000),
        ))
        assertFalse(PairingProof.matches(
            proof,
            PairingProof.compute(secret, "unit-abc", phone, wall, 1_700_000_001),
        ))
        assertFalse(PairingProof.matches(
            proof,
            PairingProof.compute(payload().secretBytes(), "unit-abc", phone, wall, 1_700_000_000),
        ))
        assertFalse(PairingProof.matches(
            proof,
            PairingProof.compute(secret, "unit-other", phone, wall, 1_700_000_000),
        ))
    }
}
