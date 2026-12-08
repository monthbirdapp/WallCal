package com.monthbird.app.speech

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The household's paid speech key, one key for speaking and recognising.
 *
 * AssemblyAI serves three things this chain uses, each on its own host: the
 * recogniser (`sync.assemblyai.com/v1/transcribe`, one synchronous multipart
 * POST for recordings up to twenty minutes), the voices
 * (`tts.us.assemblyai.com/v1/speech`, one JSON POST returning audio bytes),
 * and the LLM gateway (an OpenAI-compatible chat endpoint the assistant
 * client already speaks). The same key authorises all three, which is why
 * this file exists as two small providers rather than one service class.
 *
 * Kept on plain [HttpURLConnection] like the rest of the voice module: these
 * are two request-response calls, and a client library would be more code
 * than the calls.
 */
class AssemblyAiTts(private val apiKey: String) : TtsProvider {

    override fun unavailableReason(): String? = if (apiKey.isBlank()) "no speech key" else null

    override suspend fun synthesize(text: String, locale: Locale, out: File): Boolean =
        withContext(Dispatchers.IO) {
            if (apiKey.isBlank() || text.isBlank()) return@withContext false
            val body = "{\"text\":" + jsonString(text) +
                ",\"voice_id\":\"" + voiceFor(locale) + '"' +
                ",\"language\":\"" + languageName(locale) + '"' +
                ",\"encoding\":\"mp3\",\"stream\":false}"
            val audio = post(
                url = "https://tts.us.assemblyai.com/v1/speech",
                apiKey = apiKey,
                contentType = "application/json",
                body = body.toByteArray(Charsets.UTF_8),
            ) ?: return@withContext false
            out.parentFile?.mkdirs()
            try {
                out.outputStream().use { it.write(audio) }
            } catch (e: IOException) {
                return@withContext false
            }
            true
        }

    private fun voiceFor(locale: Locale): String =
        if (locale.language.startsWith("zh")) "aai-kanon" else "aai-kyla"

    private fun languageName(locale: Locale): String =
        if (locale.language.startsWith("zh")) "chinese" else "english"
}

class AssemblyAiAsr(private val apiKey: String) : AsrProvider {

    override fun unavailableReason(): String? = if (apiKey.isBlank()) "no speech key" else null

    override suspend fun transcribe(audio: ByteArray, mime: String, locale: Locale): String? =
        withContext(Dispatchers.IO) {
            if (apiKey.isBlank() || audio.isEmpty()) return@withContext null
            val boundary = "monthbird" + System.currentTimeMillis()
            // Multipart with the audio as raw binary; the optional config part
            // is omitted — the defaults read one utterance fine. The service
            // trusts the declared type, and a bench may push an mp3 under a
            // .wav name — sniff the bytes, not the caller.
            val head = (
                "--" + boundary + "\r\n" +
                    "Content-Disposition: form-data; name=\"audio\"; " +
                    "filename=\"utterance\"\r\n" +
                    "Content-Type: " + (sniff(audio) ?: mime) + "\r\n\r\n"
                ).toByteArray(Charsets.US_ASCII)
            val tail = ("\r\n--" + boundary + "--\r\n").toByteArray(Charsets.US_ASCII)
            val body = head + audio + tail
            val reply = post(
                url = "https://sync.assemblyai.com/v1/transcribe",
                apiKey = apiKey,
                contentType = "multipart/form-data; boundary=" + boundary,
                body = body,
                modelHeader = MODEL,
            )?.toString(Charsets.UTF_8) ?: return@withContext null
            // The reply is one small JSON object; pull the "text" field without
            // pulling a JSON dependency into this module.
            TEXT_FIELD.find(reply)?.groupValues?.getOrNull(1)?.trim()
        }

    private companion object {
        /** The recogniser routes by this header; omitting it is a 4xx. */
        const val MODEL = "universal-3-6-pro"

        /** RIFF/WAV, MP3 (ID3 tag or frame sync), else trust the caller. */
        fun sniff(audio: ByteArray): String? = when {
            audio.size > 12 && String(audio, 0, 4, Charsets.US_ASCII) == "RIFF" -> "audio/wav"
            audio.size > 3 && String(audio, 0, 3, Charsets.US_ASCII) == "ID3" -> "audio/mpeg"
            audio.size > 2 &&
                (audio[0].toInt() and 0xFF) == 0xFF && (audio[1].toInt() and 0xE0) == 0xE0 ->
                "audio/mpeg"
            else -> null
        }

        /** The transcript field; escapes stay as the service sent them. */
        val TEXT_FIELD = Regex("\"text\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
    }
}

/** The two requests these providers make differ only in URL, headers, body. */
private fun post(
    url: String,
    apiKey: String,
    contentType: String,
    body: ByteArray,
    modelHeader: String? = null,
): ByteArray? = runCatching {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.requestMethod = "POST"
    connection.connectTimeout = 10_000
    connection.readTimeout = 60_000
    connection.doOutput = true
    connection.setRequestProperty("Content-Type", contentType)
    connection.setRequestProperty("Authorization", apiKey)
    if (modelHeader != null) connection.setRequestProperty("X-AAI-Model", modelHeader)
    connection.outputStream.use { it.write(body) }
    val code = connection.responseCode
    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
    val payload = stream?.readBytes() ?: ByteArray(0)
    if (code !in 200..299) {
        android.util.Log.w(
            "MonthbirdSpeech",
            "speech service HTTP $code: " + payload.toString(Charsets.UTF_8).take(200),
        )
        return@runCatching null
    }
    payload
}.getOrElse {
    android.util.Log.w("MonthbirdSpeech", "speech request failed", it)
    null
}

/** One JSON string literal, quotes and backslashes escaped. */
private fun jsonString(raw: String): String = buildString {
    append('"')
    for (c in raw) {
        when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
    }
    append('"')
}
