package com.monthbird.app.hub.lan

import com.monthbird.app.hub.policy.WriteGate
import com.monthbird.app.pairing.ControllerRole
import org.json.JSONObject

/**
 * Shared response shapes and guards for the route classes.
 *
 * The routes return a [LanResponse] — a status and a plaintext body — and never
 * touch a transport. Sealing and signing belong to the host, which is the only
 * layer that holds keys and knows how the caller asked for its body.
 */
abstract class Routes(protected val ctx: LanContext) {

    protected fun caller(): Caller? = ctx.caller

    protected fun currentRole(): ControllerRole = ctx.role()

    protected fun currentRevision(): Long = ctx.revision()

    protected fun json(status: Int, body: JSONObject): LanResponse =
        LanResponse(status, body.toString())

    protected fun badRequest(message: String): LanResponse =
        json(LanResponse.BAD_REQUEST, JSONObject().put("error", message))

    protected fun unauthorized(message: String): LanResponse =
        json(LanResponse.UNAUTHORIZED, JSONObject().put("error", message))

    protected fun forbidden(message: String): LanResponse =
        json(LanResponse.FORBIDDEN, JSONObject().put("error", message))

    protected fun notFound(message: String): LanResponse =
        json(LanResponse.NOT_FOUND, JSONObject().put("error", message))

    protected fun conflict(message: String, revision: Long = currentRevision()): LanResponse =
        json(
            LanResponse.CONFLICT,
            JSONObject().put("error", message).put("revision", revision),
        )

    protected fun okRevision(): LanResponse = json(
        LanResponse.OK,
        JSONObject().put("ok", true).put("revision", currentRevision()),
    )

    /**
     * Runs the write gate and either short-circuits (duplicate or conflict) or
     * hands back the op id to record.
     *
     * Every mutation used to repeat this block inline, which is exactly how one
     * handler ends up subtly different from its neighbours.
     */
    protected inline fun withGate(
        body: JSONObject,
        block: (opId: String?) -> LanResponse,
    ): LanResponse {
        val opId = body.optString("op_id").takeIf { it.isNotBlank() }
        val baseRev = body.optLong("base_rev", 0L)
        return when (val gate = ctx.gate(opId, baseRev)) {
            is WriteGate.Duplicate -> okRevision()
            is WriteGate.Conflict -> conflict("revision mismatch", gate.revision)
            is WriteGate.Proceed -> block(gate.opId)
        }
    }

    /** Null when the caller may continue; a 403 otherwise. */
    protected fun denied(min: ControllerRole): LanResponse? =
        if (currentRole().atLeast(min)) null
        else forbidden("requires ${min.name.lowercase()} role")
}
