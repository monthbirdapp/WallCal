package com.monthbird.app.speech

import java.io.File
import java.util.Locale

/**
 * One way of turning text into an audio file.
 *
 * The sibling of [Speaker] for the assistant chain: a briefing only needs to be
 * *voiced*, but an assistant turn needs the audio materialised first (it plays
 * through the same [SpeechKit] later, and a debug run feeds the file straight
 * to the recogniser instead of a microphone). Like [Speaker], the point of the
 * seam is that nothing above it knows which service is in use: a wall must run
 * with no cloud account, and a cloud voice must not be welded to one app.
 *
 * Implementations ship with the product:
 *
 *  - [EdgeTts] — Microsoft's free read-aloud endpoint, no key, best voices.
 *  - [AssemblyAiTts] — the household's paid speech key, when Edge is blocked.
 *  - [DeviceTtsFile] — the on-device engine, no network at all.
 *
 * A wall tries them in that order and stops at the first that works, so a
 * network change silently moves the voice rather than going silent.
 */
interface TtsProvider {

    /** Why this provider cannot speak now, or null when it can. */
    fun unavailableReason(): String?

    /**
     * Renders [text] in [locale] into [out], replacing whatever [out] holds.
     *
     * Returns false when the provider refused at call time (a dead connection,
     * a missing engine); the caller may then try the next provider. Blocking —
     * an assistant turn is already waiting on the model, so one more awaited
     * call is fine, and the caller shows a speaking phase until the file plays.
     */
    suspend fun synthesize(text: String, locale: Locale, out: File): Boolean
}
