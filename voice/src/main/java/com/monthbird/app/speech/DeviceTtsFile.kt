package com.monthbird.app.speech

import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The on-device engine, rendering to a file.
 *
 * The last resort in the speak chain: no network, no key, but also usually the
 * worst voice and sometimes no engine at all. It exists so a panel with no
 * working network still answers out loud — the same engine [DeviceSpeaker]
 * voices briefings with, driven to a file instead of the speaker because the
 * assistant chain plays the result itself (one playback path, one stop path).
 */
class DeviceTtsFile(private val context: Context) : TtsProvider {

    private var engine: TextToSpeech? = null
    private var engineReady = false

    override fun unavailableReason(): String? = when {
        !hasEngine(context) -> "no device speech engine"
        else -> null
    }

    override suspend fun synthesize(text: String, locale: Locale, out: File): Boolean =
        withContext(Dispatchers.IO) {
            if (text.isBlank()) return@withContext false
            val tts = ready(locale) ?: return@withContext false
            out.parentFile?.mkdirs()
            val file = out.absolutePath
            val done = CountDownLatch(1)
            var ok = false
            // API 21+ returns an utterance id here; < 21 ignores it, so the
            // latch keeps a bounded wait either way.
            tts.synthesizeToFile(text, android.os.Bundle(), java.io.File(file), "monthbird-tts")
            ok = true
            // synthesizeToFile queues; wait for the engine to finish writing.
            tts.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) = done.countDown()
                override fun onError(utteranceId: String?) {
                    ok = false
                    done.countDown()
                }
            })
            done.await(30, TimeUnit.SECONDS) && ok && out.length() > 0
        }

    private fun ready(locale: Locale): TextToSpeech? {
        if (engine != null && engineReady) {
            engine?.language = locale
            return engine
        }
        val latch = CountDownLatch(1)
        var ok = false
        val tts = TextToSpeech(context) { status ->
            ok = status == TextToSpeech.SUCCESS
            latch.countDown()
        }
        latch.await(10, TimeUnit.SECONDS)
        if (!ok) return null
        tts.language = locale
        engine = tts
        engineReady = true
        return tts
    }

    companion object {
        /** Whether any TTS engine is installed; the settings page shows the reason. */
        fun hasEngine(context: Context): Boolean = runCatching {
            context.packageManager.queryIntentActivities(
                Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE),
                0,
            ).isNotEmpty()
        }.getOrDefault(false)
    }
}
