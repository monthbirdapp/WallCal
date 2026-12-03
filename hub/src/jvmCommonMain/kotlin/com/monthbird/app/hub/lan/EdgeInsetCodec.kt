package com.monthbird.app.hub.lan

/**
 * The stored form of the four frame insets.
 *
 * Both hosts persist them — the Android wall in DataStore, a headless host in
 * its JSON state — and a controller reads them back over the protocol, so the
 * parse rule exists in more than one place unless it lives here. Keeping it in
 * one object means an invalid stored value degrades the same way on both
 * hosts: fall back to the default rather than crash on startup.
 *
 * `"l,t,r,b"` rather than a JSON array because it is four integers, and this
 * form needs no reader of its own.
 */
object EdgeInsetCodec {

    /** Canonical stored string, or null to store nothing (defaults apply). */
    fun encode(insets: List<Int>): String? {
        require(insets.isEmpty() || insets.size == 4) { "edge insets need 4 values or none" }
        if (insets.isEmpty()) return null
        require(insets.all { it in 0..HubProtocol.MAX_EDGE_DP }) {
            "edge insets must be 0..${HubProtocol.MAX_EDGE_DP} dp"
        }
        return insets.joinToString(",")
    }

    /**
     * Empty when unset or malformed. A wall whose state file was hand-edited
     * into nonsense should start with default insets, not refuse to start.
     */
    fun decode(raw: String?): List<Int> {
        if (raw.isNullOrBlank()) return emptyList()
        val parts = raw.split(',').map { it.trim().toIntOrNull() ?: return emptyList() }
        if (parts.size != 4) return emptyList()
        if (parts.any { it < 0 || it > HubProtocol.MAX_EDGE_DP }) return emptyList()
        return parts
    }

    /** [stored] with the present [overrides] applied, for a partial write. */
    fun overlay(stored: List<Int>, overrides: Map<Int, Int>): List<Int> {
        val base = stored.takeIf { it.size == 4 } ?: HubProtocol.DEFAULT_EDGE_INSETS
        return base.mapIndexed { index, value -> overrides[index] ?: value }
    }
}
