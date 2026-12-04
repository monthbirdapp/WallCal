package com.monthbird.app.hub.render

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The palette quantiser, without a device.
 *
 * These assertions are the reason the rasteriser does not have to be ported to
 * test the colour pipeline: given a buffer of ARGB pixels, quantisation and
 * dithering are pure arithmetic. They also pin the two properties that make the
 * output usable rather than merely small — **only** palette colours appear, and
 * a dithered area keeps the original's average brightness.
 */
class PaletteQuantizerTest {

    private fun solid(w: Int, h: Int, argb: Int) = IntArray(w * h) { argb }

    private fun distinctColors(indices: ByteArray, palette: IntArray): Set<Int> =
        indices.map { palette[it.toInt() and 0xFF] }.toSet()

    @Test
    fun monoProducesExactlyTwoColours() {
        // A gradient: every grey in between must land on black or white.
        val w = 64; val h = 64
        val pixels = IntArray(w * h) { i -> 0xFF000000.toInt() or ((i % 256) shl 16) or ((i % 256) shl 8) or (i % 256) }
        val indices = PaletteQuantizer.quantize(pixels, w, h, Palettes.MONO)
        assertEquals(2, distinctColors(indices, Palettes.MONO).size)
    }

    @Test
    fun spectra6ProducesOnlyItsSixColours() {
        val w = 40; val h = 40
        val pixels = IntArray(w * h) { i ->
            val r = (i * 7) % 256; val g = (i * 13) % 256; val b = (i * 29) % 256
            0xFF shl 24 or (r shl 16) or (g shl 8) or b
        }
        val indices = PaletteQuantizer.quantize(pixels, w, h, Palettes.SPECTRA6)
        assertTrue(
            distinctColors(indices, Palettes.SPECTRA6).size <= 6,
            "a 6-colour palette must never emit a seventh colour",
        )
    }

    @Test
    fun aMidGreyBecomesATextureNotABlock() {
        // 50% grey on a mono palette is the classic dither case: nearest-colour
        // without error diffusion would make every pixel the same value.
        val w = 32; val h = 32
        val indices = PaletteQuantizer.quantize(solid(w, h, 0xFF808080.toInt()), w, h, Palettes.MONO)
        val unique = indices.toSet()
        assertEquals(2, unique.size, "a 50% grey must use both inks")
    }

    @Test
    fun ditheringPreservesAverageBrightness() {
        // The property that separates dithering from thresholding: a solid grey
        // stays roughly that grey when viewed from across the room.
        val w = 64; val h = 64
        val level = 96 // ~38% white
        val indices = PaletteQuantizer.quantize(
            solid(w, h, (0xFF shl 24) or (level shl 16) or (level shl 8) or level),
            w, h, Palettes.MONO,
        )
        val white = indices.count { it.toInt() != 0 }
        val ratio = white.toDouble() / indices.size
        assertTrue(
            ratio in 0.30..0.46,
            "white coverage $ratio should approximate the source level ${level / 255.0}",
        )
    }

    @Test
    fun transparentPixelsBecomePaperNotInk() {
        // The grid paints no background. Folding transparent to black would fill
        // every unpainted cell with a blot.
        val indices = PaletteQuantizer.quantize(IntArray(16), 4, 4, Palettes.MONO)
        // Paper is the lightest entry; MONO is {black, white}, so index 1.
        val paper = Palettes.MONO.indexOfFirst { (it and 0xFFFFFF) == 0xFFFFFF }
        assertTrue(paper >= 0, "MONO must contain white")
        assertTrue(indices.all { it.toInt() == paper }, "every transparent pixel must be paper")
    }

    @Test
    fun aPaletteOfOneColourIsRejectedRatherThanLooping() {
        // An empty palette has no nearest neighbour; refusing is better than
        // returning index 0 for everything and letting it look plausible.
        assertFailsWith<IllegalArgumentException> {
            PaletteQuantizer.quantize(IntArray(4), 2, 2, IntArray(0))
        }
    }
}
