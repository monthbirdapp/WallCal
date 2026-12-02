package com.monthbird.app.lan

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import com.monthbird.app.data.IcsRepository
import com.monthbird.app.data.LocalEvent
import com.monthbird.app.data.SettingsStore
import com.monthbird.app.data.ViewMode
import com.monthbird.app.pairing.PairedController
import com.monthbird.app.pairing.Pairing
import com.monthbird.app.pairing.PairingPayload
import com.monthbird.app.pairing.PairingRequest
import com.monthbird.app.pairing.ReplayGuard
import com.monthbird.app.pairing.RequestAuth
import com.monthbird.app.pairing.SignedRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64

/**
 * LAN control surface (device shadow): the phone control app drives this API.
 * Message shapes mirror the device-calendar-core shadow contract — `desired`
 * is what the controller wants, `reported` is what the wall unit is.
 * Mutations bump `revision` so controllers can detect stale reads.
 */
class ControlServer(
    private val context: Context,
    private val appScope: CoroutineScope,
    port: Int = DEFAULT_PORT,
) : NanoHTTPD(port) {

    companion object {
        const val DEFAULT_PORT = 8734
        private const val REVISION_KEY = "lan.revision"
        private const val MAX_PHOTO_BYTES = 12L * 1024 * 1024
    }

    private val settings = SettingsStore.get(context)
    private val repo = IcsRepository.get(context)

    private val bootTime: Long = System.currentTimeMillis()

    /**
     * NanoHTTPD hands handlers a live stream, but signatures cover the exact
     * body bytes, so the body is read once here and handed to the router.
     * [RequestContext] carries what the response signer needs.
     */
    private val requestBody = ThreadLocal<ByteArray?>()
    private val requestContext = ThreadLocal<RequestContext?>()
    private val responseBody = ThreadLocal<String?>()
    private val replayGuard = ReplayGuard()

    private data class RequestContext(val controllerName: String, val nonce: String)

    @Throws(IOException::class)
    fun startServing() {
        start(SOCKET_READ_TIMEOUT, false)
    }

    override fun serve(session: IHTTPSession): Response {
        requestBody.remove()
        requestContext.remove()
        responseBody.remove()
        return try {
            val body = if (session.method == Method.POST) readRequestBytes(session) else ByteArray(0)
            requestBody.set(body)
            val path = session.uri.trimEnd('/')
            val response = checkAuth(session, path, body) ?: route(session)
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
            requestContext.remove()
            responseBody.remove()
        }
    }

    private fun route(session: IHTTPSession): Response {
        val path = session.uri.trimEnd('/')
        return when {
            session.method == Method.POST && path == "/pair" -> pair(readBody())
            session.method == Method.GET && path == "/status" -> status()
            session.method == Method.POST && path == "/settings" -> applySettings(readBody())
            session.method == Method.POST && path == "/feeds" -> applyFeeds(readBody())
            session.method == Method.GET && path == "/events" -> eventsList()
            session.method == Method.POST && path == "/events" -> applyEvents(readBody())
            session.method == Method.POST && path == "/photo" -> uploadPhoto()
            session.method == Method.POST && path == "/message" -> postMessage(readBody())
            session.method == Method.POST && path == "/refresh" -> {
                readBody() // drain the body; keep-alive would misparse it as the next request
                triggerRefresh()
            }
            else -> json(Response.Status.NOT_FOUND, JSONObject().put("error", "unknown route"))
        }
    }

    /**
     * Bootstrap rule: while no controller is paired the wall stays open, so
     * existing installs keep working. Once one phone is paired every non-pair
     * route requires a valid signature from a known controller.
     */
    private fun checkAuth(session: IHTTPSession, path: String, body: ByteArray): Response? {
        if (path.startsWith("/pair")) return null
        val paired = runBlocking { settings.pairedControllers() }
        if (paired.isEmpty()) return null

        val fingerprint = session.headers["x-mb-fp"] ?: return unauthorized("pairing required")
        val timestamp = session.headers["x-mb-ts"]?.toLongOrNull() ?: return unauthorized("missing timestamp")
        val nonce = session.headers["x-mb-nonce"] ?: return unauthorized("missing nonce")
        val signature = session.headers["x-mb-sig"] ?: return unauthorized("missing signature")
        val controller = paired.firstOrNull { it.fingerprint == fingerprint }
            ?: return unauthorized("unknown controller")

        val signed = SignedRequest(fingerprint, timestamp, nonce, signature)
        if (!RequestAuth.verify(controller.publicIdentity(), session.method.name, path, body, signed)) {
            return unauthorized("bad signature")
        }
        val now = System.currentTimeMillis() / 1000
        if (!replayGuard.accept(fingerprint, nonce, now)) return unauthorized("replayed request")
        requestContext.set(RequestContext(controller.name, nonce))
        return null
    }

    /** Signs `ts + nonce + sha256(body)` so the phone can verify the wall. */
    private fun signResponse(response: Response) {
        val ctx = requestContext.get() ?: return
        val body = responseBody.get() ?: return
        val timestamp = System.currentTimeMillis() / 1000
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(body.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val payload = "$timestamp\n${ctx.nonce}\n$digest".toByteArray(Charsets.UTF_8)
        val signature = runCatching {
            Base64.getUrlEncoder().withoutPadding()
                .encodeToString(runBlocking { settings.identity() }.sign(payload))
        }.getOrNull() ?: return
        response.addHeader("X-MB-WALL-TS", timestamp.toString())
        response.addHeader("X-MB-WALL-SIG", signature)
    }

    private fun pair(body: JSONObject): Response {
        val unitId = body.optString("unit_id").trim()
        val signKey = body.optString("sign_key")
        val sealKey = body.optString("seal_key")
        val proof = body.optString("proof")
        val timestamp = body.optLong("timestamp", 0L)
        if (unitId.isEmpty() || signKey.isEmpty() || sealKey.isEmpty() || proof.isEmpty() || timestamp <= 0) {
            return badRequest("incomplete pairing request")
        }

        val wallIdentity = runBlocking { settings.identity() }
        val storedUnit = runBlocking { settings.unitId() }
        if (unitId != storedUnit) return unauthorized("unknown unit")
        val secret = runBlocking { settings.pairingSecret() }
        val wall = wallIdentity.publicIdentity()
        val payload = PairingPayload(storedUnit, "", DEFAULT_PORT, wall.signKey, wall.sealKey, secret)
        val request = PairingRequest(
            unitId = unitId,
            name = body.optString("name", "Phone"),
            phoneSignKey = signKey,
            phoneSealKey = sealKey,
            timestamp = timestamp,
            proof = proof,
        )
        val controller = Pairing.verify(payload, wallIdentity, request)
            ?: return unauthorized("pairing proof rejected")

        runBlocking {
            settings.addPairedController(controller)
            // A code is single-use; the wall UI renders a fresh QR next time.
            settings.rotatePairingSecret()
        }
        bumpRevision()
        return json(
            Response.Status.OK,
            JSONObject()
                .put("ok", true)
                .put("unit_id", storedUnit)
                .put("wall_fp", wall.fingerprint()),
        )
    }

    private fun status(): Response {
        val (feeds, keepScreenOn, lastSync, brightness, viewMode, skin, reminders) = runBlocking {
            runCatching {
                SuspendedState(
                    repo.feedsFlow.first(),
                    settings.keepScreenOnFlow.first(),
                    settings.lastSyncFlow.first(),
                    settings.brightnessFlow.first(),
                    settings.viewModeFlow.first(),
                    settings.skinFlow.first(),
                    settings.remindersFlow.first(),
                )
            }.getOrDefault(SuspendedState())
        }
        val display = runBlocking {
            runCatching {
                DisplaySettingsState(
                    fontScale = settings.fontScaleFlow.first(),
                    uiScale = settings.uiScaleFlow.first(),
                    language = settings.languageFlow.first(),
                    timezone = settings.timezoneFlow.first(),
                    clock24 = settings.clock24Flow.first(),
                    weekStart = settings.weekStartFlow.first(),
                    tempUnit = settings.tempUnitFlow.first(),
                )
            }.getOrDefault(DisplaySettingsState())
        }
        val body = JSONObject()
            .put("protocol_version", 0)
            .put("unit_id", runBlocking { settings.unitId() })
            .put("revision", currentRevision())
            .put("reported", JSONObject()
                .put("keep_screen_on", keepScreenOn)
                .put("brightness", brightness)
                .put("view_mode", viewMode.name.lowercase())
                .put("skin", skin)
                .put("reminders_enabled", reminders)
                .put("screensaver", runBlocking { settings.screensaverFlow.first() })
                .put("screensaver_interval_s", runBlocking { settings.ssIntervalFlow.first() })
                .put("screensaver_idle_min", runBlocking { settings.ssIdleMinFlow.first() })
                .put("screensaver_mode", runBlocking { settings.ssModeFlow.first() })
                .put("screensaver_photos", photoCount())
                .put("display", JSONObject()
                    .put("font_scale", display.fontScale)
                    .put("ui_scale", display.uiScale)
                    // Native logical panel size: lets the controller build the
                    // same ratio-locked resolution list the wall offers.
                    .put("panel_w", context.resources.configuration.screenWidthDp)
                    .put("panel_h", context.resources.configuration.screenHeightDp)
                    .put("language", display.language)
                    .put("timezone", display.timezone)
                    .put("clock_24", display.clock24)
                    .put("week_start", display.weekStart)
                    .put("temp_unit", display.tempUnit))
                .put("feeds", JSONArray(feeds))
                .put("local_events", eventsArray(runBlocking {
                    runCatching { settings.localEventsFlow.first() }.getOrDefault(emptyList())
                }))
                .put("last_sync", lastSync)
                .put("uptime_ms", System.currentTimeMillis() - bootTime))
        return json(Response.Status.OK, body)
    }

    private data class SuspendedState(
        val feeds: List<String> = emptyList(),
        val keepScreenOn: Boolean = true,
        val lastSync: Long = 0L,
        val brightness: Int = SettingsStore.DEFAULT_BRIGHTNESS,
        val viewMode: ViewMode = ViewMode.MONTH,
        val skin: String = "classic",
        val reminders: Boolean = true,
    )

    private data class DisplaySettingsState(
        val fontScale: String = "1.0",
        val uiScale: String = "1.0",
        val language: String = "",
        val timezone: String = "",
        val clock24: Boolean = true,
        val weekStart: String = "",
        val tempUnit: String = "C",
    )

    private fun applySettings(body: JSONObject): Response {
        val desired = body.optJSONObject("desired") ?: return badRequest("missing desired")
        if (desired.has("keep_screen_on")) {
            val value = desired.getBoolean("keep_screen_on")
            runBlocking { settings.setKeepScreenOn(value) }
        }
        if (desired.has("brightness")) {
            val value = desired.optInt("brightness", -1)
            if (value !in 1..100) return badRequest("brightness must be 1..100")
            runBlocking { settings.setBrightness(value) }
        }
        if (desired.has("view_mode")) {
            val mode = ViewMode.from(desired.optString("view_mode"))
            runBlocking { settings.setViewMode(mode) }
        }
        if (desired.has("skin")) {
            val raw = desired.optString("skin", "classic").uppercase()
            val skin = com.monthbird.app.ui.theme.Skin.entries
                .firstOrNull { it.name == raw } ?: return badRequest("unknown skin")
            runBlocking { settings.setSkin(skin.name.lowercase()) }
        }
        if (desired.has("reminders_enabled")) {
            val value = desired.getBoolean("reminders_enabled")
            runBlocking { settings.setReminders(value) }
            appScope.launch { com.monthbird.app.data.ReminderScheduler.reschedule(context) }
        }
        if (desired.has("screensaver")) {
            runBlocking { settings.setScreensaver(desired.getBoolean("screensaver")) }
        }
        if (desired.has("screensaver_interval_s")) {
            val secs = desired.optInt("screensaver_interval_s", -1)
            if (secs !in 15..3600) return badRequest("screensaver_interval_s must be 15..3600")
            runBlocking { settings.setSsInterval(secs) }
        }
        if (desired.has("screensaver_idle_min")) {
            val mins = desired.optInt("screensaver_idle_min", -1)
            if (mins !in 1..60) return badRequest("screensaver_idle_min must be 1..60")
            runBlocking { settings.setSsIdleMin(mins) }
        }
        if (desired.has("screensaver_mode")) {
            val mode = desired.optString("screensaver_mode")
            if (mode !in setOf("sequence", "shuffle")) {
                return badRequest("screensaver_mode must be \"sequence\" or \"shuffle\"")
            }
            runBlocking { settings.setSsMode(mode) }
        }
        desired.optJSONObject("display")?.let { d -> applyDisplaySettings(d)?.let { return it } }
        bumpRevision()
        return json(Response.Status.OK, JSONObject().put("ok", true).put("revision", currentRevision()))
    }

    /**
     * Display/localization settings (same shape as /status reported.display).
     * Returns a non-null error response when a value is invalid.
     */
    private fun applyDisplaySettings(d: JSONObject): Response? {
        if (d.has("font_scale")) {
            val raw = d.optString("font_scale")
            if (com.monthbird.app.ui.theme.AppType.SCALES.none { it.toString() == raw }) {
                return badRequest("font_scale must be one of 0.85/1.0/1.15/1.3")
            }
            runBlocking { settings.setFontScale(raw) }
        }
        if (d.has("ui_scale")) {
            val parsed = d.optString("ui_scale").toFloatOrNull()
            if (parsed == null || parsed !in 1.0f..4.0f) {
                return badRequest("ui_scale must be a number in 1.0..4.0")
            }
            runBlocking {
                settings.setUiScale(
                    com.monthbird.app.data.DisplayScale.formatScale(parsed)
                )
            }
        }
        if (d.has("language")) {
            val raw = d.optString("language")
            if (raw.isNotEmpty() && raw !in setOf("en", "zh-CN")) {
                return badRequest("language must be \"\", \"en\" or \"zh-CN\"")
            }
            runBlocking { settings.setLanguage(raw) }
        }
        if (d.has("timezone")) {
            val raw = d.optString("timezone").trim()
            if (raw.isNotEmpty() && runCatching { java.time.ZoneId.of(raw) }.isFailure) {
                return badRequest("unknown timezone id")
            }
            runBlocking { settings.setTimezone(raw) }
        }
        if (d.has("clock_24")) {
            runBlocking { settings.setClock24(d.getBoolean("clock_24")) }
        }
        if (d.has("week_start")) {
            val raw = d.optString("week_start")
            if (raw !in setOf("", "monday", "sunday")) {
                return badRequest("week_start must be \"\", \"monday\" or \"sunday\"")
            }
            runBlocking { settings.setWeekStart(raw) }
        }
        if (d.has("temp_unit")) {
            runBlocking { settings.setTempUnit(d.optString("temp_unit")) }
        }
        return null
    }

    private fun applyFeeds(body: JSONObject): Response {
        val add = body.optString("add", "").trim()
        val remove = body.optString("remove", "").trim()
        if (add.isEmpty() && remove.isEmpty()) return badRequest("nothing to do")
        runBlocking {
            if (add.isNotEmpty()) repo.addFeed(add)
            if (remove.isNotEmpty()) repo.removeFeed(remove)
            repo.refreshAll(force = true)
        }
        bumpRevision()
        return json(Response.Status.OK, JSONObject().put("ok", true).put("revision", currentRevision()))
    }

    /** Local events: the phone is the primary editor, the wall displays them. */
    private fun eventsList(): Response {
        val events = runBlocking {
            runCatching { settings.localEventsFlow.first() }.getOrDefault(emptyList())
        }
        return json(Response.Status.OK, JSONObject()
            .put("ok", true)
            .put("revision", currentRevision())
            .put("events", eventsArray(events)))
    }

    private fun applyEvents(body: JSONObject): Response {
        val add = body.optJSONObject("add")
        val remove = body.optString("remove", "").trim()
        if (add == null && remove.isEmpty()) return badRequest("nothing to do")
        if (add != null) {
            val event = LocalEvent.fromJson(add) ?: return badRequest("invalid event")
            runBlocking { settings.addLocalEvent(event) }
        }
        if (remove.isNotEmpty()) {
            runBlocking { settings.removeLocalEvent(remove) }
        }
        bumpRevision()
        return json(Response.Status.OK, JSONObject().put("ok", true).put("revision", currentRevision()))
    }

    /**
     * Phone pushes one photo as a raw body with an image content type. Bytes
     * are appended to the screensaver directory; existing photos are kept.
     */
    private fun uploadPhoto(): Response {
        val bytes = requestBody.get() ?: ByteArray(0)
        if (bytes.isEmpty()) return badRequest("missing photo body")
        if (bytes.size > MAX_PHOTO_BYTES) return badRequest("photo too large (max 12 MB)")
        val ext = imageExtension(bytes) ?: return badRequest("unsupported image format")
        val dir = java.io.File(context.filesDir, "screensaver")
        dir.mkdirs()
        java.io.File(dir, "upload_%d.%s".format(System.currentTimeMillis(), ext)).writeBytes(bytes)
        bumpRevision()
        return json(Response.Status.OK, JSONObject()
            .put("ok", true)
            .put("photos", photoCount())
            .put("revision", currentRevision()))
    }

    private fun imageExtension(bytes: ByteArray): String? {
        if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
        ) return "jpg"
        if (bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        ) return "png"
        if (bytes.size >= 12 &&
            bytes.copyOfRange(0, 4).toString(Charsets.US_ASCII) == "RIFF" &&
            bytes.copyOfRange(8, 12).toString(Charsets.US_ASCII) == "WEBP"
        ) return "webp"
        if (bytes.size >= 6 &&
            bytes.copyOfRange(0, 3).toString(Charsets.US_ASCII) == "GIF"
        ) return "gif"
        return null
    }

    private fun eventsArray(events: List<LocalEvent>): JSONArray =
        JSONArray().apply { events.forEach { put(it.toJson()) } }

    /** Message board: phone posts a note shown on the wall's screensaver. */
    private fun postMessage(body: JSONObject): Response {
        val text = body.optString("text", "").trim()
        if (text.isEmpty()) return badRequest("empty text")
        runBlocking { settings.addMessage(text, System.currentTimeMillis()) }
        bumpRevision()
        return json(Response.Status.OK, JSONObject().put("ok", true).put("revision", currentRevision()))
    }

    private fun triggerRefresh(): Response {
        appScope.launch { repo.refreshAll(force = true) }
        bumpRevision()
        return json(Response.Status.OK, JSONObject().put("ok", true))
    }

    // ------------------------------------------------------------ helpers

    /** Number of photos stored for the screensaver (the wall reuses them). */
    private fun photoCount(): Int =
        java.io.File(context.filesDir, "screensaver").listFiles()?.size ?: 0

    private fun badRequest(message: String): Response =
        json(Response.Status.BAD_REQUEST, JSONObject().put("error", message))

    private fun unauthorized(message: String): Response =
        json(Response.Status.UNAUTHORIZED, JSONObject().put("error", message))

    private fun json(status: Response.Status, body: JSONObject): Response {
        val text = body.toString()
        // The response signer hashes exactly these bytes.
        responseBody.set(text)
        val resp = newFixedLengthResponse(status, "application/json", text)
        resp.addHeader("Access-Control-Allow-Origin", "*")
        return resp
    }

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

    private fun currentRevision(): Long =
        context.getSharedPreferences("lan", Context.MODE_PRIVATE).getLong(REVISION_KEY, 0L)

    private fun bumpRevision() {
        context.getSharedPreferences("lan", Context.MODE_PRIVATE)
            .edit().putLong(REVISION_KEY, currentRevision() + 1).apply()
    }
}
