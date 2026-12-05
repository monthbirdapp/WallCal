package com.monthbird.app.hub.lan

import dcc.v0.HubApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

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

        /** Hold time when the client does not ask for one. */
        const val DEFAULT_LIVE_WAIT_S = 15L
        /** Upper bound; a longer hold would starve the worker pool. */
        const val MAX_LIVE_WAIT_S = 25L
    }

    /** Delta since a revision: ids and actions only; entities come from /status. */
    fun sync(params: Map<String, String>): LanResponse {
        val since = params["since"]?.toLongOrNull() ?: 0L
        val result = ctx.journal.since(since)
        val delta = HubApi.SyncDelta.newBuilder()
            .setRevision(result.revision)
            .setSnapshotRequired(result.snapshotRequired)
        result.changes.forEach { change ->
            delta.addChanges(
                HubApi.JournalChange.newBuilder()
                    .setRev(change.rev)
                    .setOpId(change.opId.orEmpty())
                    .setActorFp(change.actorFp.orEmpty())
                    .setType(change.type)
                    .setEntityId(change.entityId)
                    .setAction(change.action)
                    .setTimestamp(change.timestamp)
                    .build()
            )
        }
        return respond(
            HubApi.SyncResponse.newBuilder().setOk(true).setDelta(delta.build()).build(),
        )
    }

    /**
     * Long poll: hold the request until the revision passes `since` or `wait`
     * seconds elapse, then let the controller re-fetch its snapshot.
     *
     * The default is 15 seconds rather than 25, because behind a tunnel this
     * connection is held by an edge that has its own read timeout. Many reverse
     * proxies default to 30s or 60s and a household's own nginx is under no
     * obligation to agree with ours; a hold that outlives the proxy is not a
     * long poll, it is a dropped socket the client reads as "hub went away".
     * Fifteen leaves room for the common edges while still being a long poll.
     *
     * The cap stays 25: a much longer hold starves the fixed worker pool, and
     * every change is also visible to the next poll one interval later.
     */
    fun live(params: Map<String, String>): LanResponse {
        val since = params["since"]?.toLongOrNull() ?: 0L
        val waitSeconds = (params["wait"]?.toLongOrNull() ?: DEFAULT_LIVE_WAIT_S)
            .coerceIn(1L, MAX_LIVE_WAIT_S)
        val changedRev = ctx.journal.waitUntil(since, waitSeconds * 1000)
        return respond(
            HubApi.LiveResponse.newBuilder()
                .setOk(true)
                .setRevision(currentRevision())
                .setChanged(changedRev != null)
                .build(),
        )
    }

    /** Message board: a phone posts a note shown on the wall's screensaver. */
    fun message(request: HubApi.MessageWrite): LanResponse {
        val text = request.text.trim()
        if (text.isEmpty()) return badRequest("empty text")
        return withGate(request.context) { opId ->
            runBlocking { ctx.store.addMessage(text, System.currentTimeMillis()) }
            ctx.bump(type = "message", action = "upsert", opId = opId)
            ack()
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
        return respond(
            HubApi.PhotoResponse.newBuilder()
                .setOk(true)
                .setPhotos(ctx.media.photoCount())
                .setRevision(currentRevision())
                .build(),
        )
    }

    fun refresh(): LanResponse {
        ctx.appScope.launch { ctx.feeds.refreshAll(force = true) }
        ctx.bump()
        return respond(HubApi.AckResponse.newBuilder().setOk(true).build())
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
