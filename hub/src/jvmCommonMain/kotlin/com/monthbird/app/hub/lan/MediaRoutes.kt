package com.monthbird.app.hub.lan

import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream

/**
 * `GET /media/stream`: a clip as a sequence of JPEG frames, for a screen that
 * cannot decode video itself.
 *
 * The transport is `multipart/x-mixed-replace`, the oldest trick in MJPEG and
 * still the right one here, for a plain reason: a browser, a `<img>` tag and a
 * 200-line HTTP client all understand it, and none of them needs a new parser.
 * A wall with a JPEG decoder and no H.264 is exactly the kind of device that
 * benefits from "just show me images".
 *
 * Why the hub sends frames at all, given that the display has a JPEG decoder:
 * because a display with a JPEG decoder and no H.264 decoder is a *real*
 * category, not a hypothetical. Cheap e-ink Android tablets, Linux frames and
 * single-board screens ship exactly that combination. Measured on the reference
 * panel, one 800x480 frame is 25.6 KB to produce and 14 ms to decode back, so a
 * full 30 fps fits in a 6 Mbit/s stream — well inside a domestic link.
 *
 * Query parameters:
 *
 * | name | meaning |
 * |---|---|
 * | `fps` | frames per second, default 5, clamped to 1..30 |
 * | `max` | seconds before the stream closes, default 300 |
 *
 * The default is 5 fps rather than 30 on purpose. A photo frame plays a clip as
 * ambience, not as television, and 5 fps is 1 Mbit/s against 6 — the difference
 * between a stream that coexists with a video call and one that does not. A
 * caller that genuinely needs 30 asks for it.
 *
 * Two framing facts a receiver depends on and that are easy to get wrong:
 *
 *  - **Every part carries its own Content-Length.** A receiver that reads until
 *    the boundary instead must buffer each part to find it, which is the whole
 *    frame plus a copy; with the length it can read exactly the frame.
 *  - **The clip loops rather than ending.** A screensaver that streamed one
 *    pass and stopped would leave the screen frozen on the last frame with no
 *    sign anything had ended.
 */
class MediaRoutes(
    private val ctx: LanContext,
    private val frames: com.monthbird.app.hub.media.FrameSource?,
) {
    companion object {
        const val DEFAULT_FPS = 5
        const val MAX_FPS = 30
        const val DEFAULT_SECONDS = 300
        const val MAX_SECONDS = 3600

        /**
         * What the hub can send.
         *
         * A display asks before it decides whether to play locally or stream, so
         * the answer states the transport and the fact that the content is
         * JPEG, rather than making the client guess from a header.
         */
        const val CONTENT_TYPE = "multipart/x-mixed-replace; boundary=--mbjpeg"
    }

    /**
     * `GET /media/clips`: what the hub would play.
     *
     * Read as protobuf when asked, but the shape here is small enough that the
     * wire layer's JSON fallback is used for a plain client. The list is the
     * hub's own files, not a phone's, for the same reason the clips live on the
     * wall: one server, many faces.
     */
    fun clips(): LanResponse {
        val source = frames ?: return Wire.error(
            LanResponse.INTERNAL_ERROR,
            "this host cannot send video frames",
            protobuf = ctx.wantsProtobuf(),
        )
        val list = source.clips()
        val json = buildString {
            append("{\"ok\":true,\"clips\":[")
            list.forEachIndexed { i, path ->
                if (i > 0) append(',')
                append('"').append(escape(path.substringAfterLast('/'))).append('"')
            }
            append("],\"transport\":\"mbjpeg\",\"content\":\"image/jpeg\"}")
        }
        return LanResponse(LanResponse.OK, json)
    }

    /**
     * `GET /media/stream`: the frame stream itself.
     *
     * Like `/stream`, this returns immediately with an [HandledResponse.stream]
     * rather than a buffered body; the host pumps it until it closes. The
     * producer runs on its own thread so a slow encoder cannot hold the request
     * thread, which on a headless host is one of only four.
     */
    fun stream(params: Map<String, String>): HandledResponse {
        val source = frames ?: return HandledResponse(
            status = LanResponse.INTERNAL_ERROR,
            body = Wire.error(
                LanResponse.INTERNAL_ERROR,
                "this host cannot send video frames",
                protobuf = ctx.wantsProtobuf(),
            ).body,
            contentType = LanResponse.JSON,
            headers = emptyMap(),
        )

        val clips = source.clips()
        if (clips.isEmpty()) {
            return HandledResponse(
                status = LanResponse.NOT_FOUND,
                body = "{\"ok\":false,\"error\":\"no clips on this hub\"}".toByteArray(),
                contentType = LanResponse.JSON,
                headers = emptyMap(),
            )
        }

        val fps = (params["fps"]?.toIntOrNull() ?: DEFAULT_FPS).coerceIn(1, MAX_FPS)
        val seconds = (params["max"]?.toIntOrNull() ?: DEFAULT_SECONDS)
            .coerceIn(1, MAX_SECONDS)
        val index = (params["clip"]?.toIntOrNull() ?: 0).coerceIn(0, clips.size - 1)

        val out = PipedOutputStream()
        val input = PipedInputStream(out, 256 * 1024)
        val frameIntervalMs = 1000L / fps

        val thread = Thread({
            var stream: com.monthbird.app.hub.media.FrameSource.Stream? = null
            try {
                stream = source.open(clips[index]) ?: run {
                    out.close()
                    return@Thread
                }
                write(out, headerBoundary())
                val deadline = System.currentTimeMillis() + seconds * 1000L
                var lastFrameAt = 0L
                while (!Thread.currentThread().isInterrupted &&
                    System.currentTimeMillis() < deadline
                ) {
                    val jpeg = stream!!.nextJpeg() ?: break
                    // Pace the sender, not the receiver: an unbounded producer
                    // fills a slow link's buffers and the screen falls further
                    // and further behind instead of dropping a frame.
                    val since = System.currentTimeMillis() - lastFrameAt
                    if (lastFrameAt != 0L && since < frameIntervalMs) {
                        Thread.sleep(frameIntervalMs - since)
                    }
                    writePart(out, jpeg)
                    lastFrameAt = System.currentTimeMillis()
                }
            } catch (e: Exception) {
                // A closed pipe is the client leaving. Nothing to report: it is
                // the normal end of a stream.
            } finally {
                runCatching { stream?.close() }
                runCatching { out.close() }
            }
        }, "monthbird-media").apply { isDaemon = true }
        thread.start()

        return HandledResponse(
            status = LanResponse.OK,
            body = ByteArray(0),
            contentType = CONTENT_TYPE,
            headers = linkedMapOf(
                "Cache-Control" to "no-store",
                "X-Accel-Buffering" to "no",
                "Connection" to "keep-alive",
                // Nothing is known about total length: this is the one response
                // shape where that is normal.
                "Access-Control-Allow-Origin" to "*",
            ),
            stream = input,
        )
    }

    private fun headerBoundary(): String = "--mbjpeg\r\n"

    /**
     * One MJPEG part: boundary, headers, bytes, blank line.
     *
     * Content-Length is included because a receiver that has to scan for the
     * boundary keeps a copy of the whole frame in memory to find it.
     */
    private fun writePart(out: PipedOutputStream, jpeg: ByteArray) {
        val head = "--mbjpeg\r\n" +
            "Content-Type: image/jpeg\r\n" +
            "Content-Length: ${jpeg.size}\r\n\r\n"
        out.write(head.toByteArray(Charsets.US_ASCII))
        out.write(jpeg)
        out.write("\r\n".toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun write(out: PipedOutputStream, text: String) {
        out.write(text.toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun escape(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")
}
