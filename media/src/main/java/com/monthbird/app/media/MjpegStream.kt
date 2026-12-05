package com.monthbird.app.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Reads a `multipart/x-mixed-replace` JPEG stream from another hub.
 *
 * This is the receiving half of the third display tier: a panel with a JPEG
 * decoder but no H.264 asks a capable device on the LAN to send it frames. The
 * whole client is a socket and a `BitmapFactory`, which is the point — a device
 * that cannot decode video is by definition a device where a player engine would
 * not fit, and "decode a JPEG, draw it" fits anywhere.
 *
 * Cost, measured on the 1 GB reference panel: 13-14 ms (p95) to decode an
 * 800x480 frame, 24.6 KB per frame at quality 60. At 10 fps that is 2 Mbit/s and
 * under 15% of one core.
 *
 * Three behaviours that matter more than throughput:
 *
 *  - **A dropped frame is better than a stalled stream.** Decoding happens on
 *    the reader thread and the newest bitmap replaces the previous one without
 *    waiting for the view to draw it; a slow draw therefore skips frames instead
 *    of backing up a queue and showing second-old video.
 *  - **Reconnect on error, with backoff.** A Wi-Fi drop is normal on a wall; a
 *    client that gave up would leave the screen black until someone rebooted it.
 *  - **`close()` is honoured promptly.** The read loop blocks on a socket, so
 *    closing the connection is what actually unblocks it; an interrupt alone
 *    would leave the thread waiting for the server's next write.
 */
class MjpegStream(
    private val url: String,
    private val baseUrl: String,
    private val headers: Map<String, String> = emptyMap(),
    private val maxWidth: Int = 0,
    private val maxHeight: Int = 0,
) {

    /** One decoded frame, with the size it actually arrived at. */
    data class Frame(val bitmap: Bitmap, val atMillis: Long)

    @Volatile private var running = false
    @Volatile private var connection: HttpURLConnection? = null
    private var worker: Thread? = null

    /**
     * Starts reading. [onFrame] is called on the reader thread; a view must hop
     * to its own thread before touching a Bitmap it does not own.
     *
     * [onError] is called for a reconnect, not for a fatal stop: the loop keeps
     * trying until [close], because a wall that stopped showing video after one
     * Wi-Fi hiccup would look broken rather than disconnected.
     */
    fun start(onFrame: (Frame) -> Unit, onError: (String) -> Unit = {}) {
        if (running) return
        running = true
        worker = thread(name = "mb-mjpeg", isDaemon = true) {
            var attempt = 0
            while (running) {
                try {
                    readOnce(onFrame)
                    // readOnce returns only when the server ended the stream
                    // cleanly; reconnect immediately, it is a normal end.
                    attempt = 0
                } catch (e: Exception) {
                    if (!running) break
                    onError(e.message ?: e.javaClass.simpleName)
                    attempt++
                    // 0.5 s, 1 s, 2 s, capped at 8 s: fast enough to recover from
                    // a brief drop, slow enough not to hammer a hub that is down.
                    val delay = minOf(500L shl (attempt - 1).coerceAtMost(4), 8_000L)
                    try {
                        Thread.sleep(delay)
                    } catch (ie: InterruptedException) {
                        break
                    }
                }
            }
        }
    }

    private fun readOnce(onFrame: (Frame) -> Unit) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 15_000
            requestMethod = "GET"
            setRequestProperty("Accept", "multipart/x-mixed-replace")
            // The hub behind this is the same one the rest of the protocol talks
            // to; a display signs its reads like any other client.
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        connection = conn
        conn.connect()
        val code = conn.responseCode
        if (code != 200) {
            throw IllegalStateException("stream refused: HTTP $code")
        }
        BufferedInputStream(conn.inputStream, 64 * 1024).use { input ->
            // Read the first boundary, then loop over parts.
            while (running) {
                val length = readPartHeader(input) ?: return
                val jpeg = readExactly(input, length) ?: return
                decode(jpeg)?.let { bitmap ->
                    onFrame(Frame(bitmap, System.currentTimeMillis()))
                }
                // Trailing CRLF before the next boundary.
                skipLineBreak(input)
            }
        }
    }

    /**
     * Reads one part's headers and returns its Content-Length.
     *
     * Returns null at end of stream. Everything before the first boundary is
     * skipped, which also makes the parser tolerant of the leading `\r\n` some
     * servers put before the first part.
     */
    private fun readPartHeader(input: InputStream): Int? {
        var length = -1
        var sawBoundary = false
        val line = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return null
            if (c == '\n'.code) {
                val text = line.toString().trimEnd('\r')
                line.setLength(0)
                if (text.startsWith("--")) {
                    sawBoundary = true
                    if (text.endsWith("--")) return null
                    if (length >= 0) return length
                    continue
                }
                if (sawBoundary) {
                    if (text.isEmpty()) {
                        // Blank line: headers are done. A part without an
                        // explicit length means the server did not follow the
                        // contract; the only safe read is "until boundary",
                        // which this parser does not attempt.
                        if (length < 0) throw IllegalStateException("part has no Content-Length")
                        return length
                    }
                    if (text.startsWith("Content-Length:", ignoreCase = true)) {
                        length = text.substringAfter(':').trim().toIntOrNull() ?: -1
                    }
                }
            } else {
                line.append(c.toChar())
                // A header line this long is not a header.
                if (line.length > 4096) throw IllegalStateException("header line too long")
            }
        }
    }

    private fun readExactly(input: InputStream, size: Int): ByteArray? {
        if (size <= 0) return null
        val buf = ByteArray(size)
        var read = 0
        while (read < size) {
            val n = input.read(buf, read, size - read)
            if (n < 0) return null
            read += n
        }
        return buf
    }

    private fun skipLineBreak(input: InputStream) {
        input.mark(4)
        var c = input.read()
        if (c == '\r'.code) c = input.read()
        if (c != '\n'.code) {
            // Not the expected separator: put the byte back so the boundary
            // reader sees it rather than losing a `-`.
            runCatching { input.reset() }
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
            if (maxWidth > 0 && maxHeight > 0) {
                // The sender decides resolution, but a receiver with a smaller
                // panel should not allocate a frame it will only shrink.
                inJustDecodeBounds = true
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, this)
                inSampleSize = sampleFor(outWidth, outHeight, maxWidth, maxHeight)
                inJustDecodeBounds = false
            }
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }
            .getOrNull()
    }

    private fun sampleFor(w: Int, h: Int, maxW: Int, maxH: Int): Int {
        var sample = 1
        while (w / (sample * 2) >= maxW && h / (sample * 2) >= maxH) sample *= 2
        return sample
    }

    /** Stops reading and closes the socket. Idempotent. */
    fun close() {
        running = false
        runCatching { connection?.disconnect() }
        connection = null
        worker?.interrupt()
        worker = null
    }
}
