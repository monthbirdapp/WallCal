package com.monthbird.app.hub.lan

import com.monthbird.app.hub.model.UserNode
import dcc.v0.HubApi
import kotlinx.coroutines.runBlocking

/**
 * The household's people (SERVICE_MODEL 4.1). Every write here is admin —
 * the router gates the route, and these handlers answer only the shape of
 * the data.
 *
 * The PIN travels in the request as plaintext and is stored only sealed to
 * the hub's own identity ([UserNode.pinBlob]); the plaintext is dropped the
 * moment this function returns. The seal is deliberate even though the threat
 * model is a child, not an attacker: it keeps "the PIN is on the wall's
 * storage" from being true in any readable form, which is what lets the
 * recovery fallback (sealed blob + unit id by email) stay a usability
 * feature rather than a disclosure.
 */
class UserRoutes(ctx: LanContext) : Routes(ctx) {

    fun list(): LanResponse {
        val users = runBlocking { ctx.store.users() }
        return respond(
            HubApi.UserListResponse.newBuilder().setOk(true).addAllUsers(users.map(::toProto)).build()
        )
    }

    fun upsert(body: HubApi.UserUpsertRequest): LanResponse {
        val now = System.currentTimeMillis()
        val users = runBlocking { ctx.store.users() }
        val existing = if (body.userId.isBlank()) null else users.firstOrNull { it.id == body.userId }
        val id = existing?.id
            ?: "u" + java.lang.Long.toHexString(now) + Integer.toHexString(users.size)
        val name = body.name.trim().take(UserNode.MAX_NAME).ifEmpty { existing?.name ?: "Member" }
        if (name.isEmpty()) return badRequest("name required")
        val pinBlob = when {
            body.pin.isBlank() -> existing?.pinBlob.orEmpty()
            else -> sealPin(body.pin)
                ?: return badRequest("could not seal pin")
        }
        val user = UserNode(
            id = id,
            name = name,
            colorIndex = if (body.colorIndex == 0 && existing == null) {
                UserNode.nextColor(users)
            } else {
                body.colorIndex.mod(UserNode.COLOR_COUNT)
            },
            isAdmin = body.isAdmin,
            devices = existing?.devices.orEmpty(),
            primaryDevice = existing?.primaryDevice.orEmpty(),
            pinBlob = pinBlob,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
        )
        runBlocking { ctx.store.upsertUser(user) }
        ctx.bump()
        return respond(HubApi.UserUpsertResponse.newBuilder().setOk(true).setUserId(id).build())
    }

    fun setPin(body: HubApi.UserPinRequest): LanResponse {
        val user = runBlocking { ctx.store.user(body.userId.trim()) }
            ?: return badRequest("unknown user")
        val pinBlob = when {
            body.clear -> ""
            body.pin.isBlank() -> return badRequest("pin required")
            else -> sealPin(body.pin) ?: return badRequest("could not seal pin")
        }
        runBlocking {
            ctx.store.upsertUser(user.copy(pinBlob = pinBlob, updatedAt = System.currentTimeMillis()))
        }
        ctx.bump()
        return respond(HubApi.UserOpResponse.newBuilder().setOk(true).build())
    }

    /**
     * Deleting a user is the strongest of the four deletions (SERVICE_MODEL
     * 4.2): the person and every device that acted for them leave the hub.
     * The event history keeps their fingerprint — marking those rows as
     * "written by someone who has left" is the member UI's job, not this
     * route's — but no door they held stays open.
     */
    fun delete(body: HubApi.UserIdRequest): LanResponse {
        val id = body.userId.trim()
        val user = runBlocking { ctx.store.user(id) } ?: return badRequest("unknown user")
        val paired = runBlocking { ctx.store.pairedControllers() }
        runBlocking {
            user.devices.forEach { fp ->
                if (paired.any { it.fingerprint == fp }) ctx.store.removePairedController(fp)
                ctx.store.autoApproveFps().firstOrNull { it == fp }?.let {
                    ctx.store.removeAutoApproveFp(it)
                }
            }
            ctx.store.deleteUser(id)
        }
        ctx.bump(type = "user", entityId = id, action = "delete")
        return respond(HubApi.UserOpResponse.newBuilder().setOk(true).build())
    }

    /** Seals [pin] to this hub; null when the identity is unavailable. */
    private fun sealPin(pin: String): String? {
        val identity = runBlocking { ctx.store.identity() }
        return runCatching {
            java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                identity.seal(identity.publicIdentity(), pin.toByteArray(Charsets.UTF_8))
            )
        }.getOrNull()
    }

    private fun toProto(user: UserNode): HubApi.UserNode =
        HubApi.UserNode.newBuilder()
            .setUserId(user.id)
            .setName(user.name)
            .setColorIndex(user.colorIndex)
            .setIsAdmin(user.isAdmin)
            .addAllDevices(user.devices)
            .setPrimaryDevice(user.primaryDevice)
            .setHasPin(user.pinBlob.isNotEmpty())
            .setCreatedAt(user.createdAt)
            .setUpdatedAt(user.updatedAt)
            .build()
}
