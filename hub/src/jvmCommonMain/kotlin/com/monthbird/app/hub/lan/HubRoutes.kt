package com.monthbird.app.hub.lan

import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * Everything about the hub itself rather than its content: the change journal,
 * the long poll, messages, photos and a manual refresh.
 *
 * Query parameters arrive as a plain map so the class has no HTTP type in its
 * signature; any host can call it.
 */
class HubRoutes(ctx: LanContext) : Routes(ctx) {

    companion object {
        private const val MAX_PHOTO_BYTES = 12 * 1024 * 1024
    }

    /** Delta since a revision: ids and actions only; entities come from /status. */
    fun sync(params: Map<String, String>): LanResponse {
        val since = params["since"]?.toLongOrNull() ?: 0L
        val result = ctx.journal.since(since)
        val changes = JSONArray().apply {
            result.changes.forEach { change ->
                put(
                    JSONObject()
                        .put("rev", change.rev)
                        .put("op_id", change.opId ?: "")
                        .put("actor_fp", change.actorFp ?: "")
                        .put("type", change.type)
                        .put("entity_id", change.entityId)
                        .put("action", change.action)
                        .put("timestamp", change.timestamp)
                )
            }
        }
        return json(
            LanResponse.OK,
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
    fun live(params: Map<String, String>): LanResponse {
        val since = params["since"]?.toLongOrNull() ?: 0L
        val waitSeconds = (params["wait"]?.toLongOrNull() ?: 20L).coerceIn(1L, 25L)
        val changedRev = ctx.journal.waitUntil(since, waitSeconds * 1000)
        return json(
            LanResponse.OK,
            JSONObject()
                .put("ok", true)
                .put("revision", currentRevision())
                .put("changed", changedRev != null),
        )
    }

    /** Message board: a phone posts a note shown on the wall's screensaver. */
    fun message(body: JSONObject): LanResponse {
        val text = body.optString("text", "").trim()
        if (text.isEmpty()) return badRequest("empty text")
        return withGate(body) { opId ->
            runBlocking { ctx.store.addMessage(text, System.currentTimeMillis()) }
            ctx.bump(type = "message", action = "upsert", opId = opId)
            okRevision()
        }
    }

    /** Phone pushes one photo as a raw body with an image content type. */
    fun photo(): LanResponse {
        val bytes = ctx.rawBody
        if (bytes.isEmpty()) return badRequest("missing photo body")
        if (bytes.size > MAX_PHOTO_BYTES) return badRequest("photo too large (max 12 MB)")
        val ext = imageExtension(bytes) ?: return badRequest("unsupported image format")
        runBlocking { ctx.media.savePhoto(bytes, ext) }
        ctx.bump()
        return json(
            LanResponse.OK,
            JSONObject()
                .put("ok", true)
                .put("photos", ctx.media.photoCount())
                .put("revision", currentRevision()),
        )
    }

    fun refresh(): LanResponse {
        ctx.appScope.launch { ctx.feeds.refreshAll(force = true) }
        ctx.bump()
        return json(LanResponse.OK, JSONObject().put("ok", true))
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
}
