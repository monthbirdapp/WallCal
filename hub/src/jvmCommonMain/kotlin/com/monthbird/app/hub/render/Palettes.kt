package com.monthbird.app.hub.render

/**
 * Palettes for the panels that can only show a few discrete colours.
 *
 * `RENDER_PLUGIN.md` §5.1 splits colour e-ink into three physically different
 * kinds, and this file only serves the first: **discrete-pigment** panels, where
 * each colour is a separate ink and a pixel is one of N values with no grey in
 * between. Spectra 6, Spectra 3100, Gallery Palette, plain black-and-white.
 *
 * The other two kinds get **no entry here on purpose**:
 *
 *  - CFA panels (Kaleido, Colorsoft) and true-pigment panels (Gallery 3, ACeP)
 *    are fed ordinary RGB images and their own driver performs the colour work.
 *    Quantising for them would throw away the levels they can actually show.
 *
 * The hex values are quantisation *targets*, not measured panel colours. They
 * come from the de-facto developer reference (TRMNL's published palettes) and
 * real panels are more muted, so a device-specific tweak may follow. Treating
 * them as exact would produce images that look right in a preview and
 * oversaturated on the glass.
 */
object Palettes {

    /** Black and white only: Kindle/Kobo, any mono e-ink. */
    val MONO = intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt())

    /** Spectra 3100: black, white, red, yellow. */
    val BWRY = intArrayOf(
        0xFF000000.toInt(), 0xFFFFFFFF.toInt(),
        0xFFFF0000.toInt(), 0xFFFFFF00.toInt(),
    )

    /** Spectra 3100 Plus: the four above plus orange. */
    val BWRYO = BWRY + 0xFFFFA500.toInt()

    /** Spectra 6: black, white, red, green, blue, yellow. */
    val SPECTRA6 = intArrayOf(
        0xFF000000.toInt(), 0xFFFFFFFF.toInt(),
        0xFFFF0000.toInt(), 0xFF00FF00.toInt(),
        0xFF0000FF.toInt(), 0xFFFFFF00.toInt(),
    )

    /** Gallery Palette: the six plus orange. */
    val GPAL7 = SPECTRA6 + 0xFFFFA500.toInt()

    /**
     * Palette id → colours. Ids match what `/render?palette=` accepts and what
     * the docs list, so a device can be configured from the documentation alone.
     */
    val BY_ID: Map<String, IntArray> = mapOf(
        "mono" to MONO,
        "bwry" to BWRY,
        "bwryo" to BWRYO,
        "spectra6" to SPECTRA6,
        "gpal7" to GPAL7,
    )

    /** Bits per index needed for a palette: 2 colours → 1, 7 colours → 4. */
    fun bitsFor(palette: IntArray): Int = when {
        palette.size <= 2 -> 1
        palette.size <= 4 -> 2
        palette.size <= 16 -> 4
        else -> 8
    }
}
