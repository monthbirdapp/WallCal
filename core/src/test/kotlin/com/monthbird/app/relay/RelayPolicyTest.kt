package com.monthbird.app.relay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules that keep a sub-hub a router instead of a second truth.
 *
 * These are pure, so they can be read as the specification: every path here is
 * a decision the relay will make, and a wrong answer on any of them means either
 * two competing copies of a family's calendar or a pairing that hands a phone
 * the wrong keys.
 */
class RelayPolicyTest {

    // ---- writes: content is forwarded, never applied locally ----------------

    @Test
    fun sharedContentWritesAreForwarded() {
        for (path in listOf(
            "/events", "/calendars/bind", "/calendars/share", "/feeds",
            "/tables", "/tables/cell", "/checklists/item", "/checklists/close",
            "/message", "/photo", "/refresh", "/tap",
        )) {
            assertEquals("$path must reach the parent", RelayPolicy.Route.FORWARD_WRITE,
                RelayPolicy.route("POST", path))
        }
    }

    @Test
    fun pairingAndThisBoxsOwnSettingsStayLocal() {
        // Forwarding a pairing would hand the phone the parent's keys, and every
        // reply this hub serves would then fail the phone's pinned check.
        for (path in listOf(
            "/pair", "/settings", "/screens", "/screens/settings", "/screens/remove",
            "/device/name", "/profile",
        )) {
            assertEquals("$path belongs to this hub", RelayPolicy.Route.LOCAL,
                RelayPolicy.route("POST", path))
        }
    }

    @Test
    fun anUnknownWriteIsForwardedRatherThanGuessedLocal() {
        // A content route added upstream and forgotten here must still land in
        // the one place that owns the data. Guessing "local" would silently
        // create a second copy.
        assertEquals(RelayPolicy.Route.FORWARD_WRITE,
            RelayPolicy.route("POST", "/some/new/content/route"))
    }

    // ---- reads: cached, and never confused with local state ----------------

    @Test
    fun sharedContentReadsComeFromTheCache() {
        for (path in listOf(
            "/occurrences", "/calendars", "/events", "/tables", "/checklists", "/controllers",
        )) {
            assertEquals("$path is the parent's", RelayPolicy.Route.CACHED_READ,
                RelayPolicy.route("GET", path))
        }
    }

    @Test
    fun statusIsNotRelayedWhole() {
        // It mixes the family's calendars with this box's reported settings;
        // relaying it would tell a phone the far house's brightness is this
        // one's. StatusRoutes merges the content instead.
        assertEquals(RelayPolicy.Route.LOCAL, RelayPolicy.route("GET", "/status"))
    }

    @Test
    fun thisBoxsOwnReadsStayLocalEvenWhenTheParentIsAway() {
        assertEquals(RelayPolicy.Route.LOCAL, RelayPolicy.route("GET", "/screens"))
        assertEquals(RelayPolicy.Route.LOCAL, RelayPolicy.route("GET", "/settings"))
        // /live is a freshness question answerable from what this hub knows.
        assertEquals(RelayPolicy.Route.LOCAL, RelayPolicy.route("GET", "/live"))
    }

    @Test
    fun aQueryStringDoesNotChangeTheClassification() {
        assertEquals(RelayPolicy.Route.CACHED_READ,
            RelayPolicy.route("GET", "/occurrences?from=2026-12-01&to=2026-12-31"))
        assertEquals(RelayPolicy.Route.FORWARD_WRITE,
            RelayPolicy.route("POST", "/events?x=1"))
    }

    @Test
    fun aTrailingSlashDoesNotChangeTheClassification() {
        assertEquals(RelayPolicy.Route.CACHED_READ, RelayPolicy.route("GET", "/tables/"))
        assertEquals(RelayPolicy.Route.LOCAL, RelayPolicy.route("POST", "/screens/"))
    }

    // ---- freshness ---------------------------------------------------------

    @Test
    fun aCacheAtTheParentsRevisionIsFresh() {
        assertEquals(RelayPolicy.Freshness.FRESH,
            RelayPolicy.freshness(cachedRev = 42, parentRev = 42, cachedAtS = 1000, nowS = 5000))
    }

    @Test
    fun aSlightlyOlderCopyIsStaleNotCold() {
        // A screen showing a ten-minute-old calendar beats a blank wall.
        assertEquals(RelayPolicy.Freshness.STALE,
            RelayPolicy.freshness(cachedRev = 41, parentRev = 42, cachedAtS = 0, nowS = 600))
    }

    @Test
    fun aCopyOlderThanADayIsCold() {
        // Where "stale" becomes "probably wrong": a household that added an
        // event today expects to see it today.
        assertEquals(RelayPolicy.Freshness.COLD,
            RelayPolicy.freshness(
                cachedRev = 41, parentRev = null,
                cachedAtS = 0, nowS = RelayPolicy.STALE_AFTER_S + 1,
            ))
    }

    @Test
    fun nothingCachedIsCold() {
        assertEquals(RelayPolicy.Freshness.COLD,
            RelayPolicy.freshness(cachedRev = null, parentRev = 42, cachedAtS = 0, nowS = 5000))
    }

    @Test
    fun aClockThatWentBackwardsDoesNotMakeACacheImmortal() {
        // A device whose clock is wrong must not report a year-old copy as fresh
        // because the age went negative.
        assertEquals(RelayPolicy.Freshness.STALE,
            RelayPolicy.freshness(cachedRev = 41, parentRev = null, cachedAtS = 9999, nowS = 1000))
    }

    @Test
    fun anUnreachedParentStillLetsAFreshLookingCacheBeShownAsStale() {
        // Never reached the parent (parentRev null) but cached recently: usable,
        // and labelled stale rather than claimed fresh.
        assertEquals(RelayPolicy.Freshness.STALE,
            RelayPolicy.freshness(cachedRev = 5, parentRev = null, cachedAtS = 0, nowS = 60))
    }

    // ---- writes need the parent -------------------------------------------

    @Test
    fun theRefusalSaysNothingWasQueuedAndWhy() {
        val text = RelayPolicy.writeRefusal("home.example:8734")
        // The two facts a person needs: the change did not happen, and it will
        // not happen later behind their back.
        assertTrue(text.contains("not saved"))
        assertTrue(text.contains("Nothing was queued"))
        assertTrue(text.contains("home.example:8734"))
    }
}
