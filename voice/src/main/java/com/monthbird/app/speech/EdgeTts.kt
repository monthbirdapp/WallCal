package com.monthbird.app.speech

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * Microsoft's read-aloud endpoint, the one the Edge browser uses.
 *
 * Free, keyed by nothing, and the best voices available to the wall — which is
 * why it is first in the chain. The cost is that the endpoint is undocumented:
 * the handshake wants a `Sec-MS-GEC` proof (a SHA-256 over the clock rounded
 * down to five minutes, salted with a fixed client token), the request is an
 * SSML frame over a WebSocket, and the audio comes back as binary frames
 * tagged `Path:audio` until a `Path:turn.end`. This file encodes exactly that
 * protocol and nothing else.
 *
 * It is also the provider most likely to be refused: Microsoft blocks some
 * regions and some datacenter addresses with a bare 403. That is fine — the
 * interface is [TtsProvider], the caller holds the fallback chain, and a
 * refusal here just means the next provider speaks instead.
 */
class EdgeTts(
    @Suppress("unused") private val context: Context,
    private val voiceFor: (Locale) -> String = ::defaultVoice,
    private val tempDir: File,
) : TtsProvider {

    override fun unavailableReason(): String? = null // nothing to probe; a 403 says it at call time

    override suspend fun synthesize(text: String, locale: Locale, out: File): Boolean {
        if (text.isBlank()) return false
        val escaped = text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
        val ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' " +
            "xml:lang='en-US'><voice name='${voiceFor(locale)}'>" +
            "<prosody pitch='+0Hz' rate='+0%' volume='+0%'>$escaped</prosody></voice></speak>"
        val mp3 = File.createTempFile("edge", ".mp3", tempDir.also { it.mkdirs() })
        val ok = request(ssml, mp3)
        if (!ok) {
            mp3.delete()
            return false
        }
        out.parentFile?.mkdirs()
        if (!mp3.renameTo(out)) {
            mp3.copyTo(out, overwrite = true)
            mp3.delete()
        }
        return true
    }

    /** One WebSocket turn: speech.config, then SSML, then collect audio frames. */
    private suspend fun request(ssml: String, out: File): Boolean =
        suspendCancellableCoroutine { cont ->
            val audio = java.io.ByteArrayOutputStream()
            var done = false
            fun finish(ok: Boolean) {
                if (done) return
                done = true
                if (ok) {
                    out.writeBytes(audio.toByteArray())
                }
                if (cont.isActive) cont.resumeWith(Result.success(ok))
            }
            val wsUrl = "$WSS_URL&ConnectionId=${randomHex()}" +
                "&Sec-MS-GEC=${secMsGec()}" +
                "&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION"
            val request = Request.Builder()
                .url(wsUrl)
                .header("Pragma", "no-cache")
                .header("Cache-Control", "no-cache")
                .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
                .header("User-Agent", USER_AGENT)
                .header("Cookie", "muid=${randomHex().uppercase()};")
                .build()
            val ws = http.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val timestamp = httpDate()
                    webSocket.send(
                        "X-Timestamp:$timestamp\r\n" +
                            "Content-Type:application/json; charset=utf-8\r\n" +
                            "Path:speech.config\r\n\r\n" +
                            "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{" +
                            "\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"false\"}," +
                            "\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}\r\n",
                    )
                    webSocket.send(
                        "X-RequestId:${randomHex()}\r\n" +
                            "Content-Type:application/ssml+xml\r\n" +
                            "X-Timestamp:${timestamp}Z\r\n" +
                            "Path:ssml\r\n\r\n$ssml",
                    )
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if ("Path:turn.end" in text) {
                        finish(audio.size() > 0)
                        webSocket.close(1000, "done")
                    }
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    val data = bytes.toByteArray()
                    val path = indexOf(data, "Path:")
                    if (path >= 0 && regionMatches(data, path, "audio")) {
                        val body = indexOf(data, "\r\n\r\n")
                        if (body >= 0) audio.write(data, body + 4, data.size - body - 4)
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    finish(false)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    finish(audio.size() > 0)
                }
            })
            cont.invokeOnCancellation { done = true; runCatching { ws.close(1000, "cancelled") } }
        }

    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    companion object {
        /** A UUID without dashes, the id format the service expects. */
        fun randomHex(): String = UUID.randomUUID().toString().replace("-", "")

        private const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
        private const val CHROMIUM_FULL_VERSION = "143.0.3650.75"
        private const val SEC_MS_GEC_VERSION = "1-$CHROMIUM_FULL_VERSION"
        private const val WSS_URL =
            "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1" +
                "?TrustedClientToken=$TRUSTED_CLIENT_TOKEN"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0"
        private const val WIN_EPOCH = 11644473600L

        /**
         * The DRM proof: Windows file time, floored to five minutes, times ten
         * million, hashed with the fixed token. Microsoft accepts a window of
         * a few minutes, so clock skew is tolerated but a wrong formula is not.
         */
        fun secMsGec(nowMs: Long = System.currentTimeMillis()): String {
            var ticks = nowMs / 1000 + WIN_EPOCH
            ticks -= ticks % 300
            ticks *= 10_000_000L
            val sha = MessageDigest.getInstance("SHA-256")
                .digest("$ticks$TRUSTED_CLIENT_TOKEN".toByteArray(Charsets.US_ASCII))
            return sha.joinToString("") { "%02X".format(it) }
        }

        /** JavaScript-style UTC date, the format the service expects. */
        fun httpDate(nowMs: Long = System.currentTimeMillis()): String {
            val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
            cal.timeInMillis = nowMs
            val days = arrayOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
            val months = arrayOf(
                "Jan", "Feb", "Mar", "Apr", "May", "Jun",
                "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
            )
            return "%s %s %02d %04d %02d:%02d:%02d GMT+0000 (Coordinated Universal Time)".format(
                days[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1],
                months[cal.get(java.util.Calendar.MONTH)],
                cal.get(java.util.Calendar.DAY_OF_MONTH),
                cal.get(java.util.Calendar.YEAR),
                cal.get(java.util.Calendar.HOUR_OF_DAY),
                cal.get(java.util.Calendar.MINUTE),
                cal.get(java.util.Calendar.SECOND),
            )
        }

        private fun indexOf(data: ByteArray, key: String): Int {
            val needle = key.toByteArray(Charsets.US_ASCII)
            outer@ for (i in 0..data.size - needle.size) {
                for (j in needle.indices) {
                    if (data[i + j] != needle[j]) continue@outer
                }
                return i
            }
            return -1
        }

        private fun regionMatches(data: ByteArray, offset: Int, word: String): Boolean {
            val needle = word.toByteArray(Charsets.US_ASCII)
            if (offset + needle.size > data.size) return false
            for (j in needle.indices) {
                if (data[offset + j] != needle[j]) return false
            }
            return true
        }

        /** Chinese and English by locale; the multilingual voice otherwise. */
        fun defaultVoice(locale: Locale): String = when {
            locale.language.startsWith("zh") -> "zh-CN-XiaoxiaoNeural"
            locale.language.startsWith("en") -> "en-US-EmmaMultilingualNeural"
            else -> "en-US-EmmaMultilingualNeural"
        }
    }
}
