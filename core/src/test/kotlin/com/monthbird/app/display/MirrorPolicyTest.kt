package com.monthbird.app.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The mirror screen's decisions, tested without a network.
 *
 * A mirror is the cheapest role in the system and the easiest to get subtly
 * wrong: it holds no data, so every mistake shows up as "the screen is a bit
 * behind" rather than as an exception. These are the four places that has to be
 * decided — when to retry, when a frame is wanted, when a tap is worth sending,
 * and how big a frame to ask for.
 */
class MirrorPolicyTest {

    // -- backoff ------------------------------------------------------------

    @Test
    fun theFirstRetryIsImmediate() {
        // The usual cause of one failure is a Wi-Fi blip; freezing a wall for two
        // seconds after a hiccup is worse than retrying at once.
        assertEquals(0L, MirrorPolicy.backoffMs(0))
        assertEquals(0L, MirrorPolicy.backoffMs(-1))
    }

    @Test
    fun retriesGrowAndThenStopGrowing() {
        assertEquals(500L, MirrorPolicy.backoffMs(1))
        assertEquals(1_500L, MirrorPolicy.backoffMs(2))
        assertEquals(4_000L, MirrorPolicy.backoffMs(3))
        // A hub that is off for the weekend must cost nothing, so the cap holds
        // no matter how many failures accumulate.
        assertEquals(15_000L, MirrorPolicy.backoffMs(4))
        assertEquals(15_000L, MirrorPolicy.backoffMs(500))
    }

    // -- frames -------------------------------------------------------------

    @Test
    fun aFrameIsWantedOnlyWhenTheHubMoved() {
        assertTrue(MirrorPolicy.needsFrame(lastRevision = 3, hubRevision = 4))
        assertFalse(MirrorPolicy.needsFrame(lastRevision = 4, hubRevision = 4))
        // A hub that reset its journal (reinstall, restore from backup) reports a
        // lower revision; that is still a change and must refetch.
        assertTrue(MirrorPolicy.needsFrame(lastRevision = 9, hubRevision = 1))
    }

    @Test
    fun aFrameOlderThanHalfAnHourIsStale() {
        val now = 1_000_000_000L
        assertFalse(MirrorPolicy.isStale(now - 60_000, now))
        assertFalse(MirrorPolicy.isStale(now - MirrorPolicy.STALE_FRAME_MS, now))
        assertTrue(MirrorPolicy.isStale(now - MirrorPolicy.STALE_FRAME_MS - 1, now))
    }

    // -- taps ---------------------------------------------------------------

    @Test
    fun aTapWithoutASceneIsNotSent() {
        // The hub refuses it anyway; sending it would only teach the screen that
        // "nothing happened", when the real answer is "fetch a frame first".
        assertFalse(MirrorPolicy.shouldSendTap(null))
        assertFalse(MirrorPolicy.shouldSendTap(""))
        assertFalse(MirrorPolicy.shouldSendTap("   "))
        assertTrue(MirrorPolicy.shouldSendTap("scene-17"))
    }

    @Test
    fun anAcceptedTapStopsRetryingEvenWhenNothingChanged() {
        // A tap on empty space is accepted with no change; retrying it would be
        // an infinite loop over a coordinate that intentionally does nothing.
        assertEquals(MirrorPolicy.TapVerdict.ACCEPTED, MirrorPolicy.tapVerdict(ok = true, changed = false))
        assertEquals(MirrorPolicy.TapVerdict.ACCEPTED, MirrorPolicy.tapVerdict(ok = true, changed = true))
    }

    @Test
    fun aRefusedTapMeansFetchANewerPicture() {
        // `stale` is the normal refusal: the person tapped a frame that was one
        // revision old. The useful response is a refetch, not an error banner.
        assertEquals(MirrorPolicy.TapVerdict.REFETCH, MirrorPolicy.tapVerdict(ok = false, changed = false))
    }

    // -- frame size ---------------------------------------------------------

    @Test
    fun aNormalPanelAsksForItsOwnSize() {
        assertEquals(800 to 480, MirrorPolicy.frameSize(800, 480))
        assertEquals(1280 to 800, MirrorPolicy.frameSize(1280, 800))
    }

    @Test
    fun aHugePanelIsDownscaledPreservingTheAspect() {
        val (w, h) = MirrorPolicy.frameSize(3840, 2160)
        assertTrue("width is capped", w <= MirrorPolicy.MAX_MIRROR_WIDTH)
        assertTrue("height is capped", h <= MirrorPolicy.MAX_MIRROR_HEIGHT)
        val aspect = w.toDouble() / h
        assertEquals(16.0 / 9.0, aspect, 0.02)
    }

    @Test
    fun anUnknownPanelSizeFallsBackToTheCommonOne() {
        assertEquals(800 to 480, MirrorPolicy.frameSize(0, 0))
        assertEquals(800 to 480, MirrorPolicy.frameSize(-5, 100))
    }
}
