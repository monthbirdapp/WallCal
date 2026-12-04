package com.monthbird.app.hub.lan

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Tells subscribers when the wall's display state changed.
 *
 * The wall is the only source of these events, and it already knows the moment
 * it repaints: `WallSnapshot.publish` runs on every model change. So this is a
 * fan-out, not a poller — there is no timer, and an idle wall sends nothing.
 *
 * Deliberately *not* a Flow: the hub has to serve this from a thread that blocks
 * on an HTTP connection, and a blocking wait is the honest shape for that. A
 * subscriber gets its own `ArrayBlockingQueue(1)`, which coalesces: if it is
 * away for three changes it learns "something changed" once, which is what it
 * would do with a Flow's `conflate` anyway.
 *
 * Only the *identity* of the change travels (the scene generation string), never
 * the frame. A frame is `(state, size, palette, format)` and each subscriber has
 * its own combination, so pushing pixels to all of them would mean rendering and
 * encoding the same month once per panel. The event says "re-fetch", and each
 * client's own `/render` call picks the bytes it needs.
 */
class SceneBus {

    private val subscribers = CopyOnWriteArrayList<Subscriber>()

    /** One subscriber's queue; closing it is what ends the stream. */
    class Subscriber {
        @Volatile
        var closed = false
            private set

        /** Capacity 1: an event is a nudge, not a log. */
        private val queue = java.util.concurrent.ArrayBlockingQueue<String>(1)

        fun offer(scene: String) {
            // Drop the previous nudge if the subscriber has not consumed it: two
            // pending notifications to redraw once is not useful.
            queue.poll()
            queue.offer(scene)
        }

        /**
         * Waits for the next scene, or returns null after [timeoutMs].
         *
         * A timeout is returned rather than thrown so the caller can emit an
         * SSE comment as a keep-alive: a proxy that drops an idle connection
         * would otherwise make the screen look dead with no error anywhere.
         */
        fun next(timeoutMs: Long): String? = try {
            queue.poll(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        }

        fun close() {
            closed = true
            queue.offer(CLOSED)
        }

        companion object {
            /** Sentinel; never a real scene (those are `|`-joined model keys). */
            const val CLOSED = "\u0000closed"
        }
    }

    fun subscribe(): Subscriber = Subscriber().also { subscribers.add(it) }

    fun unsubscribe(subscriber: Subscriber) {
        subscribers.remove(subscriber)
        subscriber.close()
    }

    /** Latest scene, so a new subscriber starts with something to draw. */
    @Volatile
    var latest: String? = null
        private set

    /** Called by the wall after it publishes a snapshot. Cheap and lock-free. */
    fun publish(scene: String) {
        latest = scene
        for (s in subscribers) s.offer(scene)
    }

    fun closeAll() {
        subscribers.forEach { it.close() }
        subscribers.clear()
    }
}
