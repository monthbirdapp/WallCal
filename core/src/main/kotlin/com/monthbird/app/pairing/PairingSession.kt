package com.monthbird.app.pairing

import com.monthbird.app.crypto.DeviceIdentity
import com.monthbird.app.crypto.PublicIdentity

/**
 * A phone the wall has accepted. Stored by the wall and used to verify every
 * later request from that phone.
 */
data class PairedController(
    val fingerprint: String,
    val signKey: String,
    val sealKey: String,
    val name: String,
    val pairedAt: Long,
) {
    fun publicIdentity(): PublicIdentity = PublicIdentity(signKey, sealKey)
}

/** What the phone posts to `/pair` right after scanning the wall's QR code. */
data class PairingRequest(
    val unitId: String,
    val name: String,
    val phoneSignKey: String,
    val phoneSealKey: String,
    val timestamp: Long,
    val proof: String,
) {
    fun phoneIdentity(): PublicIdentity = PublicIdentity(phoneSignKey, phoneSealKey)

    companion object {
        const val MAX_NAME = 64
    }
}

/**
 * Stateless halves of the first-contact handshake. The wall's one-time secret
 * and public identity arrive in the QR code; the phone proves it saw them by
 * HMACing a transcript that binds both identities and a timestamp.
 */
object Pairing {

    fun request(
        payload: PairingPayload,
        phone: DeviceIdentity,
        name: String,
        timestamp: Long = System.currentTimeMillis() / 1000,
    ): PairingRequest {
        val phoneIdentity = phone.publicIdentity()
        return PairingRequest(
            unitId = payload.unitId,
            name = name.trim().take(PairingRequest.MAX_NAME).ifEmpty { "Phone" },
            phoneSignKey = phoneIdentity.signKey,
            phoneSealKey = phoneIdentity.sealKey,
            timestamp = timestamp,
            proof = PairingProof.compute(
                payload.secretBytes(),
                payload.unitId,
                phoneIdentity,
                payload.wallIdentity(),
                timestamp,
            ),
        )
    }

    /**
     * Wall side. Returns the controller record to persist, or null when the
     * unit, freshness or proof does not match. The caller rotates the pairing
     * secret after a successful call.
     */
    fun verify(
        payload: PairingPayload,
        wall: DeviceIdentity,
        request: PairingRequest,
        nowSeconds: Long = System.currentTimeMillis() / 1000,
    ): PairedController? {
        if (request.unitId != payload.unitId) return null
        if (kotlin.math.abs(nowSeconds - request.timestamp) > RequestAuth.MAX_SKEW_SECONDS) return null
        val phone = request.phoneIdentity()
        val expected = PairingProof.compute(
            payload.secretBytes(),
            payload.unitId,
            phone,
            wall.publicIdentity(),
            request.timestamp,
        )
        if (!PairingProof.matches(expected, request.proof)) return null
        return PairedController(
            fingerprint = phone.fingerprint(),
            signKey = phone.signKey,
            sealKey = phone.sealKey,
            name = request.name.take(PairingRequest.MAX_NAME).ifEmpty { "Phone" },
            pairedAt = nowSeconds,
        )
    }
}
