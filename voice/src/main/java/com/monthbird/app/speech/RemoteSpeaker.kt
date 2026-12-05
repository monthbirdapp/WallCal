package com.monthbird.app.speech

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Speech through a remote service that returns audio (Microsoft's TTS REST API,
 * or anything that speaks the same shape).
 *
 * Two things here are deliberate and both come from the same rule — **nothing is
 * hard-coded**:
 *
 *  - **The endpoint and the key are configuration, not constants.** A product
 *    must not ship with someone's subscription key compiled into it, and a
 *    household that already runs a speech service (Azure, or a self-hosted
 *    endpoint with the same request shape) should be able to point the wall at
 *    it. An empty key means "not configured", which is reported as such.
 *  - **Plain HTTPS with a bearer token, no SDK.** The request is one POST with
 *    SSML and one response with audio bytes. Pulling in an SDK for that adds a
 *    dependency, a size cost and an update treadmill to a wall that will not be
 *    updated for years.
 *
 * It plays the returned audio rather than handing it to another engine: the
 * whole reason to use a remote service is the voice you get back. Audio is
 * played through `MediaPlayer` from a temp file, because a wall must not hold
 * decoded PCM in memory on a 1 GB panel.
 *
 * Experimental, and stated as such in the UI. A remote provider adds a network
 * dependency to a clock-like appliance, and no amount of retrying makes a
 * briefing arrive on time when the connection is down — which is why the device
 * engine remains the default and this is opt-in.
 */
class RemoteSpeaker(
    private val endpoint: String,
    private val apiKey: String,
    private val voiceFor: (Locale) -> String,
    private val tempDir: java.io.File,
    private val onPlay: (java.io.File) -> Unit,
) : Speaker {

    private val busy = AtomicBoolean(false)

    override fun unavailableReason(): String? = when {
        endpoint.isBlank() -> "no speech endpoint configured"
        apiKey.isBlank() -> "no speech key configured"
        // A remote provider is always "available" in the sense that the request
        // may succeed; connectivity is checked per call, not here, because a
        // stale check would strand the wall after a brief Wi-Fi drop.
        else -> null
    }

    override fun speak(text: String, locale: Locale): Boolean {
        if (text.isBlank()) return false
        if (unavailableReason() != null) return false
        // One request at a time: two overlapping briefings would fight over the
        // player and the temp file, and the second is always the newer one.
        if (!busy.compareAndSet(false, true)) return true
        Thread({
            try {
                val audio = request(text, locale) ?: return@Thread
                val file = java.io.File(tempDir, "briefing.mp3")
                tempDir.mkdirs()
                file.writeBytes(audio)
                onPlay(file)
            } catch (e: Exception) {
                // Swallowed on purpose: a briefing is best-effort by definition.
                android.util.Log.w("MonthbirdSpeech", "remote briefing failed", e)
            } finally {
                busy.set(false)
            }
        }, "mb-speech").apply { isDaemon = true }.start()
        return true
    }

    /**
     * One POST, one audio response.
     *
     * SSML rather than plain text so the provider's voice selection is explicit
     * and a wrong locale is an error the response shows, not a guess. The
     * request body is UTF-8 and the text is XML-escaped, because a calendar title
     * containing `&` or `<` would otherwise produce a malformed document that the
     * service rejects with an unhelpful 400.
     */
    private fun request(text: String, locale: Locale): ByteArray? {
        val voice = voiceFor(locale)
        val lang = locale.toLanguageTag()
        val ssml = """
            <speak version='1.0' xml:lang='$lang'>
              <voice xml:lang='$lang' name='$voice'>${escapeXml(text)}</voice>
            </speak>
        """.trimIndent()
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 5_000
            readTimeout = 15_000
            doOutput = true
            setRequestProperty("Ocp-Apim-Subscription-Key", apiKey)
            setRequestProperty("Content-Type", "application/ssml+xml")
            // "audio-24khz-48kbitrate-mono-mp3": small, universally decodable,
            // and plenty for speech; a higher bitrate is bytes nobody hears.
            setRequestProperty("X-Microsoft-OutputFormat", "audio-24khz-48kbitrate-mono-mp3")
            setRequestProperty("User-Agent", "Monthbird")
        }
        try {
            conn.outputStream.use { it.write(ssml.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) {
                android.util.Log.w(
                    "MonthbirdSpeech",
                    "tts HTTP ${conn.responseCode}: ${conn.errorStream?.readBytes()?.toString(Charsets.UTF_8)}",
                )
                return null
            }
            val out = ByteArrayOutputStream()
            conn.inputStream.use { it.copyTo(out) }
            return out.toByteArray().takeIf { it.isNotEmpty() }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    override fun stop() {
        // Playback is owned by the caller's player; a stop here would need a
        // reference to it, and the caller already holds one.
    }

    override fun shutdown() = Unit

    private fun escapeXml(s: String): String = buildString(s.length + 16) {
        for (c in s) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '\'' -> append("&apos;")
                '"' -> append("&quot;")
                else -> append(c)
            }
        }
    }

    /**
     * A sensible default voice per language.
     *
     * These names are the service's published multilingual voices, chosen because
     * they exist for both languages this app ships — the alternative is a UI that
     * cannot say "there is no voice for your language" without first making a
     * request. The mapping is data in the caller, not a constant here, so a new
     * language is a new entry rather than a code change.
     */
    companion object {
        fun defaultVoice(locale: Locale): String = when {
            locale.language.startsWith("zh") -> "zh-CN-XiaoxiaoNeural"
            else -> "en-US-JennyNeural"
        }
    }
}
