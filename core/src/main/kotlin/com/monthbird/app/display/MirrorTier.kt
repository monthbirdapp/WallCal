package com.monthbird.app.display

/**
 * How much of the work a mirror panel does itself.
 *
 * A "mirror" is not one thing. The hub is the only device that owns the calendar,
 * but a panel that shows it can be anything from a microcontroller that only
 * blits pixels to a tablet that could run the wall itself. Treating them the same
 * would either force every panel to fetch a megabyte per change or force the
 * cheapest ones to have a full parser and renderer.
 *
 * ```
 *  tier        what crosses the wire          what the panel does
 *  --------    ---------------------------    --------------------------------
 *  DATA        pre-expanded occurrences       caches, lays out, draws locally
 *  FRAME       one PNG per revision           decodes a bitmap and shows it
 *  ```
 *
 * DATA is the normal case and the reason a mirror can be as responsive as the
 * hub: the page is a few kilobytes for a month, it is cached by revision, and the
 * panel draws with its own already-warm view code. FRAME is the fallback for a
 * device that cannot host the renderer at all — an e-reader, a browser in an
 * iframe, a 512 KB microcontroller. Both are the same hub, the same
 * authentication and the same journal; only what is fetched differs.
 *
 * The tier is negotiated rather than configured. A panel asks for what it can
 * handle and the hub answers; a household never picks a wire format.
 */
object MirrorTier {

    enum class Tier {
        /** Pre-expanded occurrences, drawn locally. The normal mirror. */
        DATA,

        /** One rendered image per revision. For a panel with no renderer. */
        FRAME,
    }

    /**
     * The tier a panel should use, given what it can do.
     *
     * [canRender] is the panel's own answer to "could I draw the month grid if you
     * gave me the data". A wall app answered that long ago by being the wall; a
     * browser answers it by having a canvas; a microcontroller answers no.
     */
    fun choose(canRender: Boolean): Tier = if (canRender) Tier.DATA else Tier.FRAME

    /**
     * How far ahead of the visible month to fetch, in months.
     *
     * One either side. A mirror that fetches only the month on screen flickers a
     * blank frame on every flip while the next page arrives; two months of
     * lookahead removes that at a cost of two pages, which is what the cache is
     * sized for.
     */
    const val PREFETCH_MONTHS = 1

    /**
     * How long a locally cached page is trusted before a revalidation.
     *
     * The hub pushes a revision on `/live`, so this is only the backstop for a
     * missed push — a panel that lost its long poll must not show yesterday
     * forever, and a panel that is offline should keep showing what it has.
     */
    const val REVALIDATE_MS = 10L * 60L * 1000L

    /**
     * Whether a cached page is still usable.
     *
     * A page is usable when its zone matches (a zone change re-expands every
     * occurrence) and its algorithm matches (an expander change does the same).
     * Those two, not age, are what actually invalidates a page — the revision
     * only says *something* changed, and the caller already has the page keyed by
     * it.
     */
    fun pageUsable(cachedZone: String, cachedAlgo: Int, zone: String, algo: Int): Boolean =
        cachedZone == zone && cachedAlgo == algo
}
