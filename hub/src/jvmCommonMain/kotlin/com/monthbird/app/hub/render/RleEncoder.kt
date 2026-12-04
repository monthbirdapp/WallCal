package com.monthbird.app.hub.render

/**
 * Encodes palette indices as the row-run stream a microcontroller can decode.
 *
 * Not an image format — a byte layout with a two-line decoder. A 512 KB ESP32
 * cannot hold a PNG decoder's zlib (~30–60 KB of flash) for a stream it reads
 * once, but it can loop:
 *
 * ```c
 * while (out < end) { run = *p++; idx = *p++; memset(dst, idx, run); dst += run; }
 * ```
 *
 * Layout (`RENDER_PLUGIN.md` §5):
 *
 * ```
 * "MBR1"                        4 bytes, magic
 * width:u16  height:u16         4 bytes, little-endian
 * bpp:u8  palette_len:u8        2 bytes, bits per index, entries in the palette
 * palette_len × RGB888          3 bytes per colour
 * rows: repeat (run:u8, idx:u8) run may not span a row boundary
 * ```
 *
 * Three decisions worth stating:
 *
 *  - **Runs never cross a row.** Allowing them to would save a byte on a fully
 *    blank page and cost the decoder a row-edge special case forever.
 *  - **`bpp` is in the header, not implied by the palette.** A decoder reads one
 *    number instead of inferring a width from a colour count, and a future
 *    palette can change without a new format.
 *  - **`palette_len` is in the header.** Without it the decoder cannot find
 *    where the pixel data starts.
 *
 * The worst case — a checkerboard — expands to 2 bytes per pixel. That is still
 * below a 1-bit BMP for any realistic calendar (large blank areas dominate), and
 * it is bounded, which matters more than the average.
 */
object RleEncoder {

    val MAGIC = byteArrayOf('M'.code.toByte(), 'B'.code.toByte(), 'R'.code.toByte(), '1'.code.toByte())

    /** 255 is the largest run a u8 length can express. */
    private const val MAX_RUN = 255

    /**
     * @param indices one palette index per pixel, row-major
     * @param palette the colours those indices refer to
     */
    fun encode(indices: ByteArray, width: Int, height: Int, palette: IntArray): ByteArray {
        require(width in 1..65535 && height in 1..65535) {
            "RLE header carries u16 dimensions; got ${width}x$height"
        }
        require(indices.size >= width * height) { "index buffer too small" }
        require(palette.size <= 255) { "palette_len is a u8" }

        val bpp = Palettes.bitsFor(palette)
        val out = java.io.ByteArrayOutputStream(
            // Header + palette, plus a plausible body estimate. A calendar is
            // mostly blank, so runs are long; over-estimating slightly is
            // cheaper than repeated growth.
            10 + palette.size * 3 + (width * height)
        )
        out.write(MAGIC)
        writeLe16(out, width)
        writeLe16(out, height)
        out.write(bpp)
        out.write(palette.size)
        for (c in palette) {
            out.write((c shr 16) and 0xFF)
            out.write((c shr 8) and 0xFF)
            out.write(c and 0xFF)
        }

        for (y in 0 until height) {
            val rowStart = y * width
            var x = 0
            while (x < width) {
                val idx = indices[rowStart + x]
                var run = 1
                // Stop at the row edge and at the u8 ceiling; either would
                // otherwise produce a run the decoder cannot express.
                while (x + run < width && run < MAX_RUN &&
                    indices[rowStart + x + run] == idx
                ) run++
                out.write(run)
                out.write(idx.toInt() and 0xFF)
                x += run
            }
        }
        return out.toByteArray()
    }

    private fun writeLe16(out: java.io.ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value shr 8) and 0xFF)
    }
}
