package io.github.monthbirdapp.monthbird.data

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * OS-style display-size presets.
 *
 * The wall unit's UI scale is expressed the way a desktop OS expresses a
 * resolution: the user picks a logical resolution from a list that is locked
 * to the panel's aspect ratio (a 16:10 screen only offers 16:10 modes), and
 * every dp/sp on screen grows or shrinks together. This is deliberately
 * separate from the font-size setting: resolution moves the whole layout,
 * font size moves only text.
 *
 * Values are *logical pixels* (dp at scale 1.0). `scale` is the density
 * multiplier applied to the whole composition: native logical width divided
 * by the chosen one, so a smaller resolution means larger UI.
 */
data class UiResolution(
    val width: Int,
    val height: Int,
    /** 1.0 = native size; 1.25 = UI enlarged 25% (25% fewer logical pixels). */
    val scale: Float,
) {
    val label: String get() = "$width × $height"
}

object DisplayScale {

    /** A family of standard resolutions sharing one long:short ratio. */
    private data class RatioClass(
        val label: String,
        val ratio: Float,
        /** Landscape long × short, descending. */
        val modes: List<Pair<Int, Int>>,
    )

    private val CLASSES = listOf(
        RatioClass(
            "21:9", 21f / 9f,
            listOf(3440 to 1440, 2560 to 1080, 1920 to 820),
        ),
        RatioClass(
            "16:9", 16f / 9f,
            listOf(
                3840 to 2160, 2560 to 1440, 1920 to 1080, 1600 to 900,
                1366 to 768, 1280 to 720, 1024 to 576, 960 to 540, 854 to 480,
            ),
        ),
        RatioClass(
            "16:10", 16f / 10f,
            listOf(
                2560 to 1600, 1920 to 1200, 1680 to 1050, 1440 to 900,
                1280 to 800, 1152 to 720, 1024 to 640, 960 to 600, 800 to 500,
            ),
        ),
        RatioClass(
            "3:2", 3f / 2f,
            listOf(2160 to 1440, 1800 to 1200, 1500 to 1000, 1440 to 960, 1200 to 800),
        ),
        RatioClass(
            "4:3", 4f / 3f,
            listOf(2048 to 1536, 1600 to 1200, 1400 to 1050, 1200 to 900, 1024 to 768, 800 to 600),
        ),
    )

    /** Aspect families are matched with a tolerance: 1024×600 is a 16:9 panel. */
    private const val RATIO_TOLERANCE = 0.09f

    /**
     * Never offer a mode whose short side is below this. Under ~540dp the
     * single-column wall layout (with the taller agenda split) no longer fits
     * a month grid plus one agenda row. 1024×600 frames still get a couple of
     * larger-UI modes; 800×500 panels are outside the supported class.
     */
    private const val MIN_SHORT_SIDE = 540

    fun ratioLabel(width: Int, height: Int): String? = classify(width, height)?.label

    private fun classify(width: Int, height: Int): RatioClass? {
        if (width <= 0 || height <= 0) return null
        val ratio = maxOf(width, height).toFloat() / minOf(width, height)
        return CLASSES.minByOrNull { abs(it.ratio - ratio) / it.ratio }
            ?.takeIf { abs(it.ratio - ratio) / it.ratio <= RATIO_TOLERANCE }
    }

    /**
     * Modes for the current screen, native first. Sizes keep the screen's
     * orientation and only go *down* from native — upscaling beyond the panel
     * would make text blurry and is not a real display mode.
     */
    fun presets(width: Int, height: Int): List<UiResolution> {
        if (width <= 0 || height <= 0) return emptyList()
        val landscape = width >= height
        val nativeLong = maxOf(width, height)
        val nativeShort = minOf(width, height)
        val native = UiResolution(width, height, 1f)
        val cls = classify(width, height) ?: return listOf(native)
        val smaller = cls.modes
            .filter { it.first < nativeLong && it.second < nativeShort }
            .filter { it.second >= MIN_SHORT_SIDE }
            .map { (long, short) ->
                if (landscape) UiResolution(long, short, nativeLong.toFloat() / long)
                else UiResolution(short, long, nativeShort.toFloat() / short)
            }
            .distinctBy { it.width to it.height }
        return listOf(native) + smaller
    }

    /** Parses a stored scale ("1.25"); anything unusable falls back to native. */
    fun parseScale(raw: String?): Float =
        raw?.toFloatOrNull()?.takeIf { it in 0.5f..4f } ?: 1.0f

    /** "1.0" / "1.25" with at most two decimals, stable across devices. */
    fun formatScale(scale: Float): String {
        val rounded = (scale * 100).roundToInt() / 100f
        val text = String.format(java.util.Locale.US, "%.2f", rounded)
            .trimEnd('0').trimEnd('.')
        return if ('.' in text) text else "$text.0"
    }
}
