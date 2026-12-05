package com.monthbird.app.hub.lan

import com.monthbird.app.hub.relay.RelayBinder
import com.monthbird.app.hub.relay.RelayLink
import com.monthbird.app.net.HubAddress
import dcc.v0.HubApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * Wiring this hub to its parent: `GET /relay`, `POST /relay`, `POST /relay/clear`.
 *
 * These are the only routes that change *upstream* connections, and they are
 * deliberately one command rather than three settings fields. A sub-hub is
 * correct only when the address and the parent's pinned identity agree; letting
 * a client set them separately would allow the half-configured state where the
 * address points at one machine and the keys belong to another, and every read
 * would then fail a signature check with no explanation a person could act on.
 *
 * Authorisation is the pairing code itself plus an admin role. The code comes
 * from the parent's own screen, so possessing it is proof of access to the
 * parent, and it is single-use. That is a stronger claim than "this phone is
 * paired to this box", which is why the extra ADMIN gate is a floor rather than
 * the whole check.
 *
 * The steps themselves live in [RelayBinder], because the wall's own settings
 * page offers the same action and must not have a second copy of the handshake.
 */
class RelayAdminRoutes(
    ctx: LanContext,
    private val link: RelayLink,
    private val binder: RelayBinder,
) : Routes(ctx) {

    fun status(): LanResponse {
        val address = runBlocking { ctx.store.relayParentFlow.first() }
        val sign = runBlocking { ctx.store.relayParentSignKeyFlow.first() }
        val seal = runBlocking { ctx.store.relayParentSealKeyFlow.first() }
        val configured = address.isNotBlank() && sign.isNotBlank() && seal.isNotBlank()
        return respond(
            HubApi.RelayStatus.newBuilder()
                .setOk(true)
                .setRevision(currentRevision())
                .setConfigured(configured)
                .setParentAddress(address)
                .setParentFp(if (sign.isBlank()) "" else fingerprintOf(sign, seal))
                .setParentLabel(
                    if (address.isBlank()) "" else HubAddress.parse(address)?.origin() ?: address
                )
                .setReachable(configured && link.parentReachable())
                .build(),
        )
    }

    fun pair(request: HubApi.RelayPairRequest): LanResponse =
        withGate(request.context) { opId ->
            when (val result = runBlocking { binder.bind(request.payload, request.address) }) {
                is RelayBinder.Result.Refused ->
                    // The reason travels as a stable token rather than a
                    // sentence: the protocol is between two machines, and a
                    // controller renders it in the user's language. `detail`
                    // carries the one variable a message needs (the address).
                    Wire.error(
                        LanResponse.BAD_REQUEST,
                        "relay_" + result.reason.name.lowercase() +
                            (if (result.detail.isBlank()) "" else ": " + result.detail),
                        protobuf = wantsProtobuf(),
                    )
                is RelayBinder.Result.Bound -> {
                    ctx.bump(type = "relay", entityId = "", action = "pair", opId = opId)
                    respond(
                        HubApi.RelayPairResponse.newBuilder()
                            .setOk(true)
                            .setRevision(currentRevision())
                            .setParentLabel(result.label)
                            .setReachable(result.reachable)
                            .setError(
                                if (result.reachable) "" else "relay_unreachable_after_pair"
                            )
                            .build(),
                    )
                }
            }
        }

    fun clear(request: HubApi.RelayClearRequest): LanResponse =
        withGate(request.context) { opId ->
            val had = runBlocking { binder.clear() }
            ctx.bump(type = "relay", entityId = "", action = "clear", opId = opId)
            respond(
                HubApi.RelayPairResponse.newBuilder()
                    .setOk(true)
                    .setRevision(currentRevision())
                    .setReachable(false)
                    .setError(if (had) "" else "no parent was configured")
                    .build(),
            )
        }

    private fun fingerprintOf(signKey: String, sealKey: String): String =
        com.monthbird.app.crypto.PublicIdentity(signKey, sealKey).fingerprint()
}
