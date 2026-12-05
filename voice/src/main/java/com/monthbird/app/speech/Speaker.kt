package com.monthbird.app.speech

import java.util.Locale

/**
 * One way of saying a sentence out loud.
 *
 * Both a device engine and a network service implement this, and nothing above
 * it knows which is in use. That is the whole point: the wall must not be tied
 * to an engine that may be missing from a cheap panel, and it must not be tied
 * to a cloud account either. The setting picks one; an unavailable provider
 * falls back to the other rather than going silent.
 *
 * Deliberately not a "play audio file" interface. The input is text, because a
 * wall's briefing is composed as text (see `VoiceBriefing` in `:core`) and each
 * provider decides how to voice it. Handing a provider pre-rendered audio would
 * mean the sender has to pick a voice, which is exactly the choice this seam
 * exists to keep local.
 */
interface Speaker {

    /** Why this provider cannot speak now, or null when it can. */
    fun unavailableReason(): String?

    /**
     * Speaks [text] in [locale], replacing whatever is currently being spoken.
     *
     * Returns false when the provider refused at call time (a dead connection, a
     * lost engine); the caller may then try a fallback. Returns true when the
     * request was accepted — not when it finished, because nothing waits for a
     * briefing to finish.
     */
    fun speak(text: String, locale: Locale): Boolean

    /** Stops speaking without tearing the provider down. */
    fun stop()

    /** Releases resources. Called when the wall leaves wall mode or the app dies. */
    fun shutdown()
}
