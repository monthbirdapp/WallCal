package com.monthbird.app.control

import com.monthbird.app.net.HubAddress

/** How the controller reached the wall unit. */
enum class EndpointKind { LAN, LOCAL, TUNNEL }

/**
 * One concrete way to reach a hub.
 *
 * The hub's identity (`unit_id` + pairing key) stays the same across endpoints;
 * this is only the path. Three kinds, in the order they are tried:
 *
 *  - **LAN** — `host:port` on the same network. Always plain HTTP, always the
 *    fastest, and always tried first.
 *  - **LOCAL** — a loopback address a tunnel client published on this device
 *    (an SSH `-L` forward, an `frpc` local port). Plain HTTP again, but it
 *    exists only while that client runs.
 *  - **TUNNEL** — a public URL, usually HTTPS and possibly with a path prefix.
 *    This is the one that works from anywhere, and the only one whose address
 *    is not a `host:port`.
 *
 * `baseUrl` is kept because most call sites build one URL; it is now derived
 * from [address], so a scheme and a prefix are handled in one place instead of
 * at every `"http://$host:$port"`.
 */
data class WallEndpoint(val address: HubAddress, val kind: EndpointKind) {

    /** Origin plus prefix, the part before a route path. */
    val baseUrl: String get() = address.url("/").trimEnd('/')

    /** The full URL for a route path, prefix included. */
    fun url(path: String): String = address.url(path)

    val host: String get() = address.host
    val port: Int get() = address.port

    companion object {
        fun lan(host: String, port: Int, fallbackPort: Int = 8734): WallEndpoint =
            WallEndpoint(
                HubAddress.parse("$host:$port", fallbackPort) ?: HubAddress.lan(host, port),
                EndpointKind.LAN,
            )

        fun local(host: String, port: Int): WallEndpoint =
            WallEndpoint(HubAddress.parse("$host:$port") ?: HubAddress.lan(host, port),
                EndpointKind.LOCAL)
    }
}

/** Ordering rules for the endpoint race. Pure, so it is unit-testable. */
internal object EndpointPolicy {
    /** How long the LAN gets on its own before a remote candidate starts. */
    const val LAN_HEAD_START_MS = 400L

    /**
     * LAN first, then a loopback forward, then the public tunnel; duplicates
     * are dropped so a misconfigured tunnel pointing back at the LAN address
     * does not race itself.
     *
     * The order is a latency decision: a LAN answer arrives in milliseconds, a
     * loopback forward in one hop, and a public tunnel only after a round trip
     * through the internet — which is also why the remote candidates wait for
     * the head start.
     */
    fun candidates(vararg endpoints: WallEndpoint?): List<WallEndpoint> =
        endpoints.filterNotNull().distinctBy { it.address.host to it.address.port }

    /**
     * Parses what a tunnel provider returned: a loopback `host:port` from an
     * embedded client, or a public URL from a third-party one.
     *
     * Both are valid; the kind follows from whether the host is loopback. Null
     * or unparseable input means "no tunnel endpoint" rather than a guess.
     */
    fun tunnelEndpoint(raw: String?): WallEndpoint? {
        val address = HubAddress.parse(raw) ?: return null
        val kind = if (address.isLoopback()) EndpointKind.LOCAL else EndpointKind.TUNNEL
        return WallEndpoint(address, kind)
    }

    /**
     * True when a candidate should wait for the LAN head start.
     *
     * A public tunnel always does. A loopback forward also does: it is one hop,
     * but it costs a process that may not be running, and starting it before
     * the LAN has had a chance only spends battery on a wall that is right
     * there.
     */
    fun needsHeadStart(endpoint: WallEndpoint): Boolean =
        endpoint.kind == EndpointKind.TUNNEL || endpoint.kind == EndpointKind.LOCAL
}

/** Loopback means the tunnel client published a port on this device. */
internal fun HubAddress.isLoopback(): Boolean =
    host == "127.0.0.1" || host == "::1" || host.equals("localhost", ignoreCase = true)
