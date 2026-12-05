package com.monthbird.app.hub.lan

import com.monthbird.app.crypto.PublicIdentity
import com.monthbird.app.pairing.ReplayGuard
import com.monthbird.app.pairing.RequestAuth
import com.monthbird.app.pairing.SealedEnvelope
import com.monthbird.app.pairing.SignedRequest
import kotlinx.coroutines.runBlocking
import java.security.MessageDigest
import java.util.Base64

/** One finished exchange, still in hub shape rather than any engine's. */
data class HandledResponse(
    val status: Int,
    val body: ByteArray,
    val contentType: String,
    val headers: Map<String, String>,
    /**
     * An unbounded body, when the answer is a stream rather than a document.
     *
     * `/stream` cannot be a `ByteArray`: it never ends while the subscriber is
     * connected, and buffering it would mean holding every event for the life of
     * the screen. A non-null value here means [body] is a placeholder and the
     * host must pump this stream until it closes.
     *
     * Named separately instead of making [body] nullable because every existing
     * caller expects bytes, and a nullable body would put a null check in a
     * dozen places to serve one route.
     */
    val stream: java.io.InputStream? = null,
)

/**
 * The transport-neutral half of serving a hub.
 *
 * Everything security-relevant is here and only here: unsealing, signature
 * verification, replay rejection, sealing and signing the reply. A host is then
 * free to be NanoHTTPD, the JDK's HttpServer, or anything else — it supplies
 * bytes and headers in, and writes bytes and headers out.
 */
