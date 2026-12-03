package com.monthbird.app.hub.lan

/**
 * A response the hub wants to send, before any transport exists.
 *
 * Routes produce this, not a NanoHTTPD response: the same endpoint has to be
 * servable by the Android app (NanoHTTPD today) and by a headless host (any
 * server, later). [body] is the plaintext, as bytes — a page may be protobuf,
 * and forcing it through a String would mean re-encoding binary as text just to
 * send it.
 *
 * Sealing and signing happen in the host, which is the only layer that holds
 * keys and knows the caller. Signatures cover these bytes exactly as they go on
 * the wire, so the encoding is covered too.
 */
data class LanResponse(
    val status: Int,
    val body: ByteArray,
    val contentType: String = JSON,
    val headers: Map<String, String> = emptyMap(),
) {
    /** Convenience for the many handlers whose body is a JSON document. */
    constructor(
        status: Int,
        body: String,
        headers: Map<String, String> = emptyMap(),
    ) : this(status, body.toByteArray(Charsets.UTF_8), JSON, headers)

    companion object {
        const val JSON = "application/json"
        /** Binary protobuf, the default encoding for bulk payloads. */
        const val PROTOBUF = "application/x-protobuf"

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
    /**
     * Media types the caller accepts, from `Accept`. Empty means the historical
     * default (JSON), so a controller built before protobuf keeps working.
     */
    val accept: String = "",
)
