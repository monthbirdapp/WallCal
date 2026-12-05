package com.monthbird.app.net

import java.net.URI

/**
 * Where a hub is, independent of how far away it is.
 *
 * The controller used to store `host:port`, which is true on a LAN and wrong
 * everywhere else: behind a tunnel the hub is an ordinary HTTPS URL, often with
 * a path prefix (`https://example.com/wall/`), sometimes with no port at all.
 * A product that can only reach `host:port` cannot leave the house.
 *
 * This type is the *address*, not the connection. It knows:
 *
 *  - **scheme** (`http`/`https`) — a tunnel is almost always TLS-terminated at
 *    the edge even when the hub itself speaks plain HTTP behind it;
 *  - **host** and optional **port**;
 *  - **base path**, the prefix a reverse proxy strips before forwarding.
 *
 * The prefix is the part that has to be modelled rather than ignored. Signatures
 * cover the *route* path (`/status`), never the public URL, because the hub only
 * ever sees what the proxy forwards. So the client must build
 * `https://example.com/wall/status` while signing `/status`, and any code that
 * concatenates a public prefix into the signed path breaks every request at a
 * tunnel. Keeping the two separated in one type is what makes that mistake a
 * compile-time distinction instead of a mystery 401 in the field.
 *
 * Deliberately no Android, no OkHttp: this is address arithmetic, and it is
 * unit-tested without a socket.
 */
data class HubAddress(
    val scheme: String,
    val host: String,
    val port: Int,
    /** Path prefix a proxy strips. Empty or "/" means none. */
    val basePath: String = "",
) {
    init {
        require(scheme == "http" || scheme == "https") { "scheme must be http or https" }
        require(host.isNotBlank()) { "host required" }
        require(port in 1..65535) { "port out of range" }
    }

    /** True when the address is plain HTTP, which a LAN address always is. */
    val plaintext: Boolean get() = scheme == "http"

    /**
     * The origin a request goes to: `https://example.com:8443`.
     *
     * The port is omitted when it is the scheme's default, so a URL reads the
     * way a person would type it and a certificate for `example.com:443` matches
     * `https://example.com`.
     */
    fun origin(): String {
        val default = if (scheme == "https") 443 else 80
        val portPart = if (port == default) "" else ":$port"
        return "$scheme://$host$portPart"
    }

    /** The prefix with no trailing slash: `""` or `"/wall"`. */
    private fun prefix(): String = basePath.trim().trimEnd('/')

    /**
     * The full URL for a route [path] (`/status`, `/live?since=1`).
     *
     * The route's own query string is preserved; only the prefix is inserted
     * between the origin and the route. A route that already carries the prefix
     * is left alone, which makes this safe to apply to a path built by code that
     * did not know about the prefix.
     */
    fun url(path: String): String {
        val p = if (path.startsWith("/")) path else "/$path"
        val pre = prefix()
        val full = if (pre.isEmpty() || p == pre || p.startsWith("$pre/")) p else "$pre$p"
        return origin() + full
    }

    /** True when [other] reaches the same origin and prefix. */
    fun sameAs(other: HubAddress): Boolean =
        scheme == other.scheme && host == other.host && port == other.port &&
            prefix() == other.prefix()

    override fun toString(): String = url("/")

    companion object {
        const val DEFAULT_PORT = 8734

        /**
         * A bare LAN address, the historical shape: `host` or `host:port`.
         *
         * Plain HTTP and no prefix, because that is what an untunnelled wall is.
         * Empty host is rejected rather than guessed at.
         */
        fun lan(host: String, port: Int = DEFAULT_PORT): HubAddress =
            HubAddress("http", host.trim(), port)

        /**
         * Parses what a person typed or what a tunnel provider returned.
         *
         * Accepts `host`, `host:8734`, `http://host:8734/prefix` and
         * `https://example.com/wall`. A scheme-less string is treated as plain
         * HTTP (the LAN case). Anything unparseable is null rather than a guess:
         * a wrong address fails at connect with a clear message, while a guessed
         * one fails later somewhere confusing.
         *
         * @param fallbackPort used when the input carries none and no scheme
         *   default applies — the LAN port. An `https://` URL with no port
         *   becomes 443, which is what the tunnel actually listens on.
         */
        fun parse(raw: String?, fallbackPort: Int = DEFAULT_PORT): HubAddress? {
            if (raw.isNullOrBlank()) return null
            val s = raw.trim()
            val withScheme = if (s.contains("://")) s else "http://$s"
            val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
            val explicitPort = if (uri.port != -1) uri.port else null
            val port = explicitPort
                ?: if (scheme == "https") 443 else fallbackPort.takeIf { it in 1..65535 } ?: 80
            if (port !in 1..65535) return null
            val path = (uri.rawPath ?: "").trimEnd('/')
            return HubAddress(scheme, host, port, path)
        }
    }
}
