package com.monthbird.app.hub.relay

/**
 * One request the sub-hub wants the parent to answer.
 *
 * Bytes in, bytes out: the relay does not interpret the payload, because the
 * payload is a sealed protobuf or a JSON document whose meaning belongs to the
 * routes. All the relay adds is *who* it is talking to and *that a failure must
 * be distinguishable from an empty answer*.
 */
data class RelayRequest(
    val method: String,
    val path: String,
    /** Query string including the '?', or empty. */
    val query: String,
    val headers: Map<String, String>,
    val body: ByteArray,
    /** The parent asked for (or sent) a sealed body. */
    val sealed: Boolean,
)

/** What came back, or why it did not. */
sealed interface RelayResponse {
    data class Ok(
        val status: Int,
        val body: ByteArray,
        val contentType: String,
        val headers: Map<String, String>,
    ) : RelayResponse

    /**
     * The parent could not be reached, or refused us.
     *
     * Kept apart from [Ok] with a non-2xx status because the two demand
     * different behaviour: a 404 is an answer to cache and forward, while a
     * failure is "the copy is all you have" and must not overwrite a cache that
     * a successful answer built.
     */
    data class Failed(val reason: String, val status: Int = 0) : RelayResponse
}

/**
 * A hub that forwards to its parent.
 *
 * Implemented by the host, because a hub runs on Android and on a plain JVM and
 * the HTTP client is the one part that genuinely differs. The rules that decide
 * *what* to relay are in `:core` (`RelayPolicy`), tested without a socket; this
 * interface is only the mechanics.
 *
 * Deliberately synchronous and short: a relayed call happens inside the request
 * the sub-hub is already serving, and holding it open for a long poll would
 * mean a phone waiting on two timeouts instead of one.
 */
interface RelayClient {
    /** True when a parent is configured and its identity is pinned. */
    fun isConfigured(): Boolean

    /**
     * True when the parent answered its most recent request.
     *
     * A cached liveness answer rather than a probe: callers use it to decide
     * whether a *write* may proceed, and probing on every write would turn one
     * user action into two round trips on a link that is already failing.
     */
    fun parentReachable(): Boolean

    /** Performs one request against the parent. Never throws. */
    fun send(request: RelayRequest): RelayResponse
}
