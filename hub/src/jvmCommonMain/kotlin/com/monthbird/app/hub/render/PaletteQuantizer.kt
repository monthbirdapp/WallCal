package com.monthbird.app.hub.render

/**
 * Reduces an ARGB image to palette indices by Floyd–Steinberg error diffusion.
 *
 * Why dither at all: a 1-bit panel showing a 24-bit image must map every pixel
 * to black or white. Without error diffusion a soft border, a muted text colour
 * or the gold selection circle becomes a flat block of whatever the nearest
 * palette entry happens to be. With it, the same area becomes a texture whose
 * local average matches the original — which is exactly what the eye integrates
 * at reading distance.
 *
 * Why *we* do it rather than the panel: none of these panels dither in firmware.
 * TRMNL's own guide requires the producer to remap to the panel palette, and
 * E Ink publishes no on-device quantisation step. So a device that receives a
 * plain RGB PNG and quantises it itself produces noise; a device that receives
 * indices does nothing but copy bytes.
 *
 * Deliberately integer arithmetic: this is the same maths on a phone, a NAS and
 * a microcontroller, and float rounding differences between them would show up
 * as different dither patterns on identical input.
 */
object PaletteQuantizer {

    /**
     * Nearest-neighbour lookup in squared RGB distance.
     *
     * Not perceptual (no Lab, no gamma correction). For a handful of ink colours
     * the difference is small, and a perceptual metric would make the output
     * depend on a colour model that has to be ported to every host. Distance in
     * plain RGB is the one rule all hosts can agree on.
     */
    private fun nearest(r: Int, g: Int, b: Int, palette: IntArray): Int {
        var best = 0
        var bestDist = Int.MAX_VALUE
        for (i in palette.indices) {
            val p = palette[i]
            val dr = r - ((p shr 16) and 0xFF)
            val dg = g - ((p shr 8) and 0xFF)
            val db = b - (p and 0xFF)
            val d = dr * dr + dg * dg + db * db
            if (d < bestDist) { bestDist = d; best = i }
        }
        return best
    }

    /**
     * Quantises [argb] (row-major, [width] × [height]) to indices into [palette].
     *
     * @param alphaThreshold pixels with alpha below this are treated as the
     *        palette's background (index of the lightest entry). The grid paints
     *        no background, so transparent pixels are "paper", not "ink": folding
     *        them to black would turn every unpainted cell into a blot.
     * @return one index per pixel, row-major
     */
    fun quantize(
        argb: IntArray,
        width: Int,
        height: Int,
        palette: IntArray,
        alphaThreshold: Int = 128,
    ): ByteArray {
        require(palette.isNotEmpty()) { "empty palette" }
        require(argb.size >= width * height) { "buffer too small for ${width}x$height" }

        val paper = paperIndex(palette)

        // Errors in a working copy so the input is not mutated: the same frame
        // may be quantised for several palettes in one request.
        val r = IntArray(width * height)
        val g = IntArray(width * height)
        val b = IntArray(width * height)
        for (i in 0 until width * height) {
            val px = argb[i]
            if ((px ushr 24) < alphaThreshold) {
                // Transparent: paint the palette's paper colour directly.
                val p = palette[paper]
                r[i] = (p shr 16) and 0xFF
                g[i] = (p shr 8) and 0xFF
                b[i] = p and 0xFF
            } else {
                r[i] = (px shr 16) and 0xFF
                g[i] = (px shr 8) and 0xFF
                b[i] = px and 0xFF
            }
        }

        val out = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = y * width + x
                val cr = r[i].coerceIn(0, 255)
                val cg = g[i].coerceIn(0, 255)
                val cb = b[i].coerceIn(0, 255)

                val idx = nearest(cr, cg, cb, palette)
                out[i] = idx.toByte()

                val p = palette[idx]
                val er = cr - ((p shr 16) and 0xFF)
                val eg = cg - ((p shr 8) and 0xFF)
                val eb = cb - (p and 0xFF)

                // Classic Floyd–Steinberg weights; clamped by coerceIn above on
                // the next visit rather than here, so an error can be carried
                // across a row boundary without a second pass.
                if (x + 1 < width) diffuse(r, g, b, i + 1, er, eg, eb, 7)
                if (y + 1 < height) {
                    if (x > 0) diffuse(r, g, b, i + width - 1, er, eg, eb, 3)
                    diffuse(r, g, b, i + width, er, eg, eb, 5)
                    if (x + 1 < width) diffuse(r, g, b, i + width + 1, er, eg, eb, 1)
                }
            }
        }
        return out
    }

    private fun diffuse(
        r: IntArray, g: IntArray, b: IntArray,
        at: Int, er: Int, eg: Int, eb: Int, weight: Int,
    ) {
        r[at] += er * weight / 16
        g[at] += eg * weight / 16
        b[at] += eb * weight / 16
    }

    /** Index of the lightest entry: the palette's stand-in for paper. */
    private fun paperIndex(palette: IntArray): Int {
        var best = 0
        var bestLuma = -1
        for (i in palette.indices) {
            val p = palette[i]
            val luma = ((p shr 16) and 0xFF) * 299 +
                ((p shr 8) and 0xFF) * 587 +
                (p and 0xFF) * 114
            if (luma > bestLuma) { bestLuma = luma; best = i }
        }
        return best
    }
}
