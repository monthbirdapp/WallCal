package com.monthbird.app.display

/**
 * What a mirror screen does with what the hub sends it.
 *
 * A mirror is a wall with no calendar of its own: it pairs with a hub the way a
 * controller does, pulls the hub's rendered frame, shows it, and forwards touches
 * as coordinates. It holds no ICS, expands no recurrences and has no settings of
 * its own — every setting it shows came from the hub. That is the whole point:
 * one hub drives several panels, and the panels cannot disagree because none of
 * them decides anything.
 *
 * ```
 *   hub  --GET /occurrences--> mirror  (pre-expanded pages, cached by revision)
 *        <--POST /tap--------           (x, y, scene_gen)
 *   hub  --GET /live-------->  mirror  (revision changed → refetch pages)
 * ```
 *
 * A panel that cannot render at all uses `MirrorTier.FRAME` instead and pulls
 * `/render`; that is the last resort, not the normal case, because a rendered
 * image is a megabyte in place of a few kilobytes of data.
 *
 * This object holds the parts that are decisions rather than I/O: when to fetch,
 * when a tap is worth sending, and what to do with a refused one. Those are the
 * places a mirror gets wrong in ways that are hard to see — a stale frame that
 * looks fine, a tap that silently does nothing because the scene moved, a
 * reconnect loop that hammers a sleeping hub.
 */
object MirrorPolicy {

    /**
     * How long to wait between failed renders, in milliseconds, growing to a cap.
     *
     * A panel that retries a dead hub every frame on a 1 GB device is a battery
     * and heat problem, and the failure it produces (a frozen calendar) looks the
     * same as a slow one. The growth is what makes "the hub is off for the
     * weekend" cost nothing.
     */
    fun backoffMs(consecutiveFailures: Int): Long = when (consecutiveFailures) {
        // First failure: retry quickly, because the usual cause is a Wi-Fi blip
        // and a wall that freezes for two seconds after a hiccup is irritating.
        in Int.MIN_VALUE..0 -> 0L
        1 -> 500L
        2 -> 1_500L
        3 -> 4_000L
        else -> 15_000L
    }

    /** True when the next frame is worth fetching: the hub's revision moved. */
    fun needsFrame(lastRevision: Long, hubRevision: Long): Boolean =
        hubRevision != lastRevision

    /**
     * True when a tap should be sent at all.
     *
     * A tap sent with the scene the frame was drawn from is the only kind the hub
     * can act on. Sending without one, or with an older one, gets a refusal and
     * teaches nothing; the screen should instead drop the tap and fetch. So the
     * two preconditions are checked here rather than left to the server's 400.
     */
    fun shouldSendTap(sceneGen: String?): Boolean = !sceneGen.isNullOrBlank()

    /**
     * What a refused tap means.
     *
     * A `stale` refusal is not an error: the person tapped a picture that was one
     * revision old, and the right response is to fetch and let them tap again. A
     * `denied` refusal is different — the pairing does not allow it — and
     * retrying will never help, so the screen should say so instead of looping.
     */
    enum class TapVerdict { ACCEPTED, REFETCH, REFUSED }

    fun tapVerdict(ok: Boolean, changed: Boolean): TapVerdict = when {
        // The hub accepted the tap. `changed` only says whether the frame moved;
        // a tap on empty space is accepted with nothing to refetch, because the
        // frame is already current. Both are the caller's cue to stop retrying.
        ok -> TapVerdict.ACCEPTED
        // Refused: almost always `stale`, i.e. the picture the person tapped is
        // no longer the picture the hub has. Fetching a new frame and letting
        // them tap again is the only useful response.
        else -> TapVerdict.REFETCH
    }

    /**
     * Whether a frame is too old to keep showing.
     *
     * A mirror that has lost its hub should not display a month that scrolled off
     * three weeks ago without saying so. The threshold is generous — a wall that
     * flickers a status badge every transient blip is worse than one that shows a
     * slightly old month — but bounded, because "it looks fine" is exactly how a
     * mirror stays stuck for a day.
     */
    const val STALE_FRAME_MS = 30L * 60L * 1000L

    fun isStale(lastFrameAtMs: Long, nowMs: Long): Boolean =
        nowMs - lastFrameAtMs > STALE_FRAME_MS

    /**
     * The size to ask the hub for.
     *
     * The panel's own pixels, downscaled only when they are implausible for a
     * mirror: a 4K panel asking for a 4K frame over Wi-Fi is a megabyte every
     * revision, and the frame is then drawn at 4K anyway, so the cost buys
     * nothing. The cap is where a rendered PNG stops being worth the bandwidth
     * against just running the wall locally.
     */
    const val MAX_MIRROR_WIDTH = 1920
    const val MAX_MIRROR_HEIGHT = 1200

    fun frameSize(panelWidthPx: Int, panelHeightPx: Int): Pair<Int, Int> {
        if (panelWidthPx <= 0 || panelHeightPx <= 0) return 800 to 480
        if (panelWidthPx <= MAX_MIRROR_WIDTH && panelHeightPx <= MAX_MIRROR_HEIGHT) {
            return panelWidthPx to panelHeightPx
        }
        val scale = minOf(
            MAX_MIRROR_WIDTH.toFloat() / panelWidthPx,
            MAX_MIRROR_HEIGHT.toFloat() / panelHeightPx,
        )
        return (panelWidthPx * scale).toInt() to (panelHeightPx * scale).toInt()
    }
}
