package com.monthbird.app.control

/** How the controller reached the wall unit. */
enum class EndpointKind { LAN, TUNNEL }

/**
 * One concrete `http://host:port` the controller can talk to. The wall unit's
 * identity (`unit_id` + pairing key) stays the same across endpoints; this is
 * only the path.
 */
data class WallEndpoint(val host: String, val port: Int, val kind: EndpointKind) {
    val baseUrl: String get() = "http://$host:$port"
}

/** Ordering rules for the endpoint race. Pure, so it is unit-testable. */
internal object EndpointPolicy {
    /** How long LAN gets on its own before the tunnel candidate starts. */
    const val LAN_HEAD_START_MS = 400L

    /**
     * LAN first, then the tunnel endpoint (when a fabric provider returned
     * one). Duplicates are dropped so a misconfigured tunnel pointing back at
     * the LAN address does not race itself.
     */
    fun candidates(lan: WallEndpoint, tunnel: WallEndpoint?): List<WallEndpoint> =
        listOfNotNull(lan, tunnel).distinctBy { it.host to it.port }

    /**
     * Parses the `host:port` string a Pro tunnel provider returns for a wall.
     * Null/blank or malformed input means "no tunnel endpoint".
     */
    fun tunnelEndpoint(raw: String?): WallEndpoint? {
        if (raw.isNullOrBlank()) return null
        val (host, port) = parseHostPort(raw, 8734)
        if (host.isEmpty()) return null
        return WallEndpoint(host, port, EndpointKind.TUNNEL)
    }
}