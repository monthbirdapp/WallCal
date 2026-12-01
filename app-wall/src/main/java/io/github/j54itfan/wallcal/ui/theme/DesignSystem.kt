package io.github.monthbirdapp.wallcal.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Design tokens — the only place raw colors/sizes live. A skin is one
 * [SkinSpec]; changing the product design or adding a skin means editing
 * data here, never touching screens or renderers. Both the Compose
 * colorScheme and the classic-View grid palette derive from the same spec,
 * so a skin swap propagates to every renderer at once.
 */

/** Spacing / shape tokens (dp). Screens take values from here, not literals. */
object Spacing {
    val xs: Dp = 4.dp
    val s: Dp = 8.dp
    val m: Dp = 12.dp
    val l: Dp = 16.dp
    val xl: Dp = 24.dp
    val xxl: Dp = 28.dp
    val chipRadius: Dp = 16.dp
    val cardRadius: Dp = 12.dp
}

/**
 * Type-scale tokens (sp, at scale 1.0). Screens take values from here, not
 * literals; the user font-size setting multiplies them (see [LocalFontScale]).
 */
object AppType {
    /** Screensaver wall clock. */
    const val CLOCK: Float = 64f
    /** Screensaver date / weather line. */
    const val DISPLAY: Float = 20f
    /** Day-of-week / month header scale. */
    const val HEAD: Float = 18f
    /** Event chip / agenda text. */
    const val BODY: Float = 15f
    /** Secondary hints. */
    const val SMALL: Float = 13f
    /** Message-board timestamp. */
    const val TINY: Float = 12f

    /** User-selectable multipliers applied on top of [AppType] and M3 typography. */
    val SCALES = listOf(0.85f, 1.0f, 1.15f, 1.3f)

    fun normalize(raw: String?): Float =
        SCALES.firstOrNull { it.toString() == raw } ?: 1.0f
}

/**
 * One skin's resolution for one lightness. Semantic roles only — raw colors
 * are not used outside this file.
 */
data class PaletteSpec(
    val background: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val surfaceContainer: Color,
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val secondaryContainer: Color,
    val onSurface: Color,
    val onSurfaceVariant: Color,
    val outline: Color,
    val error: Color,
    /** Grid: selected-day fill, today fill, text on fills, base day text. */
    val gridSelected: Color,
    val gridToday: Color,
    val gridOnFill: Color,
    val gridText: Color,
    /** Feed dot colors, index-stable across skins. */
    val feedDots: List<Color>,
)

data class SkinSpec(
    val id: String,
    val label: String,
    val light: PaletteSpec,
    val dark: PaletteSpec,
)

enum class Skin(val spec: SkinSpec) {
    CLASSIC(Skins.classic),
    MONO(Skins.mono);

    companion object {
        fun from(raw: String?): Skin = entries.firstOrNull { it.name.equals(raw, true) } ?: CLASSIC
    }
}

private object Skins {

    // Index-stable across skins: feed dots keep their identity on re-skin.
    private val feedDots = listOf(
        Color(0xFF9A5B2B), Color(0xFF2B6C9A), Color(0xFF4C9A2B),
        Color(0xFF8A2B9A), Color(0xFF9A2B45), Color(0xFF2B9A8A),
    )

