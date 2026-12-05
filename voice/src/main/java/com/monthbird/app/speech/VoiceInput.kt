package com.monthbird.app.speech

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.monthbird.app.voice.WakeWord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/**
 * Hands-free input: listen for a wake phrase, then a request, then stop.
 *
 * **Foreground only, by design.** Continuous background listening is the thing a
 * wall must not do: it drains the panel, it needs a microphone permission held
 * for the life of a device that runs for months, and it is exactly the promise a
 * household does not want from a calendar. So this class is started when the
 * month screen is visible and stopped when it is not, and it stops listening on
 * its own between utterances — the recogniser is not kept hot.
 *
 * The pipeline is three steps and each one can fail on its own:
 *
 * ```
 * SpeechRecognizer (one utterance) -> WakeWord.match -> request text
 *                                  -> WakeOnly      -> listen once more
 *                                  -> NoMatch       -> ignore, listen again
 * ```
 *
 * What it does *not* do: recognise continuously in one `SpeechRecognizer` session.
 * Android's recogniser ends a session on silence, and re-arming it is the only
 * reliable way to keep a long-lived listener going; the alternative — setting
 * `EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS` very high — leaves the
 * session open until the system kills it, which on the reference panel is a few
 * minutes of silence later.
 *
 * The wake phrase is configuration (defaults in `WakeWord`), and the request is
 * handed back as text: this class never knows there is an assistant, which is
 * what lets the same input feed the assistant, a settings command, or nothing.
 */
class VoiceInput(
    private val context: Context,
    private val onRequest: (String) -> Unit,
    private val onStatus: (Status) -> Unit = {},
) {

    enum class Status {
        /** Not listening; the feature is off or the screen is not visible. */
        OFF,
        /** Listening for the wake phrase. */
        LISTENING,
        /** Heard the wake phrase; listening for the request. */
        AWAITING_REQUEST,
        /** Not available on this device. */
        UNAVAILABLE,
    }

    /**
     * What is missing, if anything.
     *
     * Three reasons rather than one "unavailable", because the fixes differ: a
     * missing recogniser is unfixable, a missing grant is a dialog, and a panel
     * with no microphone is hardware. Collapsing them tells a household nothing
     * it can act on.
     */
    enum class Reason { NO_RECOGNISER, NO_PERMISSION, NO_MICROPHONE }

    private val _status = MutableStateFlow(Status.OFF)
    val status: StateFlow<Status> = _status

    private var recognizer: SpeechRecognizer? = null
    private var running = false
    private var awaitingRequest = false
    private var locale: Locale = Locale.getDefault()
    private var phrases: List<String> = emptyList()

    /**
     * Starts listening. Idempotent; call from a `DisposableEffect` tied to the
     * month screen so background listening is impossible by construction.
     */
    fun start(locale: Locale = Locale.getDefault(), phrases: List<String> = WakeWord.defaults(locale)) {
        if (running) return
        if (unavailableReason(context) != null) {
            setStatus(Status.UNAVAILABLE)
            return
        }
        this.locale = locale
        this.phrases = phrases
        running = true
        awaitingRequest = false
        beginListening()
    }

    /** Stops listening and releases the recogniser. Idempotent. */
    fun stop() {
        running = false
        awaitingRequest = false
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
        setStatus(Status.OFF)
    }

    private fun beginListening() {
        if (!running) return
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(listener)
            }
        }
        setStatus(if (awaitingRequest) Status.AWAITING_REQUEST else Status.LISTENING)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            // Longer than the default 1.5s: a person saying a wake phrase and
            // then thinking is normal, and cutting them off mid-thought is the
            // complaint smart speakers get.
            putExtra(
                RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (awaitingRequest) WakeWord.FOLLOW_UP_TIMEOUT_MS.toLong() else 2_000L,
            )
        }
        runCatching { recognizer?.startListening(intent) }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit

        override fun onError(error: Int) {
            // SpeechRecognizer reports "no speech" and "speech timed out" as
            // errors. They are not failures here: they mean "nothing was said",
            // which is the normal state of a quiet room, and the loop continues.
            if (!running) return
            restartSoon()
        }

        override fun onResults(results: Bundle?) {
            if (!running) return
            val heard = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                .orEmpty()
            handle(heard)
        }

        override fun onPartialResults(partialResults: Bundle?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun handle(heard: String) {
        if (awaitingRequest) {
            // The wake has already happened; whatever comes next is the request,
            // even if the person repeats the wake word (a recogniser sometimes
            // does). The request is delivered as-is: trimming a wake word that
            // might be part of a question ("月鸟说…") would be worse than passing
            // it along.
            awaitingRequest = false
            val request = heard.trim()
            if (request.isNotEmpty()) onRequest(request)
            restartSoon()
            return
        }
        when (val match = WakeWord.match(heard, phrases)) {
            is WakeWord.Match.Inline -> {
                onRequest(match.request)
                restartSoon()
            }
            WakeWord.Match.WakeOnly -> {
                awaitingRequest = true
                // A second pass immediately, rather than waiting for the last
                // session to finish: the household expects to keep talking.
                runCatching { recognizer?.cancel() }
                restartSoon(delayMs = 150)
            }
            WakeWord.Match.NoMatch -> restartSoon()
        }
    }

    /**
     * Re-arms after a short pause.
     *
     * `SpeechRecognizer` cannot be restarted inside its own callback; a small
     * delay is what keeps `startListening` from being rejected with
     * `ERROR_RECOGNIZER_BUSY`.
     */
    private fun restartSoon(delayMs: Long = 300) {
        if (!running) return
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (running) beginListening()
        }, delayMs)
    }

    private fun setStatus(status: Status) {
        _status.value = status
        onStatus(status)
    }

    companion object {
        /** Whether a speech recogniser exists on this device. Never throws. */
        fun isAvailable(context: Context): Boolean =
            runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)

        /** What is missing, if anything. */
        fun unavailableReason(context: Context): Reason? = when {
            !isAvailable(context) -> Reason.NO_RECOGNISER
            !hasMicrophonePermission(context) -> Reason.NO_PERMISSION
            !hasMicrophone(context) -> Reason.NO_MICROPHONE
            else -> null
        }

        fun hasMicrophonePermission(context: Context): Boolean =
            android.content.pm.PackageManager.PERMISSION_GRANTED ==
                androidx.core.content.ContextCompat.checkSelfPermission(
                    context, android.Manifest.permission.RECORD_AUDIO,
                )

        /** A microphone the panel may not have at all, with or without a grant. */
        fun hasMicrophone(context: Context): Boolean = runCatching {
            context.packageManager.hasSystemFeature(
                android.content.pm.PackageManager.FEATURE_MICROPHONE,
            )
        }.getOrDefault(false)
    }
}
