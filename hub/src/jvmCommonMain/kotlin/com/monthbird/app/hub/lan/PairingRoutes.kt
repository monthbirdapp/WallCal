package com.monthbird.app.hub.lan

import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.pairing.Pairing
import com.monthbird.app.pairing.PairingPayload
import com.monthbird.app.pairing.PairingRequest
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/**
 * First contact: a phone proves it knows the wall's one-time pairing secret and
 * registers its keys.
 *
 * The rules encoded here are small but load-bearing:
 *
 * - A pairing secret is single-use; a fresh one is rotated immediately so a
 *   screenshot of the QR code stops working.
 * - The first phone owns the hub; later ones become editors. Re-pairing the
 *   same phone keeps its existing role, so losing a phone's data does not
 *   silently hand ownership to whoever pairs next.
 */
class PairingRoutes(ctx: LanContext, private val port: Int) : Routes(ctx) {

    fun pair(body: JSONObject): LanResponse {
        val unitId = body.optString("unit_id").trim()
        val signKey = body.optString("sign_key")
        val sealKey = body.optString("seal_key")
        val proof = body.optString("proof")
        val timestamp = body.optLong("timestamp", 0L)
        if (unitId.isEmpty() || signKey.isEmpty() || sealKey.isEmpty() ||
            proof.isEmpty() || timestamp <= 0
        ) return badRequest("incomplete pairing request")

                val wallIdentity = runBlocking { ctx.store.identity() }
        val storedUnit = runBlocking { ctx.store.unitId() }
        if (unitId != storedUnit) return unauthorized("unknown unit")

        val secret = runBlocking { ctx.store.pairingSecret() }
        val wall = wallIdentity.publicIdentity()
        val payload = PairingPayload(
            storedUnit, "", port, wall.signKey, wall.sealKey, secret,
        )
        val request = PairingRequest(
            unitId = unitId,
            name = body.optString("name", "Phone"),
            phoneSignKey = signKey,
            phoneSealKey = sealKey,
            timestamp = timestamp,
            proof = proof,
        )
        val existing = runBlocking { ctx.store.pairedControllers() }
        val phoneFp = request.phoneIdentity().fingerprint()
        val role = existing.firstOrNull { it.fingerprint == phoneFp }?.role
            ?: if (existing.isEmpty()) ControllerRole.OWNER else ControllerRole.EDITOR
        val controller = Pairing.verify(payload, wallIdentity, request, role = role)
            ?: return unauthorized("pairing proof rejected")

        runBlocking {
            ctx.store.addPairedController(controller)
            val profiles = ctx.store.memberProfiles()
            if (profiles.none { it.fingerprint == controller.fingerprint }) {
                ctx.store.upsertMemberProfile(
                    MemberProfile(
                        fingerprint = controller.fingerprint,
                        displayName = controller.name.ifBlank { "Member" },
                        colorIndex = MemberProfile.nextColor(profiles),
                        updatedAt = controller.pairedAt,
                    )
                )
            }
            // A code is single-use; the wall UI renders a fresh one next time.
            ctx.store.rotatePairingSecret()
        }
        ctx.bump()
        return json(
            LanResponse.OK,
            JSONObject()
                .put("ok", true)
                .put("unit_id", storedUnit)
                .put("wall_fp", wall.fingerprint())
                .put("role", controller.role.name.lowercase()),
        )
    }
}
