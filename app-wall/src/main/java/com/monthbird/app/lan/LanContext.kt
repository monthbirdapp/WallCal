package com.monthbird.app.lan

import android.content.Context
import com.monthbird.app.data.IcsRepository
import com.monthbird.app.data.RevisionJournal
import com.monthbird.app.data.SettingsStore
import com.monthbird.app.hub.policy.WriteGate
import com.monthbird.app.hub.policy.WriteGateKeeper
import com.monthbird.app.hub.policy.WriteIntent
import com.monthbird.app.pairing.ControllerRole
import fi.iki.elonen.NanoHTTPD.Response
import kotlinx.coroutines.CoroutineScope
import org.json.JSONObject

/**
 * The authenticated caller for the request being served.
 *
 * A plain data holder on purpose: route classes read it, and [ControlServer]
 * (which owns the thread locals and the signing key) fills it in. It carries
 * the parsed identity rather than HTTP headers, so no route has to know how
 * pairing works.
 */
data class RequestContext(
    val fingerprint: String,
    val controllerName: String,
    val role: ControllerRole,
    val nonce: String,
    /** Caller asked for (or sent) a sealed body. */
    val sealed: Boolean = false,
    val method: String = "",
    val path: String = "",
    val publicIdentity: com.monthbird.app.crypto.PublicIdentity? = null,
)

/**
 * What every route class needs from the server, as one concrete object rather
 * than an interface per concern.
 *
 * This exists so `ControlServer` can stay the transport layer — reading bodies,
 * verifying signatures, sealing responses — while the routes below it are
 * grouped by what they act on. A route never touches NanoHTTPD or the key
 * store directly; it asks the context.
 */
class LanContext(
    val appContext: Context,
    val settings: SettingsStore,
    val repo: IcsRepository,
    val journal: RevisionJournal,
    val appScope: CoroutineScope,
    private val renderer: (Response.Status, JSONObject) -> Response,
) {
    /** Filled by the server for the duration of one request. */
    var caller: RequestContext? = null
    var body: JSONObject = JSONObject()
    var rawBody: ByteArray = ByteArray(0)

    /** Process start, so the phone can show uptime instead of guessing liveness. */
    val bootTime: Long = System.currentTimeMillis()

    fun render(status: Response.Status, json: JSONObject): Response = renderer(status, json)

    fun revision(): Long = journal.current()

    /** No paired controller means bootstrap mode: the caller is the owner. */
    fun role(): ControllerRole = caller?.role ?: ControllerRole.OWNER

    fun bump(
        type: String = "state",
        entityId: String = "",
        action: String = "update",
        opId: String? = null,
    ) = journal.record(type, entityId, action, caller?.fingerprint, opId)

    /**
     * Idempotency and optimism for every mutation. The rules live in
     * [WriteGateKeeper]; this only adapts a request body to them.
     */
    fun gate(body: JSONObject): WriteGate = WriteGateKeeper.check(
        intent = WriteIntent(
            opId = body.optString("op_id").takeIf { it.isNotBlank() },
            baseRev = body.optLong("base_rev", 0L),
        ),
        currentRevision = revision(),
        alreadySeen = journal::seen,
    )
}

/** Shared response shapes and guards for the route classes. */
abstract class Routes(protected val ctx: LanContext) {

    protected fun caller() = ctx.caller

    protected fun currentRole(): ControllerRole = ctx.role()

    protected fun currentRevision(): Long = ctx.revision()

    protected fun json(status: Response.Status, body: JSONObject): Response =
        ctx.render(status, body)

    protected fun badRequest(message: String): Response =
        json(Response.Status.BAD_REQUEST, JSONObject().put("error", message))

    protected fun unauthorized(message: String): Response =
        json(Response.Status.UNAUTHORIZED, JSONObject().put("error", message))

    protected fun forbidden(message: String): Response =
        json(Response.Status.FORBIDDEN, JSONObject().put("error", message))

    protected fun notFound(message: String): Response =
        json(Response.Status.NOT_FOUND, JSONObject().put("error", message))

    protected fun conflict(message: String, revision: Long = currentRevision()): Response =
        json(
            Response.Status.CONFLICT,
            JSONObject().put("error", message).put("revision", revision),
        )

    protected fun okRevision(): Response = json(
        Response.Status.OK,
        JSONObject().put("ok", true).put("revision", currentRevision()),
    )

    /**
     * Runs the write gate and either returns the short-circuit response (a
     * duplicate or a conflict) or hands back the op id to record.
     *
     * Every mutation used to repeat this six-line block, which is exactly how
     * one handler ends up subtly different from its neighbours.
     */
    protected inline fun withGate(body: JSONObject, block: (opId: String?) -> Response): Response =
        when (val gate = ctx.gate(body)) {
            is WriteGate.Duplicate -> okRevision()
            is WriteGate.Conflict -> conflict("revision mismatch", gate.revision)
            is WriteGate.Proceed -> block(gate.opId)
        }

    /** Null when the caller may continue; a signed 403 otherwise. */
    protected fun denied(min: ControllerRole): Response? =
        if (currentRole().atLeast(min)) null
        else forbidden("requires ${min.name.lowercase()} role")
}
