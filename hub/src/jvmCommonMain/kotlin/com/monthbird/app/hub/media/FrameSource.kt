package com.monthbird.app.hub.media

/**
 * Frames of a playing clip, for a screen that cannot decode H.264.
 *
 * This is the third tier of the display capability table, and the reason the
 * hub needs a port rather than a media player of its own:
 *
 * | device | how it shows a video |
 * |---|---|
 * | H.264 hardware decoder | plays the file itself, no network |
 * | JPEG decoder only | **this port**: frames streamed as JPEG |
 * | neither (e-ink, 512 KB MCU) | still frames on a long interval |
 *
 * What the port deliberately does not say is *how* frames are produced. On the
 * wall app the source is `MediaCodec` decoding on the same panel that is drawing
 * the calendar; a future JVM host could use a software decoder or a pre-extracted
 * frame cache. The route above it only knows "give me the next frame's JPEG".
 *
 * Measured on the 1 GB reference panel before this existed:
 *
 *  - producing a 800x480 frame costs 19 ms (p95) — 30 fps needs 33.3 ms
 *  - the frame is 25.6 KB — 6.0 Mbit/s at 30 fps against a 43 Mbit/s link
 *  - a receiver decodes and draws it in 14 ms (p95)
 *
 * Those numbers are the reason the design is JPEG rather than raw pixels: raw
 * RGB565 at that size is 750 KB per frame, which is 180 Mbit/s and cannot be
 * sent at all, while an un-dithered 1-bit palette frame is tiny but only shows
 * silhouettes. JPEG is the only point that fits both budgets.
 */
interface FrameSource {

    /** One clip's frames. Closing it must release the decoder, not leak it. */
    interface Stream : AutoCloseable {
        /**
         * The next JPEG frame, or null at end of clip.
         *
         * Null means the clip ended. A source that is merely slow must keep
         * waiting internally instead of returning null, because the caller
         * cannot tell the two apart and ending early shows a black screen.
         */
        fun nextJpeg(): ByteArray?

        /** Pixel size of the frames, for the receiver to size its surface. */
        val width: Int
        val height: Int

        /** Frames per second the receiver should expect, for its own pacing. */
        val frameRate: Int
    }

    /**
     * Opens the clip at [path], or null when this host cannot decode it.
     *
     * Null is a normal answer, the same way a null [com.monthbird.app.hub.render.FrameRenderer]
     * is: a headless JVM host has no `MediaCodec`, and `/media/stream` must then
     * say "this hub cannot send video" rather than accept a request and stall.
     */
    fun open(path: String): Stream?

    /**
     * The clips this host would play in a screensaver, in order.
     *
     * The receiver asks the hub what is on rather than being told by a phone,
     * because the hub is the only server: a display that started showing a clip
     * the hub does not have would be showing a file nobody can change.
     */
    fun clips(): List<String>
}
