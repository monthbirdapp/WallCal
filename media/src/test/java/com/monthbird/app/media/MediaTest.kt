package com.monthbird.app.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The two decisions that do not need a codec: what plays next, and what is
 * refused before the decoder is asked.
 */
class MediaTest {

    private fun clip(name: String, size: Long = 1024, kind: Media.Clip.Kind? = null) =
        Media.Clip(path = name, kind = kind ?: Media.Admission.kindOf(name), byteSize = size)

    // ---- ordering ----------------------------------------------------------

    @Test
    fun `sequential playback advances and wraps`() {
        val n = 3
        assertEquals(1, Media.next(List(n) { clip("a$it.mp4") }, 0, false) { 0 })
        assertEquals(2, Media.next(List(n) { clip("a$it.mp4") }, 1, false) { 0 })
        assertEquals(0, Media.next(List(n) { clip("a$it.mp4") }, 2, false) { 0 })
    }

    @Test
    fun `a single clip repeats rather than blanking`() {
        // One video is a normal house. Returning -1 would show nothing every
        // other interval, which reads as a broken screensaver.
        assertEquals(0, Media.next(listOf(clip("only.mp4")), 0, false) { 0 })
        assertEquals(0, Media.next(listOf(clip("only.mp4")), 0, true) { 5 })
    }

    @Test
    fun `an empty playlist has no next clip`() {
        assertEquals(-1, Media.next(emptyList(), 0, false) { 0 })
    }

    @Test
    fun `shuffle never repeats the clip already showing`() {
        val clips = List(5) { clip("c$it.mp4") }
        // Every possible random draw, from every starting point: none may land
        // on the current index. This is the property a naive `random % size` has
        // and loses, and the symptom is the same frame for two intervals.
        for (current in clips.indices) {
            for (r in 0 until 100) {
                val next = Media.next(clips, current, shuffle = true) { r }
                assertNotEquals("shuffle picked the current clip at $current with r=$r", current, next)
            }
        }
    }

    // ---- admission ---------------------------------------------------------

    @Test
    fun `kind is read from the extension case-insensitively`() {
        assertEquals(Media.Clip.Kind.VIDEO, Media.Admission.kindOf("holiday.MP4"))
        assertEquals(Media.Clip.Kind.VIDEO, Media.Admission.kindOf("a.webm"))
        assertEquals(Media.Clip.Kind.IMAGE, Media.Admission.kindOf("b.JPEG"))
        assertEquals(Media.Clip.Kind.IMAGE, Media.Admission.kindOf("c.png"))
        assertEquals(Media.Clip.Kind.UNKNOWN, Media.Admission.kindOf("notes.txt"))
        assertEquals(Media.Clip.Kind.UNKNOWN, Media.Admission.kindOf("no-extension"))
    }

    @Test
    fun `a video without a decoder is refused for that reason`() {
        val reason = Media.Admission.reject(clip("a.mp4"), hasVideoDecoder = false)
        assertEquals(Media.Admission.Reason.NO_DECODER, reason)
    }

    @Test
    fun `an image never needs a video decoder`() {
        assertNull(Media.Admission.reject(clip("a.jpg"), hasVideoDecoder = false))
    }

    @Test
    fun `an oversized clip is refused before the decoder allocates`() {
        val reason = Media.Admission.reject(
            clip("huge.mp4", size = Media.Admission.MAX_CLIP_BYTES + 1),
            hasVideoDecoder = true,
        )
        assertEquals(Media.Admission.Reason.TOO_LARGE, reason)
    }

    @Test
    fun `a zero byte file is refused`() {
        assertEquals(
            Media.Admission.Reason.EMPTY,
            Media.Admission.reject(clip("empty.mp4", size = 0), hasVideoDecoder = true),
        )
    }

    @Test
    fun `an unknown type is refused rather than handed to the decoder`() {
        assertEquals(
            Media.Admission.Reason.UNSUPPORTED_TYPE,
            Media.Admission.reject(clip("song.flac"), hasVideoDecoder = true),
        )
    }

    @Test
    fun `the type is checked before the decoder, so the reason is the real one`() {
        // A .flac on a device with no decoder is unsupported, not "needs a
        // decoder": telling the user to get a better panel would be wrong.
        assertEquals(
            Media.Admission.Reason.UNSUPPORTED_TYPE,
            Media.Admission.reject(clip("song.flac"), hasVideoDecoder = false),
        )
    }
}