class HubRequestHandler(
    private val ctx: LanContext,
    private val port: Int = 8734,
) {
    private val replay = ReplayGuard()
    private val router = LanRouter(ctx, port)
    private val stream = StreamRoutes(ctx)
    private val media = MediaRoutes(ctx, ctx.frames)

    /**
     * The relay routes.
     *
     * One instance for the server: the cache inside it is the whole reason a
     * sub-hub is fast, and a per-request one would cache nothing. Presence is
     * not the same as being configured — a hub that owns its calendar still
     * has this, and its routes answer "configured: false" rather than 404.
     */
    private val relay: RelayRoutes = RelayRoutes(ctx, ctx.relay)

    companion object {
        const val MAX_BODY_BYTES = 12 * 1024 * 1024

        /**
         * Header a reverse proxy sets to say where it mounted the hub.
         *
         * `X-Forwarded-Prefix` is the de-facto standard (nginx, Traefik and
         * several others emit it). Absent means the proxy forwards at the root,
         * which is the common case and needs no stripping.
         */
        const val PREFIX_HEADER = "x-forwarded-prefix"

        /**
         * Removes the proxy prefix from [path].
         *
         * Only a whole segment is stripped: `/wall` must not turn `/wallpaper`
         * into `per`, which is the classic `startsWith` bug. `/wall` alone
         * becomes "/", so a request to the mount point itself still routes.
         *
         * A prefix that leaves the path empty or unrooted is ignored rather than
         * silently producing a path the router would 404: an odd header must not
         * break a hub that works, so the unmodified path is the fallback.
         */
        internal fun stripPrefix(path: String, headers: Map<String, String>): String {
            val raw = headers[PREFIX_HEADER]
                ?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() && it.startsWith("/") }
                ?: return path
            return when {
                path == raw -> "/"
                path.startsWith("$raw/") -> path.removePrefix(raw)
                else -> path
            }
        }
    }

    fun handle(
        method: String,
        pathRaw: String,
        headers: Map<String, String>,
        rawBody: ByteArray,
        params: Map<String, String> = emptyMap(),
    ): HandledResponse {
        // Strip a reverse proxy's prefix *before anything else*.
        //
        // The client signs the route it is calling (`/status`), never the public
        // URL, because the hub only ever sees what the proxy forwards. A proxy
        // that passes `/wall/status` through unchanged would therefore verify a
        // signature over a path the client never signed, and every request
        // behind the tunnel would 401 while the same request on the LAN kept
        // working. Stripping here — before unsealing, which also binds the path
        // — makes the two paths identical again.
        val path = stripPrefix(pathRaw.trimEnd('/'), headers)
        // One state per request, scoped to this thread: a long poll must not be
        // able to have its caller or encoding replaced by another request.
        ctx.beginRequest(
            caller = null,
            // Recorded before authentication: an unpaired caller's encoding
            // preference is as real as a paired one's, and a refused request
            // must still answer in a shape the caller can read.
            accept = headers["accept"].orEmpty(),
            rawBody = ByteArray(0),
        )
        try {
            if (rawBody.size > MAX_BODY_BYTES) {
                return fail(LanResponse.BAD_REQUEST, "body too large")
            }
            // CORS preflight. A browser cannot POST `application/x-protobuf`
            // cross-origin without asking first, so a web display would fail
            // before the request it wanted to make. Answered before
            // authentication on purpose: a preflight carries no credentials and
            // reveals only which methods exist, and refusing it would make the
            // real request unreachable rather than merely unauthorised.
            if (method.equals("OPTIONS", ignoreCase = true)) return preflight(path)
            val text = String(rawBody, Charsets.UTF_8)
            val sealedRequest = text.isNotEmpty() && SealedEnvelope.isEnvelope(text)
            // The plaintext is bytes, not text: a sealed body is a protobuf
            // message as often as it is JSON, and decoding it to a String first
            // would mangle every byte above 0x7F.
            var body = rawBody
            if (sealedRequest) {
                val fingerprint = headers["x-mb-fp"]
                if (fingerprint.isNullOrBlank()) {
                    return fail(LanResponse.UNAUTHORIZED, "pairing required")
                }
                val cipher = SealedEnvelope.ciphertext(text)
                    ?: return fail(LanResponse.BAD_REQUEST, "malformed sealed body")
                val identity = runBlocking { ctx.store.identity() }
                body = identity.open(
                    cipher,
                    SealedEnvelope.requestContext(method, path, fingerprint),
                ) ?: return fail(LanResponse.BAD_REQUEST, "cannot unseal request")
            }
            val wantsSealed = sealedRequest || headers[SealedEnvelope.HEADER] == "1"
            ctx.setRawBody(body)

            val authFailure = checkAuth(method, path, rawBody, wantsSealed, headers)
            if (authFailure != null) return render(authFailure)

            // A successful authenticated request is the only evidence that a
            // panel is alive, so this is where liveness is recorded. Doing it in
            // the screen routes instead would mean a mirror that only polls for
            // revisions reads as offline forever.
            ctx.caller?.fingerprint?.let { ctx.screens.touch(it) }

            // A stream is the one answer that is not a document. It is handled
            // here rather than inside `LanRouter` because the router's contract
            // is "return a LanResponse" — a stream has no length and no end, so
            // pretending it is a response body would mean buffering it forever.
            if (method == "GET" && path == "/stream") return stream.stream()
            // Same reason as /stream: a frame stream has no length and no end,
            // so it cannot travel through LanResponse without being buffered
            // forever. It is answered here, after auth, like every other read.
            if (method == "GET" && path == "/media/stream") return media.stream(params)

            // A sub-hub is a router, not a second truth. Reads come from the
            // parent's cache; shared writes go to the parent and are never
            // applied here. This is decided after auth so a relayed request is
            // still this hub's authenticated one, and before routing so no route
            // can forget it.
            //
            // A write is *attempted* rather than pre-gated on a liveness flag: a
            // flag that has never been set would refuse the very first write of
            // a freshly configured relay, and it is the attempt itself that
            // establishes whether the parent is there. The refusal then comes
            // from the real failure, with the reason the attempt produced.
            //
            // A hub with no parent never reaches the relay at all: `isConfigured`
            // is the normal case, not an error.
            val relayResult = if (!ctx.relay.isConfigured()) null else {
                when (com.monthbird.app.relay.RelayPolicy.route(method, path)) {
                    com.monthbird.app.relay.RelayPolicy.Route.CACHED_READ ->
                        relay.read(method, path, params, body)
                    com.monthbird.app.relay.RelayPolicy.Route.FORWARD_WRITE ->
                        relay.write(method, path, params, body)
                    com.monthbird.app.relay.RelayPolicy.Route.LOCAL -> null
                }
            }
            if (relayResult != null) return render(relayResult)

            val result = router.route(
                method = method,
                pathRaw = path,
                params = params,
                body = body,
            )
            return render(result)
        } catch (e: Exception) {
            return render(
                Wire.error(
                    LanResponse.INTERNAL_ERROR,
                    e.message ?: "internal error",
                    protobuf = ctx.wantsProtobuf(),
                )
            )
        } finally {
            ctx.endRequest()
        }
    }

    /**
     * Bootstrap rule: while no controller is paired the hub stays open, so an
     * install that predates pairing keeps working. Once one phone is paired,
     * every non-pair route requires a valid signature from a known controller.
     */
    private fun checkAuth(
        method: String,
        path: String,
        rawBody: ByteArray,
        wantsSealed: Boolean,
        headers: Map<String, String>,
    ): LanResponse? {
        if (router.isOpen(path)) return null
        val paired = runBlocking { ctx.store.pairedControllers() }
        if (!router.requiresAuth(path, paired.size)) return null

        val fingerprint = headers["x-mb-fp"] ?: return unauthorized("pairing required")
        val timestamp = headers["x-mb-ts"]?.toLongOrNull()
            ?: return unauthorized("missing timestamp")
        val nonce = headers["x-mb-nonce"] ?: return unauthorized("missing nonce")
        val signature = headers["x-mb-sig"] ?: return unauthorized("missing signature")
        val controller = paired.firstOrNull { it.fingerprint == fingerprint }
            ?: return unauthorized("unknown controller")

        val signed = SignedRequest(fingerprint, timestamp, nonce, signature)
        // Verify first, then consume the nonce: an unauthenticated caller must
        // not be able to fill the replay table with junk nonces.
        if (!RequestAuth.verify(
                controller.publicIdentity(), method, path, rawBody, signed,
            )
        ) return unauthorized("bad signature")

        val now = System.currentTimeMillis() / 1000
        if (!replay.accept(fingerprint, nonce, now)) return unauthorized("replayed request")
        val identity = controller.publicIdentity()
        ctx.caller = Caller(
            fingerprint = controller.fingerprint,
            controllerName = controller.name,
            role = controller.role,
            nonce = nonce,
            sealed = wantsSealed,
            method = method,
            path = path,
            signKey = identity.signKey,
            sealKey = identity.sealKey,
            accept = headers["accept"].orEmpty(),
        )
        return null
    }

    /**
     * The CORS preflight answer.
     *
     * Kept deliberately narrow: the methods and headers a *display* actually
     * needs, not `*` for everything. `Access-Control-Allow-Origin` is already
     * open on every response because the hub has no cookie-based session — a
     * request is authorised by its signature, not by an ambient credential, so
     * a hostile page gains nothing by being allowed to send one it cannot sign.
     *
     * `Access-Control-Max-Age` is short: a browser that cached a long allowance
     * would keep preflighting a hub that has since been reconfigured to reject
     * the method, and the failure would look like a network problem.
     */
    private fun preflight(path: String): HandledResponse = HandledResponse(
        status = 204,
        body = ByteArray(0),
        contentType = "text/plain",
        headers = linkedMapOf(
            "Access-Control-Allow-Origin" to "*",
            "Access-Control-Allow-Methods" to "GET, POST, OPTIONS",
            "Access-Control-Allow-Headers" to
                "Accept, Content-Type, X-MB-FP, X-MB-TS, X-MB-NONCE, X-MB-SIG, " +
                SealedEnvelope.HEADER,
            "Access-Control-Expose-Headers" to "X-MB-Scene, Content-Type",
            "Access-Control-Max-Age" to "60",
            // Some engines echo this back; without it a Vary-less cache could
            // serve one origin's preflight to another.
            "Vary" to "Origin",
            "Content-Length" to "0",
        ),
    )

    private fun render(result: LanResponse): HandledResponse {
        val caller = ctx.caller
        val signKey = caller?.signKey
        val sealKey = caller?.sealKey
        if (caller != null && caller.sealed &&
            !signKey.isNullOrBlank() && !sealKey.isNullOrBlank()
        ) {
            val cipher = runBlocking { ctx.store.identity() }.seal(
                PublicIdentity(signKey, sealKey),
                result.body,
                SealedEnvelope.responseContext(caller.method, caller.path, caller.fingerprint),
            )
            val headers = linkedMapOf(
                "Access-Control-Allow-Origin" to "*",
                SealedEnvelope.HEADER to "1",
            )
            // The signature covers the plaintext, so the phone verifies the
            // content it actually parses — before opening the envelope.
            headers.putAll(signature(caller.nonce, result.body))
            // An envelope is JSON whatever the plaintext was: the phone learns
            // the real type from the sealed payload, not from the header.
            return HandledResponse(
                result.status,
                SealedEnvelope.wrap(cipher).toByteArray(Charsets.UTF_8),
                LanResponse.JSON,
                headers,
            )
        }
        val headers = linkedMapOf(
            "Access-Control-Allow-Origin" to "*",
            // Without this a browser cannot read the scene identity off a frame,
            // so a web display could show the calendar and never act on it: every
            // tap would be refused as stale. Only these two are exposed — a
            // response header is invisible to script unless named here.
            "Access-Control-Expose-Headers" to "X-MB-Scene, Content-Type",
            "Content-Type" to result.contentType,
        )
        headers.putAll(result.headers)
        if (caller != null) headers.putAll(signature(caller.nonce, result.body))
        return HandledResponse(result.status, result.body, result.contentType, headers)
    }

    /**
     * Signs `ts + nonce + sha256(body)` so the phone can verify the hub.
     *
     * The digest is over the bytes that go on the wire, so it covers a protobuf
     * page as readily as a JSON document.
     */
    private fun signature(nonce: String, body: ByteArray): Map<String, String> {
        val timestamp = System.currentTimeMillis() / 1000
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(body)
            .joinToString("") { "%02x".format(it) }
        val payload = "$timestamp\n$nonce\n$digest".toByteArray(Charsets.UTF_8)
        val signature = runCatching {
            Base64.getUrlEncoder().withoutPadding()
                .encodeToString(runBlocking { ctx.store.identity() }.sign(payload))
        }.getOrNull() ?: return emptyMap()
        return mapOf("X-MB-WALL-TS" to timestamp.toString(), "X-MB-WALL-SIG" to signature)
    }

    private fun fail(status: Int, message: String): HandledResponse =
        render(Wire.error(status, message, protobuf = ctx.wantsProtobuf()))

    private fun unauthorized(message: String): LanResponse =
        Wire.error(LanResponse.UNAUTHORIZED, message, protobuf = ctx.wantsProtobuf())
}
