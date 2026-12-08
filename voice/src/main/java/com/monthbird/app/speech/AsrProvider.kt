package com.monthbird.app.speech

import java.util.Locale

/**
 * One way of turning recorded speech into text.
 *
 * The input side of the assistant chain. The reference implementation sends a
 * finished recording to a service, not a live microphone stream: a wall panel's
 * far-field mic produces one utterance per press of the orb, and a file of
 * recorded audio is a first-class input on purpose — a panel with no working
 * microphone (most cheap panels) is tested by feeding it a sound file, which
 * is also how the chain itself is verified without anyone talking to it.
 *
 * A streaming recogniser is a different provider, not a change to this one:
 * the phase machine above ([com.monthbird.app.ui] owns the states) only ever
 * needs "the utterance, as text", whatever produced it.
 */
interface AsrProvider {

    /** Why this provider cannot recognise now, or null when it can. */
    fun unavailableReason(): String?

    /**
     * Recognises [audio] (a complete recording in [mime], e.g. audio/wav).
     *
     * Returns the utterance as text, or null when the provider refused (bad
     * key, dead network, silence it could not read). An empty string is a
     * valid answer — the machine heard nothing — and is the caller's problem.
     */
    suspend fun transcribe(audio: ByteArray, mime: String, locale: Locale): String?
}
