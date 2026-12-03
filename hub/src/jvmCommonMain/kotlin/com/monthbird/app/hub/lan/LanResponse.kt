package com.monthbird.app.hub.lan

/**
 * A response the hub wants to send, before any transport exists.
 *
 * Routes produce this, not a NanoHTTPD response: the same endpoint has to be
 * servable by the Android app (NanoHTTPD today) and by a headless host (any
 * server, later). [body] is the plaintext; sealing and signing happen in the
 * host, which is the only layer that holds keys and knows the caller.
 */
data class LanResponse(
    val status: Int,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
) {
    companion object {
        const val OK = 200
        const val BAD_REQUEST = 400
        const val UNAUTHORIZED = 401
        const val FORBIDDEN = 403
        const val NOT_FOUND = 404
        const val CONFLICT = 409
        const val INTERNAL_ERROR = 500
    }
}

/** The authenticated caller for the request being served. */
data class Caller(
    val fingerprint: String,
    val controllerName: String,
    val role: com.monthbird.app.pairing.ControllerRole,
    /** Nonce of the signed request; the response signature reuses it. */
    val nonce: String,
    /** Caller asked for (or sent) a sealed body. */
    val sealed: Boolean = false,
    val method: String = "",
    val path: String = "",
    /** The caller's signing key, carried as base64 exactly as paired. */
    val signKey: String? = null,
    /** The caller's sealing key, carried as base64 exactly as paired. */
    val sealKey: String? = null,
)
