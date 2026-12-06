package com.monthbird.app.hub.lan

import com.monthbird.app.hub.model.PendingJoinRecord
import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.pairing.Pairing
import com.monthbird.app.pairing.PairingPayload
import com.monthbird.app.pairing.PairingRequest
import dcc.v0.HubApi
import kotlinx.coroutines.runBlocking

/**
 * Knocking at the door, split from the old all-in-one `/pair` (SERVICE_MODEL
 * 4.1): the QR code's proof shows the caller *saw* the code; `/joins/approve`
 * decides whether it may *enter*. The gap between those two is where a
 * screenshot stops being a key.
 *
 * Rules this file encodes:
 *
 * - The proof still binds the one-time QR secret, and the secret is rotated
   as soon as one join request verifies — a screenshot shown around a room
   admits exactly one knock.
 * - **Auto-admission is per fingerprint** (SERVICE_MODEL 3.1/3.2): "let this
   device through without asking" stores that device's fingerprint and only
   that. A wiped or replaced device hashes differently and is asked again —
   fail-closed by construction, not by policy.
 * - **Bootstrap**: a hub nobody has paired keeps the old first-device-owner
   rule, otherwise the first setup would need an admin that does not exist
   yet.
 * - A pending record is not a member. Until an admin approves, no route
   answers to that caller and nothing leaks — not even which calendars exist
   (SERVICE_MODEL 5).
 */
class JoinRoutes(ctx: LanContext, private val port: Int) : Routes(ctx) {

    fun join(body: HubApi.JoinRequest): LanResponse {
        val unitId = body.unitId.trim()
        val request = PairingRequest(
            unitId = unitId,
            name = body.name.ifBlank { "Device" },
            phoneSignKey = body.signKey,
            phoneSealKey = body.sealKey,
            timestamp = body.timestamp,
            proof = body.proof,
        )
        if (unitId.isEmpty() || body.signKey.isEmpty() || body.sealKey.isEmpty() ||
            body.proof.isEmpty() || body.timestamp <= 0
        ) return badRequest("incomplete join request")

        val wallIdentity = runBlocking { ctx.store.identity() }
        val storedUnit = runBlocking { ctx.store.unitId() }
        if (unitId != storedUnit) return unauthorized("unknown unit")

        val secret = runBlocking { ctx.store.pairingSecret() }
        val wall = wallIdentity.publicIdentity()
        val payload = PairingPayload(storedUnit, "", port, wall.signKey, wall.sealKey, secret)
        val callerFp = request.phoneIdentity().fingerprint()

        // Prove the code was seen, exactly as /pair does, before anything
        // else. This is the only use of the secret; approval is separate.
        Pairing.verify(payload, wallIdentity, request, role = ControllerRole.VIEWER)
            ?: return unauthorized("join proof rejected")
        runBlocking { ctx.store.rotatePairingSecret() }

        val paired = runBlocking { ctx.store.pairedControllers() }
        val existing = paired.firstOrNull { it.fingerprint == callerFp }
        if (existing != null) {
            return admitted(storedUnit, wall.fingerprint(), callerFp, existing.role, pending = null)
        }
        val autoAllowed = runBlocking { ctx.store.autoApproveFps() }.contains(callerFp)
        if (autoAllowed) {
            return admit(storedUnit, wall, callerFp, request, ControllerRole.EDITOR)
        }
        // Bootstrap: the old first-device-owner rule, for a hub with no admin
        // to ask. Once someone is paired, every join waits for approval.
        if (paired.isEmpty()) {
            return admit(storedUnit, wall, callerFp, request, ControllerRole.OWNER)
        }
        return runBlocking {
            val pendingId = "j" + java.lang.Long.toHexString(System.currentTimeMillis()) +
                Integer.toHexString(callerFp.hashCode())
            ctx.store.upsertPendingJoin(
                PendingJoinRecord(
                    pendingId = pendingId,
                    fingerprint = callerFp,
                    signKey = body.signKey,
                    sealKey = body.sealKey,
                    name = request.name,
                    requestedAt = System.currentTimeMillis(),
                )
            )
            // Expire the leftovers of past knocks while we are here.
            ctx.store.pendingJoins()
                .filter { it.isExpired(System.currentTimeMillis()) }
                .forEach { ctx.store.removePendingJoin(it.pendingId) }
            respond(
                HubApi.JoinResponse.newBuilder()
                    .setOk(true)
                    .setPendingId(pendingId)
                    .setDeviceFp(callerFp)
                    .setShortFp(shortFp(callerFp))
                    .build()
            )
        }
    }

