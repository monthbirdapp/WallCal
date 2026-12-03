package com.monthbird.app.lan

import com.monthbird.app.data.ReminderScheduler
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Response
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * Everything that is about the hub itself rather than its content: the change
 * journal, the long poll, messages, photos and a manual refresh.
 */
class HubRoutes(ctx: LanContext) : Routes(ctx) {

    companion object {
        private const val MAX_PHOTO_BYTES = 12L * 1024 * 1024
    }

    /** Delta since a revision: ids and actions only; entities come from /status. */
    fun sync(session: IHTTPSession): Response {
        val since = session.parameters["since"]?.firstOrNull()?.toLongOrNull() ?: 0L
        val result = ctx.journal.since(since)
        val changes = JSONArray().apply { result.changes.forEach { put(it.toJson()) } }
        return json(
            Response.Status.OK,
            JSONObject()
                .put("ok", true)
                .put("revision", result.revision)
                .put("snapshot_required", result.snapshotRequired)
                .put("changes", changes),
        )
    }

    /**
     * Long poll: hold the request until the revision passes `since` or `wait`
     * seconds elapse, then let the controller re-fetch its snapshot.
     */
    fun live(session: IHTTPSession): Response {
        val since = session.parameters["since"]?.firstOrNull()?.toLongOrNull() ?: 0L
        val waitSeconds = (session.parameters["wait"]?.firstOrNull()?.toLongOrNull() ?: 20L)
            .coerceIn(1L, 25L)
        val changedRev = ctx.journal.waitUntil(since, waitSeconds * 1000)
        return json(
            Response.Status.OK,
            JSONObject()
                .put("ok", true)
                .put("revision", currentRevision())
                .put("changed", changedRev != null),
        )
    }

    /** Message board: a phone posts a note shown on the wall's screensaver. */
    fun message(body: JSONObject): Response {
        val text = body.optString("text", "").trim()
        if (text.isEmpty()) return badRequest("empty text")
        return withGate(body) { opId ->
            runBlocking { ctx.settings.addMessage(text, System.currentTimeMillis()) }
            ctx.bump(type = "message", action = "upsert", opId = opId)
            okRevision()
        }
    }

    /** Phone pushes one photo as a raw body with an image content type. */
    fun photo(): Response {
        val bytes = ctx.rawBody
        if (bytes.isEmpty()) return badRequest("missing photo body")
        if (bytes.size > MAX_PHOTO_BYTES) return badRequest("photo too large (max 12 MB)")
        val ext = imageExtension(bytes) ?: return badRequest("unsupported image format")
        val dir = java.io.File(ctx.appContext.filesDir, "screensaver")
        dir.mkdirs()
        java.io.File(dir, "upload_%d.%s".format(System.currentTimeMillis(), ext))
            .writeBytes(bytes)
        ctx.bump()
        return json(
            Response.Status.OK,
            JSONObject()
                .put("ok", true)
                .put("photos", photoCount())
                .put("revision", currentRevision()),
        )
    }

    fun refresh(): Response {
        ctx.appScope.launch { ctx.repo.refreshAll(force = true) }
        ctx.bump()
        return json(Response.Status.OK, JSONObject().put("ok", true))
    }

    /** Content sniffing only: a phone may not send a MIME type we trust. */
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

    private fun photoCount(): Int =
        java.io.File(ctx.appContext.filesDir, "screensaver").listFiles()?.size ?: 0
}
