package com.monthbird.app.lan

import android.content.Context
import com.monthbird.app.data.IcsRepository
import com.monthbird.app.data.RevisionJournal
import com.monthbird.app.data.SettingsStore
import com.monthbird.app.pairing.ControllerRole
import com.monthbird.app.pairing.ReplayGuard
import com.monthbird.app.pairing.RequestAuth
import com.monthbird.app.pairing.SealedEnvelope
import com.monthbird.app.pairing.SignedRequest
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Response
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64

/**
 * LAN control surface: transport only.
 *
 * This class owns exactly three things — reading a request, deciding whether it
 * is authenticated, and sealing the response. Everything about *what* an
 * endpoint does lives in the route classes next door, grouped by the thing they
 * act on. That boundary is what makes the hub extractable: the routes know
 * nothing about NanoHTTPD, so a headless host can drive the same rules.
 */
class ControlServer(
    private val context: Context,
    private val appScope: CoroutineScope,
    port: Int = DEFAULT_PORT,
) : NanoHTTPD(port) {

    companion object {
        const val DEFAULT_PORT = 8734
        private const val MAX_PHOTO_BYTES = 12L * 1024 * 1024
    }

    private val settings = SettingsStore.get(context)
    private val repo = IcsRepository.get(context)
    private val journal = RevisionJournal.get(context)

    /** NanoHTTPD handlers get a live stream; the body is read once here. */
    private val requestBody = ThreadLocal<ByteArray?>()
    private val responseBody = ThreadLocal<String?>()
    private val replayGuard = ReplayGuard()

    private val lan = LanContext(
        appContext = context,
        settings = settings,
        repo = repo,
        journal = journal,
        appScope = appScope,
        renderer = { status, json -> render(status, json) },
    )

    private val pairing = PairingRoutes(lan, port)
    private val calendars = CalendarRoutes(lan)
    private val events = EventRoutes(lan)
    private val occurrences = OccurrenceRoutes(lan)
    private val controllers = ControllerRoutes(lan)
    private val settingsRoutes = SettingsRoutes(lan)
    private val statusRoutes = StatusRoutes(lan)
    private val hub = HubRoutes(lan)

    @Throws(IOException::class)
    fun startServing() {
        start(SOCKET_READ_TIMEOUT, false)
    }

    override fun serve(session: IHTTPSession): Response {
        requestBody.remove()
        lan.caller = null
        responseBody.remove()
        return try {
            val rawBody = if (session.method == Method.POST) readRequestBytes(session) else ByteArray(0)
            requestBody.set(rawBody)
            val path = session.uri.trimEnd('/')

            val sealedRequest = rawBody.isNotEmpty() &&
                SealedEnvelope.isEnvelope(String(rawBody, Charsets.UTF_8))
            if (sealedRequest) {
                val fingerprint = session.headers["x-mb-fp"]
                if (fingerprint.isNullOrBlank()) return unauthorized("pairing required")
                val cipher = SealedEnvelope.ciphertext(String(rawBody, Charsets.UTF_8))
                    ?: return badRequest("malformed sealed body")
                val plain = runBlocking { settings.identity() }.open(
                    cipher,
                    SealedEnvelope.requestContext(session.method.name, path, fingerprint),
                ) ?: return badRequest("cannot unseal request")
                requestBody.set(plain)
            }
            val wantsSealed = sealedRequest || session.headers[SealedEnvelope.HEADER] == "1"

            // Handlers see plaintext; signatures cover the bytes on the wire.
            val response = checkAuth(session, path, rawBody, wantsSealed) ?: route(session)
            signResponse(response)
            response
        } catch (e: Exception) {
            val response = json(
                Response.Status.INTERNAL_ERROR,
                JSONObject().put("error", e.message ?: "internal error"),
            )
            signResponse(response)
            response
        } finally {
            requestBody.remove()
            lan.caller = null
            responseBody.remove()
        }
    }

    /** Route table. Authorisation requirements are stated next to each route. */
    private fun route(session: IHTTPSession): Response {
        val path = session.uri.trimEnd('/')
        return when {
            session.method == Method.POST && path == "/pair" -> pairing.pair(readBody())
            session.method == Method.GET && path == "/status" -> statusRoutes.status()
            session.method == Method.GET && path == "/sync" -> hub.sync(session)
            session.method == Method.GET && path == "/live" -> hub.live(session)
            session.method == Method.GET && path == "/occurrences" ->
                occurrences.page(session.parameters)
            session.method == Method.GET && path == "/controllers" -> controllers.list()
            session.method == Method.POST && path == "/controllers/role" ->
                denied(ControllerRole.ADMIN) ?: controllers.setRole(readBody())
            session.method == Method.POST && path == "/controllers/remove" ->
                denied(ControllerRole.ADMIN) ?: controllers.remove(readBody())
            session.method == Method.POST && path == "/profile" ->
                controllers.updateProfile(readBody())
            session.method == Method.POST && path == "/device/name" ->
                denied(ControllerRole.ADMIN) ?: controllers.renameDevice(readBody())
            session.method == Method.GET && path == "/calendars" -> calendars.list()
            session.method == Method.POST && path == "/calendars/bind" ->
                calendars.bind(readBody())
            session.method == Method.POST && path == "/calendars/unbind" ->
                calendars.unbind(readBody())
            session.method == Method.POST && path == "/calendars/share" ->
                calendars.share(readBody())
            session.method == Method.POST && path == "/calendars/revoke" ->
                calendars.revoke(readBody())
            session.method == Method.POST && path == "/calendars/visibility" ->
                calendars.visibility(readBody())
            session.method == Method.POST && path == "/settings" ->
                denied(ControllerRole.ADMIN) ?: settingsRoutes.apply(readBody())
            session.method == Method.POST && path == "/feeds" ->
                denied(ControllerRole.ADMIN) ?: settingsRoutes.feeds(readBody())
            session.method == Method.GET && path == "/events" -> events.list()
            session.method == Method.POST && path == "/events" ->
                denied(ControllerRole.EDITOR) ?: events.apply(readBody())
            session.method == Method.POST && path == "/photo" ->
                denied(ControllerRole.ADMIN) ?: hub.photo()
            session.method == Method.POST && path == "/message" ->
                denied(ControllerRole.EDITOR) ?: hub.message(readBody())
            session.method == Method.POST && path == "/refresh" ->
                denied(ControllerRole.ADMIN) ?: hub.refresh()
            else -> json(Response.Status.NOT_FOUND, JSONObject().put("error", "unknown route"))
        }
    }

    /** Null when the caller may continue; a signed 403 otherwise. */
    private fun denied(min: ControllerRole): Response? =
        if (currentRole().atLeast(min)) null
        else forbidden("requires ${min.name.lowercase()} role")

    private fun currentRole(): ControllerRole = lan.caller?.role ?: ControllerRole.OWNER

    /**
     * Bootstrap rule: while no controller is paired the wall stays open, so an
     * install that predates pairing keeps working. Once one phone is paired,
     * every non-pair route requires a valid signature from a known controller.
     */
    private fun checkAuth(
        session: IHTTPSession,
        path: String,
        body: ByteArray,
        wantsSealed: Boolean,
    ): Response? {
        if (path.startsWith("/pair")) return null
        val paired = runBlocking { settings.pairedControllers() }
        if (paired.isEmpty()) return null

        val fingerprint = session.headers["x-mb-fp"] ?: return unauthorized("pairing required")
        val timestamp = session.headers["x-mb-ts"]?.toLongOrNull()
            ?: return unauthorized("missing timestamp")
        val nonce = session.headers["x-mb-nonce"] ?: return unauthorized("missing nonce")
        val signature = session.headers["x-mb-sig"] ?: return unauthorized("missing signature")
        val controller = paired.firstOrNull { it.fingerprint == fingerprint }
            ?: return unauthorized("unknown controller")

        val signed = SignedRequest(fingerprint, timestamp, nonce, signature)
        // Verify first, then consume the nonce: an unauthenticated caller must
        // not be able to fill the replay table with junk nonces.
        if (!RequestAuth.verify(controller.publicIdentity(), session.method.name, path, body, signed)) {
            return unauthorized("bad signature")
        }
        val now = System.currentTimeMillis() / 1000
        if (!replayGuard.accept(fingerprint, nonce, now)) {
            return unauthorized("replayed request")
        }
        lan.caller = RequestContext(
            fingerprint = controller.fingerprint,
            controllerName = controller.name,
            role = controller.role,
            nonce = nonce,
            sealed = wantsSealed,
            method = session.method.name,
            path = path,
            publicIdentity = controller.publicIdentity(),
        )
        return null
    }

    /** Signs `ts + nonce + sha256(body)` so the phone can verify the wall. */
    private fun signResponse(response: Response) {
        val caller = lan.caller ?: return
        val body = responseBody.get() ?: return
        addResponseSignature(response, body, caller.nonce)
    }

    private fun addResponseSignature(response: Response, body: String, nonce: String) {
        val timestamp = System.currentTimeMillis() / 1000
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(body.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val payload = "$timestamp\n$nonce\n$digest".toByteArray(Charsets.UTF_8)
        val signature = runCatching {
            Base64.getUrlEncoder().withoutPadding()
                .encodeToString(runBlocking { settings.identity() }.sign(payload))
        }.getOrNull() ?: return
        response.addHeader("X-MB-WALL-TS", timestamp.toString())
        response.addHeader("X-MB-WALL-SIG", signature)
    }

    /** Seals the body when the caller asked for it, and signs accordingly. */
    private fun render(status: Response.Status, body: JSONObject): Response {
        val text = body.toString()
        val caller = lan.caller
        val recipient = caller?.publicIdentity
        if (caller != null && caller.sealed && recipient != null) {
            val cipher = runBlocking { settings.identity() }.seal(
                recipient,
                text.toByteArray(Charsets.UTF_8),
                SealedEnvelope.responseContext(caller.method, caller.path, caller.fingerprint),
            )
            val resp = newFixedLengthResponse(
                status, "application/json", SealedEnvelope.wrap(cipher),
            )
            resp.addHeader("Access-Control-Allow-Origin", "*")
            resp.addHeader(SealedEnvelope.HEADER, "1")
            // The signature covers the plaintext, so the phone verifies the
            // content it actually parses.
            addResponseSignature(resp, text, caller.nonce)
            return resp
        }
        // The response signer hashes exactly these bytes.
        responseBody.set(text)
        val resp = newFixedLengthResponse(status, "application/json", text)
        resp.addHeader("Access-Control-Allow-Origin", "*")
        return resp
    }

    private fun badRequest(message: String): Response =
        json(Response.Status.BAD_REQUEST, JSONObject().put("error", message))

    private fun unauthorized(message: String): Response =
        json(Response.Status.UNAUTHORIZED, JSONObject().put("error", message))

    private fun forbidden(message: String): Response =
        json(Response.Status.FORBIDDEN, JSONObject().put("error", message))

    private fun json(status: Response.Status, body: JSONObject): Response = render(status, body)

    /**
     * Reads exactly Content-Length bytes: readBytes() waits for EOF, which
     * never arrives on a keep-alive connection.
     */
    private fun readRequestBytes(session: IHTTPSession): ByteArray {
        val declared = session.headers["content-length"]?.toLongOrNull() ?: 0L
        if (declared <= 0L) return ByteArray(0)
        if (declared > MAX_PHOTO_BYTES) throw IOException("body too large")
        val bytes = ByteArray(declared.toInt())
        var read = 0
        while (read < bytes.size) {
            val n = session.inputStream.read(bytes, read, bytes.size - read)
            if (n < 0) break
            read += n
        }
        if (read != bytes.size) throw IOException("incomplete body")
        return bytes
    }

    private fun readBody(): JSONObject {
        val raw = requestBody.get() ?: ByteArray(0)
        if (raw.isEmpty()) return JSONObject()
        return JSONObject(String(raw, Charsets.UTF_8))
    }
}
