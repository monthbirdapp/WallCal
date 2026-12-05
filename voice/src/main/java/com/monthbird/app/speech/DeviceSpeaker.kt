package com.monthbird.app.speech

import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Speech through whatever engine the device ships.
 *
 * The common case and the default: most Android frames have a TTS service, and
 * using it costs no network, no account and no privacy question. It is also the
 * provider that fails most often in practice — a panel may have no engine at
 * all, or one installed without the wall's language. Both are reported through
 * [unavailableReason] so the settings page can say why rather than showing a
 * dead switch.
 *
 * Two behaviours that matter on a wall:
 *
 *  - **Initialisation is asynchronous and slow.** A `TextToSpeech` constructor
 *    returns before the engine is ready, sometimes seconds before on a low-end
 *    panel. [speak] before that is remembered as "the last thing to say" rather
 *    than dropped, because the one case that matters is the briefing requested
 *    the instant the engine came up.
 *  - **`shutdown` is mandatory.** An engine holds a service binding; a wall that
 *    runs for months and never releases it is a leak that eventually takes the
 *    process.
 */
class DeviceSpeaker(context: Context) : Speaker {

    private val appContext = context.applicationContext

    @Volatile private var engine: TextToSpeech? = null
    @Volatile private var initialised = false
    @Volatile private var languageOk = false
    @Volatile private var initFailed = false
    @Volatile private var lastReason: String? = null

    private var pendingText: String? = null
    private var pendingLocale: Locale? = null
    private val everStarted = AtomicBoolean(false)

    /** Has an engine package at all, without constructing one. */
    fun hasAnyEngine(): Boolean = DeviceSpeaker.hasEngine(appContext)

    /**
     * Brings the engine up. Idempotent, and safe to call on every settings-page
     * visit: a second call only re-applies the language.
     */
    fun prepare(locale: Locale) {
        val existing = engine
        if (existing != null) {
            applyLocale(existing, locale)
            return
        }
        if (!everStarted.compareAndSet(false, true)) return
        val tts = TextToSpeech(appContext) { status ->
            if (status != TextToSpeech.SUCCESS) {
                initFailed = true
                initialised = false
                lastReason = "no speech engine"
                return@TextToSpeech
            }
            initialised = true
            applyLocale(engine ?: return@TextToSpeech, locale)
        }
        engine = tts
    }

    private fun applyLocale(tts: TextToSpeech, locale: Locale) {
        val result = runCatching { tts.setLanguage(locale) }.getOrNull()
        languageOk = result != null &&
            result != TextToSpeech.LANG_MISSING_DATA &&
            result != TextToSpeech.LANG_NOT_SUPPORTED
        lastReason = if (languageOk) null else "language not installed"
        if (!languageOk) return
        // Slightly under natural pace: a sentence read across a room, not into
        // an earpiece.
        runCatching { tts.setSpeechRate(0.95f) }
        val text = pendingText
        val lang = pendingLocale
        if (text != null) {
            pendingText = null
            pendingLocale = null
            speakWith(tts, text, lang ?: locale)
        }
    }

    override fun unavailableReason(): String? = when {
        initFailed -> lastReason ?: "no speech engine"
        engine == null && !hasAnyEngine() -> "no speech engine"
        engine != null && initialised && !languageOk -> lastReason ?: "language not installed"
        // Still initialising is not "unavailable": the caller should try, and
        // the text will be spoken once the engine is up.
        else -> null
    }

    override fun speak(text: String, locale: Locale): Boolean {
        if (text.isBlank()) return false
        val tts = engine
        if (tts == null || !initialised || !languageOk) {
            pendingText = text
            pendingLocale = locale
            // Report accepted: it will be spoken when ready. A caller that
            // treated this as failure would fall back to a second provider and
            // then hear the briefing twice.
            return true
        }
        return speakWith(tts, text, locale)
    }

    private fun speakWith(tts: TextToSpeech, text: String, locale: Locale): Boolean = runCatching {
        tts.setLanguage(locale)
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "briefing-${System.nanoTime()}") ==
            TextToSpeech.SUCCESS
    }.getOrDefault(false)

    override fun stop() {
        runCatching { engine?.stop() }
    }

    override fun shutdown() {
        runCatching { engine?.stop() }
        runCatching { engine?.shutdown() }
        engine = null
        initialised = false
        languageOk = false
        everStarted.set(false)
        pendingText = null
        pendingLocale = null
    }

    companion object {
        /**
         * Whether the device has any TTS service installed.
         *
         * Asked of the package manager rather than by constructing
         * `TextToSpeech`, because constructing one is the expensive thing this
         * check exists to avoid.
         */
        fun hasEngine(context: Context): Boolean = runCatching {
            context.packageManager.queryIntentServices(
                Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0,
            ).isNotEmpty()
        }.getOrDefault(false)
    }
}
