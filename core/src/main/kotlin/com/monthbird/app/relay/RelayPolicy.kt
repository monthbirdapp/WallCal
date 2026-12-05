package com.monthbird.app.relay

/**
 * What a sub-hub may decide on its own, and what it must not.
 *
 * The model the household bought: one family calendar, one hub that owns it,
 * and possibly a second hub in another house. The second one is a *router*, not
 * a second copy of the truth. So it does two things and refuses a third:
 *
 *  - **reads** are served from a cache filled from the parent, so a screen in
 *    the far house is fast and survives a WAN hiccup;
 *  - **content writes** are forwarded, every one of them, so two hubs can never
 *    invent two versions of Thursday;
 *  - it **never applies a content write locally**. There is exactly one place a
 *    revision is bumped for shared data, and it is not here.
 *
 * The split of "content" from "local" is the same line already drawn between a
 * household fact and a screen's own display setting: what belongs to the family
 * travels to the parent; what belongs to this box (its brightness, its screens,
 * who is paired to it) stays here, because sending it upstream would either be
 * meaningless or overwrite the other house's preference.
 *
 * This object is pure: no sockets, no store. Every rule below is asserted in
 * `RelayPolicyTest`, which is what keeps "forwarded" and "local" from drifting
 * as routes are added.
 */
object RelayPolicy {

    /** What the sub-hub should do with one request. */
    enum class Route {
        /** Forwarded to the parent verbatim — shared content. */
        FORWARD_WRITE,
        /** The parent's cached copy, refreshed on a miss. */
        CACHED_READ,
        /** Answered by this hub itself, without the parent. */
        LOCAL,
    }

    /**
     * Writes that change shared content.
     *
     * Grouped by the prefix that identifies the resource rather than listed per
     * exact path, so `/tables/cell` and `/tables` cannot diverge: a new
     * sub-route of a content resource is content by construction.
     */
    private val CONTENT_PREFIXES = listOf(
        "/events",
        "/calendars",     // bind, unbind, share, revoke, visibility
        "/feeds",
        "/tables",
        "/checklists",
        "/message",
        "/photo",
        "/refresh",
        // A remote tap changes the wall's display state, which lives upstream.
        "/tap",
    )

    /**
     * Writes this hub owns.
     *
     * Pairing is how a phone joins *this* box; settings and screens are this
     * box's own panel. Forwarding a pairing would hand the phone the parent's
     * keys, and then every reply this hub serves would fail the phone's pinned
     * check — a mirror that cannot verify what it displays.
     */
    private val LOCAL_WRITE_PREFIXES = listOf(
        "/pair",
        "/relay",         // pointing this box at a parent, or forgetting one
        "/settings",      // this hub's own display settings
        "/screens",       // the screens this hub drives
        "/device/name",   // what this box is called
        "/profile",       // how a person looks on this box
    )

    /**
     * Reads answered from the parent's copy.
     *
     * `/status` is deliberately *not* here: it mixes the family's calendars with
     * this box's own reported settings, and relaying it whole would tell a phone
     * that the far house's brightness is this one's. `StatusRoutes` merges the
     * parent's content into the local status instead.
     */
    private val CACHED_READ_PREFIXES = listOf(
        "/occurrences",
        "/calendars",
        "/events",
        "/tables",
        "/checklists",
        "/controllers",
    )

    /**
     * Classifies one request.
     *
     * An unknown write is forwarded. That is the safe default for uniqueness: a
     * content route added upstream and forgotten here still lands in the one
     * place that owns the data, whereas guessing "local" would silently create a
     * second copy. An unknown *read* is local, because a read cannot create a
     * divergence and a sub-hub's own routes (its screens, its settings) must
     * keep working offline.
     */
    fun route(method: String, path: String): Route {
        val p = path.substringBefore('?').trimEnd('/').ifEmpty { "/" }
        return if (method.equals("POST", ignoreCase = true)) {
            when {
                LOCAL_WRITE_PREFIXES.matches(p) -> Route.LOCAL
                CONTENT_PREFIXES.matches(p) -> Route.FORWARD_WRITE
                // Unknown write: forward. See above.
                else -> Route.FORWARD_WRITE
            }
        } else {
            when {
                CACHED_READ_PREFIXES.matches(p) -> Route.CACHED_READ
                // /live is a freshness question, answered from what this hub
                // already knows rather than by holding a socket to the parent.
                p == "/live" -> Route.LOCAL
                else -> Route.LOCAL
            }
        }
    }

    private fun List<String>.matches(path: String): Boolean =
        any { path == it || path.startsWith("$it/") }

    /**
     * Whether a cached read may be served, and how honest it has to be about it.
     *
     * Three answers rather than "fresh or not", because the useful third case is
     * real: the parent is unreachable and the copy is a little old, which is
     * better than a blank wall — provided the client is told.
     */
    enum class Freshness {
        /** The parent's revision matches the cache. */
        FRESH,
        /** Older than the parent's last known revision, but within tolerance. */
        STALE,
        /** Nothing usable: no cache, or too old to trust. */
        COLD,
    }

    /**
     * How old a cached read may be and still be shown when the parent is away.
     *
     * Sized for a WAN outage rather than a request timeout: a screen that goes
     * blank because the internet blinked is worse than a calendar from ten
     * minutes ago, which is still the right calendar in every way that matters.
     * A day is the point where "stale" becomes "probably wrong" — a household
     * that adds an event expects to see it the same day.
     */
    const val STALE_AFTER_S = 24 * 60 * 60L

    /**
     * Decides what may be shown.
     *
     * @param cachedRev the parent revision the cached bytes were built from, or
     *   null when nothing is cached
     * @param parentRev the latest revision this hub has heard of, or null when
     *   it has never reached the parent
     * @param cachedAtS when the cache was written, epoch seconds
     */
    fun freshness(
        cachedRev: Long?,
        parentRev: Long?,
        cachedAtS: Long,
        nowS: Long,
    ): Freshness {
        if (cachedRev == null) return Freshness.COLD
        if (parentRev != null && cachedRev == parentRev) return Freshness.FRESH
        val age = nowS - cachedAtS
        // A clock that moved backwards must not make a cache immortal.
        if (age < 0) return Freshness.STALE
        return if (age <= STALE_AFTER_S) Freshness.STALE else Freshness.COLD
    }

    // There is deliberately no "mayWrite(reachable)" gate here. A write is
    // attempted and its failure is the answer: a liveness flag that has never
    // been set would refuse the first write of a freshly configured relay, and
    // the attempt is what establishes whether the parent is there. What matters
    // is that a failed write is reported as failed and never queued — see
    // writeRefusal.

    /** The refusal a client sees, phrased as who to blame and what to do. */
    fun writeRefusal(parentHost: String): String =
        "this hub is a read-only copy of $parentHost and cannot reach it, so the change " +
            "was not saved. Nothing was queued: edits are applied at $parentHost only, " +
            "so there is one order of events. Try again when the link is back."
}
