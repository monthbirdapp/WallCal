package com.monthbird.app.control

/**
 * Splits the controller's single "wall address" input into host and port.
 * Accepts `host`, `host:8734`, `http://host:8734` and trailing slashes; the
 * port falls back to [fallbackPort] when the input carries none.
 */
internal fun parseHostPort(raw: String, fallbackPort: Int, defaultPort: Int = 8734): Pair<String, Int> {
    val cleaned = raw.trim()
        .removePrefix("http://")
        .removePrefix("https://")
        .trimEnd('/')
    if (cleaned.isEmpty()) return "" to fallbackPort
    // "host:port" or "host:garbage": drop the suffix either way, then only
    // accept the part after the colon when it is a valid port number.
    val hasPortSuffix = cleaned.contains(':')
    val embedded = cleaned.substringAfterLast(':', "").toIntOrNull()
    val host = if (hasPortSuffix) cleaned.substringBeforeLast(':') else cleaned
    val port = if (embedded in 1..65535) embedded!! else fallbackPort.takeIf { it in 1..65535 } ?: defaultPort
    return host to port
}