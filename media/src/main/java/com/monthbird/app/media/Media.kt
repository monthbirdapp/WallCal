package com.monthbird.app.media

/**
 * What the media module can be asked to do, and what it refuses to do.
 *
 * The wall is not a media player. It is a calendar that some households also
 * want to leave a video photo frame running on. That difference decides the
 * whole API: nothing here plays on demand, nothing seeks, nothing has a
 * transport bar. There is one question — "what should be on screen during the
 * screensaver?" — and the module answers it or says why it cannot.
 *
 * The two halves that are pure live in this file so they can be tested on a JVM
 * without a codec: [Playlist] decides what plays next, [Admission] decides
 * whether a file is worth trying at all.
 */
object Media {

    /** A file the screensaver may show, in the order the user arranged it. */
    data class Clip(val path: String, val kind: Kind, val byteSize: Long) {
        enum class Kind { IMAGE, VIDEO, UNKNOWN }
    }

    /**
     * The next clip to show.
     *
     * Same contract as the photo screensaver's: the next item, never the one
     * already showing, wrapping at the end — and when [shuffle] is on, a random
     * choice that still cannot repeat the current clip. A single clip is
     * returned over and over rather than blanking, because a one-video house is
     * a normal house and an empty screen every other interval would look broken.
     *
     * Pure, and separated from the player, because "which comes next" is the
     * part that goes wrong when a person adds or deletes a file mid-slideshow.
     */
    fun next(clips: List<Clip>, currentIndex: Int, shuffle: Boolean, random: () -> Int): Int {
        if (clips.isEmpty()) return -1
        if (clips.size == 1) return 0
        if (!shuffle) return (currentIndex + 1).mod(clips.size)
        // 1..size-1 is the set of "not the current one", so the shuffle can
        // never repeat the frame that is already on screen.
        val offset = 1 + random().mod(clips.size - 1)
        return (currentIndex + offset).mod(clips.size)
    }

    /**
     * Whether a file is allowed to reach the player.
     *
     * Two separate answers, because they fail for opposite reasons:
     *
     *  - **Kind is decided by extension, not by sniffing.** Reading the header
     *    of every file on a schedule is I/O the wall cannot spare, and a file
     *    named `.mp4` that is really something else fails at the decoder with a
     *    message the user can act on ("this video will not play") rather than
     *    being silently skipped.
     *  - **Size is a guard, not a filter of taste.** A 2 GB file on a 1 GB panel
     *    is a guaranteed out-of-memory, so it is refused before the decoder
     *    allocates anything.
     */
    object Admission {

        /** Largest single clip the wall will try to decode. */
        const val MAX_CLIP_BYTES = 512L * 1024 * 1024

        private val VIDEO = setOf("mp4", "m4v", "webm", "mkv", "3gp")
        private val IMAGE = setOf("jpg", "jpeg", "png", "webp", "gif")

        fun kindOf(path: String): Clip.Kind {
            val ext = path.substringAfterLast('.', "").lowercase()
            return when (ext) {
                in VIDEO -> Clip.Kind.VIDEO
                in IMAGE -> Clip.Kind.IMAGE
                else -> Clip.Kind.UNKNOWN
            }
        }

        /**
         * Why [clip] may not play, or null when it may.
         *
         * A reason rather than a boolean: the settings page shows it next to the
         * file, and "that video is too large" is the only thing that stops a
         * person from adding the same file again.
         */
        fun reject(clip: Clip, hasVideoDecoder: Boolean): Reason? = when {
            clip.kind == Clip.Kind.UNKNOWN -> Reason.UNSUPPORTED_TYPE
            clip.kind == Clip.Kind.VIDEO && !hasVideoDecoder -> Reason.NO_DECODER
            clip.byteSize > MAX_CLIP_BYTES -> Reason.TOO_LARGE
            clip.byteSize <= 0L -> Reason.EMPTY
            else -> null
        }

        enum class Reason { UNSUPPORTED_TYPE, NO_DECODER, TOO_LARGE, EMPTY }
    }
}
