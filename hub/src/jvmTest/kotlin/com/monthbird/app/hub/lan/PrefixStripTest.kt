package com.monthbird.app.hub.lan

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Prefix stripping for a hub behind a reverse proxy.
 *
 * These are the cases that decide whether a tunnelled hub works at all: the
 * client signs the route, the proxy may forward it with a prefix, and the two
 * have to be the same string by the time the signature is verified.
 */
class PrefixStripTest {

    private val p = HubRequestHandler.PREFIX_HEADER

    @Test
    fun noHeaderLeavesThePathAlone() {
        assertEquals("/status", HubRequestHandler.stripPrefix("/status", emptyMap()))
    }

    @Test
    fun aWholeSegmentPrefixIsRemoved() {
        assertEquals("/status", HubRequestHandler.stripPrefix("/wall/status", mapOf(p to "/wall")))
    }

    @Test
    fun theMountPointItselfBecomesTheRoot() {
        assertEquals("/", HubRequestHandler.stripPrefix("/wall", mapOf(p to "/wall")))
    }

    @Test
    fun aTrailingSlashOnThePrefixDoesNotMatter() {
        assertEquals("/status", HubRequestHandler.stripPrefix("/wall/status", mapOf(p to "/wall/")))
    }

    @Test
    fun aPartialSegmentIsNotAPrefix() {
        // `/wallpaper` is not under `/wall`; stripping it would produce `per`
        // and route to nothing, which reads like a hub bug.
        assertEquals("/wallpaper", HubRequestHandler.stripPrefix("/wallpaper", mapOf(p to "/wall")))
    }

    @Test
    fun aPathOutsideThePrefixIsLeftAlone() {
        assertEquals("/other/status", HubRequestHandler.stripPrefix("/other/status", mapOf(p to "/wall")))
    }

    @Test
    fun aMalformedHeaderIsIgnoredRatherThanBreakingRouting() {
        assertEquals("/status", HubRequestHandler.stripPrefix("/status", mapOf(p to "wall")))
        assertEquals("/status", HubRequestHandler.stripPrefix("/status", mapOf(p to "/")))
        assertEquals("/status", HubRequestHandler.stripPrefix("/status", mapOf(p to "  ")))
    }

    @Test
    fun aQueryStringAfterThePrefixStillStrips() {
        // The router splits on '?' before this in practice, but the helper must
        // not depend on that ordering.
        assertEquals("/live?since=1", HubRequestHandler.stripPrefix("/wall/live?since=1", mapOf(p to "/wall")))
    }
}