    fun status(body: HubApi.JoinStatusRequest): LanResponse {
        val record = runBlocking {
            ctx.store.pendingJoins().firstOrNull { it.pendingId == body.pendingId.trim() }
        } ?: return respond(
            HubApi.JoinStatusResponse.newBuilder().setState("rejected").build()
        )
        return when (record.state) {
            "approved" -> respond(
                HubApi.JoinStatusResponse.newBuilder()
                    .setState("approved")
                    .setRole(WireMap.roleOf(ControllerRole.parse(record.grantedRole)))
                    .setUnitId(runBlocking { ctx.store.unitId() })
                    .setWallFp(runBlocking { ctx.store.identity().publicIdentity().fingerprint() })
                    .build()
            )
            "rejected" -> respond(
                HubApi.JoinStatusResponse.newBuilder().setState("rejected").build()
            )
            else -> respond(
                HubApi.JoinStatusResponse.newBuilder().setState("pending").build()
            )
        }
    }

    /** Admin surface: the waiting list, in knock order. */
    fun pendingList(): LanResponse {
        val now = System.currentTimeMillis()
        val items = runBlocking {
            ctx.store.pendingJoins()
                .filter { it.state.isEmpty() && !it.isExpired(now) }
        }
        return respond(
            HubApi.PendingListResponse.newBuilder().setOk(true).addAllItems(items.map {
                HubApi.PendingJoin.newBuilder()
                    .setPendingId(it.pendingId)
                    .setFingerprint(it.fingerprint)
                    .setShortFp(shortFp(it.fingerprint))
                    .setName(it.name)
                    .setRequestedAt(it.requestedAt)
                    .build()
            }).build()
        )
    }

    fun approve(body: HubApi.ApproveRequest): LanResponse {
        val record = runBlocking {
            ctx.store.pendingJoins().firstOrNull { it.pendingId == body.pendingId.trim() }
        } ?: return badRequest("unknown pending join")
        if (record.state.isNotEmpty()) return badRequest("already decided")
        if (!body.approve) {
            runBlocking { ctx.store.upsertPendingJoin(record.copy(state = "rejected")) }
            ctx.bump()
            return respond(HubApi.ApproveResponse.newBuilder().setOk(true).build())
        }
        val controller = Pairing.admit(
            fingerprint = record.fingerprint,
            signKey = record.signKey,
            sealKey = record.sealKey,
            name = record.name,
            role = WireMap.roleOf(body.role),
        )
        runBlocking {
            ctx.store.addPairedController(controller)
            ctx.store.upsertPendingJoin(
                record.copy(
                    state = "approved",
                    grantedRole = controller.role.name,
                )
            )
            if (body.remember) ctx.store.addAutoApproveFp(record.fingerprint)
        }
        ctx.bump()
        return respond(HubApi.ApproveResponse.newBuilder().setOk(true).build())
    }

    /** The revocable list (SERVICE_MODEL 3.5). */
    fun autoApproveList(): LanResponse = respond(
        HubApi.AutoApproveListResponse.newBuilder()
            .setOk(true)
            .addAllFingerprints(runBlocking { ctx.store.autoApproveFps() })
            .build()
    )

    fun autoApproveRemove(body: HubApi.AutoApproveRequest): LanResponse {
        runBlocking { ctx.store.removeAutoApproveFp(body.fingerprint.trim()) }
        ctx.bump()
        return respond(HubApi.ApproveResponse.newBuilder().setOk(true).build())
    }

    /** Creates the controller now and marks nothing pending. */
    private fun admit(
        storedUnit: String,
        wall: com.monthbird.app.crypto.PublicIdentity,
        callerFp: String,
        request: PairingRequest,
        role: ControllerRole,
    ): LanResponse {
        val controller = Pairing.admit(
            fingerprint = callerFp,
            signKey = request.phoneSignKey,
            sealKey = request.phoneSealKey,
            name = request.name,
            role = role,
        )
        runBlocking { ctx.store.addPairedController(controller) }
        ctx.bump()
        return admitted(storedUnit, wall.fingerprint(), callerFp, role, pending = null)
    }

    private fun admitted(
        unitId: String,
        wallFp: String,
        deviceFp: String,
        role: ControllerRole,
        pending: PendingJoinRecord?,
    ): LanResponse = respond(
        HubApi.JoinResponse.newBuilder()
            .setOk(true)
            .setPendingId(pending?.pendingId.orEmpty())
            .setDeviceFp(deviceFp)
            .setShortFp(shortFp(deviceFp))
            .setRole(WireMap.roleOf(role))
            .setUnitId(unitId)
            .setWallFp(wallFp)
            .build()
    )

    private fun shortFp(fingerprint: String): String = fingerprint.take(8)
}
