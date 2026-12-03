package com.monthbird.app.hub.lan

import com.google.protobuf.Message
import com.monthbird.app.hub.policy.WriteGate
import com.monthbird.app.pairing.ControllerRole
import dcc.v0.HubApi

/**
 * Shared response shapes and guards for the route classes.
 *
 * A route takes a generated request message and returns a generated response
 * message wrapped in [LanResponse]; it never touches JSON, and it never decides
 * how a message is spelled on the wire. [Wire] owns that.
 */
abstract class Routes(protected val ctx: LanContext) {

    protected fun caller(): Caller? = ctx.caller

    protected fun currentRole(): ControllerRole = ctx.role()

    protected fun currentRevision(): Long = ctx.revision()

    /** True when the caller asked to read this response as protobuf. */
    protected fun wantsProtobuf(): Boolean = ctx.wantsProtobuf()

    protected fun <T : Message> respond(message: T): LanResponse =
        Wire.respond(message, wantsProtobuf())

    protected fun badRequest(message: String): LanResponse =
        Wire.error(LanResponse.BAD_REQUEST, message, protobuf = wantsProtobuf())

    protected fun unauthorized(message: String): LanResponse =
        Wire.error(LanResponse.UNAUTHORIZED, message, protobuf = wantsProtobuf())

    protected fun forbidden(message: String): LanResponse =
        Wire.error(LanResponse.FORBIDDEN, message, protobuf = wantsProtobuf())

    protected fun notFound(message: String): LanResponse =
        Wire.error(LanResponse.NOT_FOUND, message, protobuf = wantsProtobuf())

    protected fun conflict(
        message: String,
        revision: Long = currentRevision(),
    ): LanResponse = Wire.error(
        LanResponse.CONFLICT, message, revision = revision, protobuf = wantsProtobuf(),
    )

    protected fun ack(): LanResponse = respond(
        HubApi.AckResponse.newBuilder().setOk(true).setRevision(currentRevision()).build(),
    )

    /**
     * Runs the write gate and either short-circuits (duplicate or conflict) or
     * hands back the op id to record.
     *
     * The gate inputs come from the request's own [HubApi.WriteContext], so an
     * idempotency key is a field of the contract rather than a string looked up
     * by name.
     */
    protected inline fun withGate(
        context: HubApi.WriteContext?,
        block: (opId: String?) -> LanResponse,
    ): LanResponse {
        val opId = context?.opId?.takeIf { it.isNotBlank() }
        val baseRev = context?.baseRev ?: 0L
        return when (val gate = ctx.gate(opId, baseRev)) {
            is WriteGate.Duplicate -> ack()
            is WriteGate.Conflict -> conflict("revision mismatch", gate.revision)
            is WriteGate.Proceed -> block(gate.opId)
        }
    }

    /** Null when the caller may continue; a 403 otherwise. */
    protected fun denied(min: ControllerRole): LanResponse? =
        if (currentRole().atLeast(min)) null
        else forbidden("requires ${min.name.lowercase()} role")
}