    val classic = SkinSpec(
        id = "classic",
        label = "Classic",
        light = PaletteSpec(
            background = Color(0xFFFEF7FF),
            surface = Color(0xFFFEF7FF),
            surfaceVariant = Color(0xFFE7E0EC),
            surfaceContainer = Color(0xFFF3EDF7),
            primary = Color(0xFF6750A4),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFE8DEFF),
            secondaryContainer = Color(0xFFE7F2EC),
            onSurface = Color(0xFF1C1B1F),
            onSurfaceVariant = Color(0xFF49454F),
            outline = Color(0xFF79747E),
            error = Color(0xFFB3261E),
            gridSelected = Color(0xFFE8DEFF),
            gridToday = Color(0xFFE7F2EC),
            gridOnFill = Color(0xFF1C1B1F),
            gridText = Color(0xFF1C1B1F),
            feedDots = feedDots,
        ),
        dark = PaletteSpec(
            background = Color(0xFF141218),
            surface = Color(0xFF141218),
            surfaceVariant = Color(0xFF49454F),
            surfaceContainer = Color(0xFF211F26),
            primary = Color(0xFFD0BCFF),
            onPrimary = Color(0xFF381E72),
            primaryContainer = Color(0xFF4F378B),
            secondaryContainer = Color(0xFF3A4A42),
            onSurface = Color(0xFFE6E0E9),
            onSurfaceVariant = Color(0xFFCAC4D0),
            outline = Color(0xFF938F99),
            error = Color(0xFFF2B8B5),
            gridSelected = Color(0xFF4F378B),
            gridToday = Color(0xFF3A4A42),
            gridOnFill = Color(0xFFE6E0E9),
            gridText = Color(0xFFE6E0E9),
            feedDots = feedDots,
        ),
    )

    // Wall-clock skin: warm paper / near-black slab, single amber accent —
    // optimized for across-the-room legibility on a wall panel.
    val mono = SkinSpec(
        id = "mono",
        label = "Mono",
        light = PaletteSpec(
            background = Color(0xFFFAF6EF),
            surface = Color(0xFFFAF6EF),
            surfaceVariant = Color(0xFFEDE5D5),
            surfaceContainer = Color(0xFFF2ECDF),
            primary = Color(0xFFB4600A),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFF6DCC2),
            secondaryContainer = Color(0xFFE3E9DB),
            onSurface = Color(0xFF1F1B13),
            onSurfaceVariant = Color(0xFF5C5546),
            outline = Color(0xFF8C8472),
            error = Color(0xFFA33B2E),
            gridSelected = Color(0xFFF6DCC2),
            gridToday = Color(0xFFE3E9DB),
            gridOnFill = Color(0xFF1F1B13),
            gridText = Color(0xFF1F1B13),
            feedDots = feedDots,
        ),
        dark = PaletteSpec(
            background = Color(0xFF121212),
            surface = Color(0xFF121212),
            surfaceVariant = Color(0xFF2A2A28),
            surfaceContainer = Color(0xFF1C1C1A),
            primary = Color(0xFFF2B15A),
            onPrimary = Color(0xFF3A2504),
            primaryContainer = Color(0xFF5A3D12),
            secondaryContainer = Color(0xFF2E3529),
            onSurface = Color(0xFFEDE8DD),
            onSurfaceVariant = Color(0xFFB9B2A2),
            outline = Color(0xFF7C766A),
            error = Color(0xFFEF9A8D),
            gridSelected = Color(0xFF5A3D12),
            gridToday = Color(0xFF2E3529),
            gridOnFill = Color(0xFFEDE8DD),
            gridText = Color(0xFFEDE8DD),
            feedDots = feedDots,
        ),
    )
}

/** Compose color scheme derived from a palette — no color literals beyond this file. */
fun colorSchemeOf(p: PaletteSpec, dark: Boolean): ColorScheme {
    val builder = if (dark) darkColorScheme() else lightColorScheme()
    return builder.copy(
        background = p.background,
        surface = p.surface,
        surfaceVariant = p.surfaceVariant,
        surfaceContainer = p.surfaceContainer,
        surfaceContainerHigh = p.surfaceContainer,
        primary = p.primary,
        onPrimary = p.onPrimary,
        primaryContainer = p.primaryContainer,
        onPrimaryContainer = p.onSurface,
        secondaryContainer = p.secondaryContainer,
        onSecondaryContainer = p.onSurface,
        onSurface = p.onSurface,
        onSurfaceVariant = p.onSurfaceVariant,
        outline = p.outline,
        error = p.error,
    )
}

/** The same palette, flattened for the classic-View grid renderer. */
data class GridPalette(
    val selectedBg: Int,
    val todayBg: Int,
    val onFill: Int,
    val text: Int,
    val dots: List<Int>,
)

fun gridPaletteOf(p: PaletteSpec): GridPalette = GridPalette(
    selectedBg = p.gridSelected.toArgb(),
    todayBg = p.gridToday.toArgb(),
    onFill = p.gridOnFill.toArgb(),
    text = p.gridText.toArgb(),
    dots = p.feedDots.map { it.toArgb() },
)
