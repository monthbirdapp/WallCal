package com.monthbird.app.hub.lan

import com.monthbird.app.hub.relay.RelayLink
import com.monthbird.app.hub.relay.RelayRequest
import com.monthbird.app.hub.relay.RelayResponse
import com.monthbird.app.relay.RelayPolicy

/**
 * What a sub-hub does with a request: serve a cached copy, or forward it.
 *
 * The decisions are in `:core` (`RelayPolicy`) and tested there; this class is
 * the wiring. It exists at all because the alternative — a `if (isRelay)` in
 * every route — would put the same rule in fifteen places and let one route
 * forget it, which on a relay means a content write applied locally and two
 * versions of the family calendar.
 *
 * Reads are cached in memory only. That is deliberate: the cache holds the
 * parent's answer to one exact request, and a disk copy would need an eviction
 * policy, a schema and a migration to save a round trip that only matters
 * during an outage. An outage that outlives a process restart is an outage the
 * household will notice anyway; the cache is here to make a WAN blink
 * invisible, not to be a second database.
 */
class RelayRoutes(
    private val ctx: LanContext,
    private val relay: RelayLink,
) {

    private data class Cached(
        val body: ByteArray,
        val contentType: String,
        val status: Int,
        /** The parent revision this answer was built from, when it says so. */
        val revision: Long?,
        val fetchedAtS: Long,
    )

    /**
     * Answers are keyed by method+path+query, because that is exactly what was
     * asked. Answering a different query from one entry is how a December page
     * gets served for January.
     */
    private val cache = object : LinkedHashMap<String, Cached>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>) =
            size > MAX_ENTRIES
    }

    private fun key(method: String, path: String, query: String) = "$method $path?$query"

    /**
     * Handles a read that comes from the parent.
     *
     * A cache hit is returned as-is; a miss (or a hit that the parent has since
     * moved past) is refreshed. When the parent is unreachable the last copy is
     * served with `X-MB-Relay: stale`, or a 503 when there is nothing usable —
     * never a blank 200, because a phone cannot tell "no events" from "did not
     * ask".
     */
    fun read(method: String, path: String, params: Map<String, String>, body: ByteArray): LanResponse {
        val query = encodeQuery(params)
        val k = key(method, path, query)
        val now = System.currentTimeMillis() / 1000
        val hit = synchronized(cache) { cache[k] }

        val parentRev = ctx.revision()
        val freshness = RelayPolicy.freshness(hit?.revision, parentRev, hit?.fetchedAtS ?: 0, now)
        if (hit != null && freshness == RelayPolicy.Freshness.FRESH) {
            return replay(hit, stale = false)
        }

        val reply = relay.send(RelayRequest(method, path, query, acceptHeader(), body, false))
        return when (reply) {
            is RelayResponse.Ok -> {
                if (reply.status in 200..299) {
                    val entry = Cached(
                        body = reply.body,
                        contentType = reply.contentType,
                        status = reply.status,
                        revision = revisionOf(path, reply.body),
                        fetchedAtS = now,
                    )
                    synchronized(cache) { cache[k] = entry }
                    replay(entry, stale = false)
                } else {
                    // A real refusal from the parent (404, 403) is its answer,
                    // not ours to replace with a stale copy: reporting success
                    // over a refusal is how a household sees data it may not.
                    LanResponse(reply.status, reply.body, reply.contentType)
                }
            }
            is RelayResponse.Failed -> when {
                // A recent-enough copy beats an error page.
                hit != null && RelayPolicy.freshness(
                    hit.revision, null, hit.fetchedAtS, now,
                ) != RelayPolicy.Freshness.COLD -> replay(hit, stale = true)
                else -> Wire.error(
                    LanResponse.INTERNAL_ERROR,
                    "the parent hub is unreachable: ${reply.reason}",
                    protobuf = ctx.wantsProtobuf(),
                )
            }
        }
    }

    /**
     * Forwards a write to the parent and returns its answer.
     *
     * No local application, no queue. A write that is applied here would be a
     * second version of the truth, and a queued one would be applied against a
     * revision this hub never saw. So the answer is either the parent's or an
     * explicit refusal that says nothing was saved.
     */
    fun write(method: String, path: String, params: Map<String, String>, body: ByteArray): LanResponse {
        val query = encodeQuery(params)
        return when (val reply = relay.send(
            RelayRequest(method, path, query, acceptHeader(), body, sealed = false),
        )) {
            is RelayResponse.Ok -> LanResponse(reply.status, reply.body, reply.contentType)
            is RelayResponse.Failed -> Wire.error(
                LanResponse.INTERNAL_ERROR,
                RelayPolicy.writeRefusal(relayParentLabel()),
                protobuf = ctx.wantsProtobuf(),
            )
        }
    }

    /**
     * The caller's own encoding preference, passed up to the parent.
     *
     * Without this the sub-hub always asked for protobuf, and a client that
     * asked the sub-hub for JSON got bytes it could not read — the child was
     * translating a request into one it would never have made itself. The
     * preference belongs to the caller at the end of the chain, so it travels
     * with the forwarded request rather than being decided here.
     */
    private fun acceptHeader(): Map<String, String> {
        val accept = ctx.accept
        // Passed through unchanged, including when empty. This hub's own routes
        // default a blank Accept to JSON, so a relay that substituted protobuf
        // would answer a caller differently depending on which hub it happened
        // to be behind — the one thing a relay must never do.
        return if (accept.isBlank()) emptyMap() else mapOf("Accept" to accept)
    }

    /** What the parent is called in a message a person reads. */
    fun relayParentLabel(): String =
        relay.address.ifBlank { "the parent hub" }

    private fun replay(entry: Cached, stale: Boolean): LanResponse = LanResponse(
        entry.status,
        entry.body,
        entry.contentType,
        if (stale) mapOf(RELAY_HEADER to "stale") else mapOf(RELAY_HEADER to "parent"),
    )

    /**
     * The parent's revision, when the answer carries one.
     *
     * Read from the protobuf page rather than the wire headers so a JSON answer
     * (a person with curl) is cached with the same identity as a protobuf one.
     * Null is honest: not every answer is a page with a revision, and a null is
     * what makes `freshness` report stale rather than claim fresh.
     */
    private fun revisionOf(path: String, body: ByteArray): Long? = runCatching {
        when {
            path.startsWith("/occurrences") ->
                dcc.v0.HubApi.OccurrencePage.parseFrom(body).revision
            path.startsWith("/tables") || path.startsWith("/checklists") -> null
            else -> null
        }
    }.getOrNull()

    private fun encodeQuery(params: Map<String, String>): String {
        if (params.isEmpty()) return ""
        return params.entries.joinToString("&", prefix = "?") { (k, v) ->
            "$k=${java.net.URLEncoder.encode(v, "UTF-8")}"
        }
    }

    companion object {
        /** Enough for a month either side of every view a household uses. */
        const val MAX_ENTRIES = 32

        /**
         * Marks an answer as coming from the parent, and whether it is current.
         *
         * A header rather than a body field because the body is the parent's
         * bytes verbatim; rewriting them to add a flag would make the sub-hub a
         * second implementation of every response schema.
         */
        const val RELAY_HEADER = "X-MB-Relay"
    }
}
