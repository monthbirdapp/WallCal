package com.monthbird.app.hub.render

/**
 * Delivers a remote tap into the host's own view tree.
 *
 * Kept as its own port rather than folded into [FrameRenderer]: drawing and
 * input are different capabilities, and a host can legitimately have one
 * without the other. A future JVM rasteriser can serve `/render` and refuse
 * `/tap`, because there is no view tree to dispatch into — and saying so is
 * more honest than silently dropping the event.
 *
 * The whole point of routing a tap through the *real* input path is that the
 * alternative — re-deriving what was hit — is the exact bug class `RegionSource`
 * exists to prevent. A remote tap must land on the same region, honour the same
 * 48dp padding and fire the same selection as a finger.
 */
interface TouchInjector {

    /**
     * Replays a tap at panel pixel ([x], [y]).
     *
     * @param sceneGen the frame identity the caller was looking at. Implementations
     *                 must refuse a mismatch: a coordinate means nothing without
     *                 the picture it was measured on, and by the time a slow
     *                 packet arrives that pixel may belong to a different control.
     * @return the scene identity after the tap, plus whether anything changed, so
     *         a client can skip a refresh when it did not
     */
    fun tap(x: Int, y: Int, sceneGen: String?): TapOutcome

    /** Current frame identity, or null before the wall has drawn anything. */
    fun currentSceneGen(): String?
}

sealed interface TapOutcome {
    /**
     * @param sceneGen identity after the tap
     * @param changed  false when the tap hit nothing or re-selected what was
     *                 already selected; the client then skips the panel refresh,
     *                 which on e-ink saves seconds
     */
    data class Ok(val sceneGen: String, val changed: Boolean) : TapOutcome

    /** The caller's scene identity is stale; nothing was dispatched. */
    data class Stale(val currentSceneGen: String) : TapOutcome

    /** Implausible coordinates, or a parameter the host cannot honour. */
    data class BadRequest(val reason: String) : TapOutcome

    /** This host cannot inject input at all (no view tree). */
    data class Unavailable(val reason: String) : TapOutcome
}
