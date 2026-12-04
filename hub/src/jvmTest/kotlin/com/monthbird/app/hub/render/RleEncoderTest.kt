package com.monthbird.app.hub.render

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The RLE stream, as a decoder would read it.
 *
 * This test *is* the format specification in executable form. A C firmware and
 * a Kotlin host cannot share code, so the only thing that keeps them agreeing is
 * a written layout plus an assertion on every header field — which is what the
 * `decode` helper below does, written from the doc comment rather than from the
 * encoder.
 */
class RleEncoderTest {

    /**
     * Minimal decoder, implemented from the spec in `RleEncoder`'s KDoc.
     *
     * Deliberately independent of the encoder: it reads the header, then walks
     * runs until it has filled the frame. If the two ever drift, this fails.
     */
    private data class Decoded(
        val width: Int,
        val height: Int,
        val bpp: Int,
        val palette: IntArray,
        val indices: ByteArray,
    )

    private fun decode(bytes: ByteArray): Decoded {
        var p = 0
        assertContentEquals(RleEncoder.MAGIC, bytes.copyOfRange(0, 4), "magic")
        p = 4
        fun u16(): Int {
            val v = (bytes[p].toInt() and 0xFF) or ((bytes[p + 1].toInt() and 0xFF) shl 8)
            p += 2
            return v
        }
        val w = u16()
        val h = u16()
        val bpp = bytes[p++].toInt() and 0xFF
        val paletteLen = bytes[p++].toInt() and 0xFF
        val palette = IntArray(paletteLen) {
            val r = bytes[p++].toInt() and 0xFF
            val g = bytes[p++].toInt() and 0xFF
            val b = bytes[p++].toInt() and 0xFF
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        val out = ByteArray(w * h)
        var row = 0
        var col = 0
        while (p < bytes.size) {
            val run = bytes[p++].toInt() and 0xFF
            val idx = bytes[p++]
            assertTrue(run > 0, "a zero-length run would hang a decoder")
            assertTrue(
                col + run <= w,
                "a run must not cross a row boundary (row $row: $col + $run > $w)",
            )
            for (i in 0 until run) out[row * w + col + i] = idx
            col += run
            if (col == w) { col = 0; row++ }
        }
        assertEquals(h, row, "the stream must cover exactly $h rows")
        return Decoded(w, h, bpp, palette, out)
    }

    private fun solid(w: Int, h: Int, idx: Byte) = ByteArray(w * h) { idx }

    @Test
    fun aBlankFrameIsTwoBytesPerRow() {
        val w = 100; val h = 30
        val bytes = RleEncoder.encode(solid(w, h, 1), w, h, Palettes.MONO)
        val headerBytes = 4 + 4 + 2 + Palettes.MONO.size * 3
        assertEquals(
            headerBytes + h * 2, bytes.size,
            "a fully blank row is one (len, index) pair",
        )
        val decoded = decode(bytes)
        assertTrue(decoded.indices.all { it.toInt() == 1 })
    }

    @Test
    fun headerCarriesDimensionsPaletteAndDepth() {
        val w = 800; val h = 480
        val bytes = RleEncoder.encode(solid(w, h, 0), w, h, Palettes.SPECTRA6)
        val decoded = decode(bytes)
        assertEquals(w, decoded.width)
        assertEquals(h, decoded.height)
        assertEquals(4, decoded.bpp, "a six-entry palette needs four bits per index")
        assertContentEquals(Palettes.SPECTRA6, decoded.palette)
    }

    @Test
    fun runsNeverCrossARowBoundary() {
        // A uniform image is the case where a naive encoder would emit one run
        // for the whole frame; the decoder above rejects exactly that.
        val w = 7; val h = 5
        val bytes = RleEncoder.encode(solid(w, h, 0), w, h, Palettes.MONO)
        val decoded = decode(bytes)
        assertEquals(w * h, decoded.indices.size)
    }

    @Test
    fun aLongUniformRowIsSplitAtTheU8Ceiling() {
        // 1000 identical pixels exceed a single 255-byte run.
        val w = 1000; val h = 1
        val bytes = RleEncoder.encode(solid(w, h, 1), w, h, Palettes.MONO)
        val decoded = decode(bytes)
        assertEquals(w, decoded.indices.size)
        assertTrue(decoded.indices.all { it.toInt() == 1 })

        // Four runs of 255, 255, 255, 235.
        val bodyStart = 4 + 4 + 2 + Palettes.MONO.size * 3
        assertEquals(4 * 2, bytes.size - bodyStart)
    }

    @Test
    fun alternatingPixelsRoundTrip() {
        // Worst case for compressing: one run per pixel.
        val w = 16; val h = 4
        val indices = ByteArray(w * h) { if (it % 2 == 0) 0 else 1 }
        val decoded = decode(RleEncoder.encode(indices, w, h, Palettes.MONO))
        assertContentEquals(indices, decoded.indices)
    }

    @Test
    fun aRealisticCalendarCompressesWellBelowRaw() {
        // Mostly blank, a few text rows: the shape of an actual month grid. If
        // this ratio collapses, the format has stopped being useful for a 512 KB
        // device regardless of how correct the bytes are.
        val w = 800; val h = 480
        val indices = ByteArray(w * h) { 1 } // paper
        // ~40 short text runs per row group.
        for (y in 100 until 460 step 40) {
            for (x in 60 until 700 step 90) {
                for (k in 0 until 30) {
                    val at = y * w + x + k
                    if (at < indices.size) indices[at] = 0
                }
            }
        }
        val bytes = RleEncoder.encode(indices, w, h, Palettes.MONO)
        assertTrue(
            bytes.size < w * h / 2,
            "calendar-like content should be far smaller than one byte per pixel, got ${bytes.size}",
        )
        assertContentEquals(indices, decode(bytes).indices)
    }

    @Test
    fun oversizedDimensionsAreRejectedNotTruncated() {
        // The header stores u16; a bigger frame would silently wrap.
        assertFailsWith<IllegalArgumentException> {
            RleEncoder.encode(ByteArray(10), 70000, 1, Palettes.MONO)
        }
    }

    @Test
    fun bitsPerIndexFollowsThePaletteSize() {
        assertEquals(1, Palettes.bitsFor(Palettes.MONO))
        assertEquals(2, Palettes.bitsFor(Palettes.BWRY))
        assertEquals(4, Palettes.bitsFor(Palettes.SPECTRA6))
        assertEquals(4, Palettes.bitsFor(Palettes.GPAL7))
    }
}
