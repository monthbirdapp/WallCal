package com.monthbird.app.hub.lan

import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream

/**
 * `GET /stream`: a long-lived connection that says when to redraw.
 *
 * Server-sent events rather than polling, for one measured reason. On the
 * reference panel a cache-hit `/render` took 67 ms to the client while the work
 * inside the handler was 24 ms; the rest was a new TCP connection and the
 * scheduler's wake-up for it. A screen that polled every second paid that
 * repeatedly, and — worse — a poll is either too slow (a visible lag after a
 * tap) or too fast (a request per second per screen forever, on a device that
 * has to stay cool in a wall).
 *
 * A stream changes the unit of cost from "per frame" to "per change". The wall
 * knows exactly when it repaints (`WallSnapshot.publish`), so an idle wall costs
 * one open socket and nothing else, and a change arrives within one packet.
 *
 * Why not push the frame bytes themselves over this stream: a frame is
 * `(scene, width, height, palette, format)` and each screen has its own
 * combination. Pushing pixels would mean rendering and encoding the same month
 * once per panel. The event carries only the scene identity; each client then
 * fetches *its* frame, which the route cache has usually already produced.
 *
 * Wire format is the standard one, because the whole point is that a device
 * needs nothing but an HTTP client:
 *
 * ```
 * event: scene
 * data: 2026-12|1|4|...
 *
 * ```
 *
 * A comment line every 20 s is a keep-alive: a proxy or a phone radio that
 * silently drops an idle connection would otherwise leave a screen frozen with
 * no error anywhere.
 */
class StreamRoutes(private val ctx: LanContext) {

    fun stream(): HandledResponse {
        // A subscriber that joins late still needs one event, or it would sit on
        // a month that has not changed since it connected and show a blank
        // screen until the next tap.
        val initial = ctx.scenes.latest

        val out = PipedOutputStream()
        val input = PipedInputStream(out, 64 * 1024)

        val thread = Thread({
            try {
                val subscriber = ctx.scenes.subscribe()
                try {
                    write(out, "retry: 3000\n\n")
                    if (initial != null) write(out, sceneEvent(initial))

                    var lastWrite = System.currentTimeMillis()
                    while (!subscriber.closed && !Thread.currentThread().isInterrupted) {
                        val scene = subscriber.next(KEEPALIVE_MS)
                        if (scene == Subscriber_CLOSED) break
                        if (scene != null) {
                            write(out, sceneEvent(scene))
                            lastWrite = System.currentTimeMillis()
                        } else if (System.currentTimeMillis() - lastWrite >= KEEPALIVE_MS) {
                            // A comment, not an event: it keeps the socket warm
                            // without telling the client anything changed.
                            write(out, ": keep-alive\n\n")
                            lastWrite = System.currentTimeMillis()
                        }
                    }
                } finally {
                    ctx.scenes.unsubscribe(subscriber)
                }
            } catch (e: Exception) {
                // The client went away. Closing the pipe is what tells the
                // transport to finish; rethrowing would only log noise.
            } finally {
                runCatching { out.close() }
            }
        }, "monthbird-stream").apply { isDaemon = true }
        thread.start()

        return HandledResponse(
            status = 200,
            body = ByteArray(0),
            contentType = "text/event-stream",
            headers = linkedMapOf(
                "Cache-Control" to "no-cache, no-transform",
                // Some proxies buffer a stream until it is large enough to be
                // worth forwarding; to a screen that reads as a dead connection.
                "X-Accel-Buffering" to "no",
                "Connection" to "keep-alive",
            ),
            stream = input,
        )
    }

    private fun sceneEvent(scene: String): String = "event: scene\ndata: $scene\n\n"

    private fun write(out: PipedOutputStream, text: String) {
        out.write(text.toByteArray(Charsets.UTF_8))
        out.flush()
    }

    private companion object {
        /** Keep-alive interval; also the granularity at which a close is seen. */
        const val KEEPALIVE_MS = 20_000L

        /** Must match [SceneBus.Subscriber.CLOSED]. */
        val Subscriber_CLOSED = SceneBus.Subscriber.CLOSED
    }
}
