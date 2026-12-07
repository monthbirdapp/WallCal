package com.monthbird.app.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.monthbird.app.skin.clay.ClayTokens
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * Design tokens — the only place raw colors/sizes live. A skin is one
 * [SkinSpec]; changing the product design or adding a skin means editing
 * data here, never touching screens or renderers. Both the Compose
 * colorScheme and the classic-View grid palette derive from the same spec,
 * so a skin swap propagates to every renderer at once.
 */

/**
 * The brand ground: the launcher badge and the cold-start splash are the same
 * colour (COLD_START §3.3). A named constant rather than a literal at the call
 * sites, because this file is the only home of raw colours.
 */
val BrandCoral = Color(0xFFFF8A4C)

/**
 * PHOTO_SCREENSAVER §3 (v1.0): the radial vignette behind the clock block —
 * near-black with a cold cast, 34% at centre fading to 0 at the gradient
 * edge. The ALPHA is applied at the call site; the token owns the hue.
 */
val ScreensaverVignette = Color(0xFF08080C)

/**
 * WEATHER_PAGE §7.1 (v1.1, 设计定稿 2026-12-07 = DESIGN_REQUESTS #14):
 * `DesignKit/tokens/weather.json` is the source of truth. Cold/warm/rain/
 * thunder express PHYSICAL FACTS, so they are fixed across skins (never in
 * the skins json — a skin-following warm end turns brown under mono and reads
 * as dust). Only the two SURFACES — barTrack, iconCloud — follow the skin,
 * derived from `outline` (track = outline; cloud = outline mixed with
 * white, 35% light / 12% dark). The json's values for those two are just
 * the clay-skin snapshot; the derivation below reproduces them there.
 */
data class WeatherColors(
    /** Hourly precipitation-percentage text. */
    val precipText: Color,
    /** 7-day range bar gradient, cold → warm (week-relative scale). Linear
     * RGB interpolation only — no third colour in the middle (§7.1). */
    val barCold: Color,
    val barWarm: Color,
    /** Range bar track behind the gradient segment. */
    val barTrack: Color,
    /** Geometric Canvas icons (§6 — never glyphs). */
    val iconCloud: Color,
    val iconRain: Color,
    val iconThunder: Color,
)

/** tokens/weather.json — fixed physical hues, light and dark. */
private val WEATHER_LIGHT = WeatherColors(
    precipText = Color(0xFF6EA0D7),
    barCold = Color(0xFF7FB2E5),
    barWarm = Color(0xFFFF9E6B),
    barTrack = Color(0xFFEEE8E0),
    iconCloud = Color(0xFFDEE4EC),
    iconRain = Color(0xFF5A96DC),
    iconThunder = Color(0xFFF2B33D),
)

private val WEATHER_DARK = WeatherColors(
    precipText = Color(0xFF8FBEE8),
    barCold = Color(0xFF9BC4EF),
    barWarm = Color(0xFFFFAE7E),
    barTrack = Color(0xFF3A342E),
    iconCloud = Color(0xFF4A4540),
    iconRain = Color(0xFF7AB2E8),
    iconThunder = Color(0xFFF5C05A),
)

/**
 * The weather palette for the current theme. The two surface colours are
 * DERIVED from the active skin's outline (§7.1) rather than copied from the
 * json, so they track whichever skin is live; the fixed hues swap by dark.
 */
@Composable
fun weatherColors(darkTheme: Boolean = isSystemInDarkTheme()): WeatherColors {
    val outline = MaterialTheme.colorScheme.outline
    val white = Color.White
    return if (darkTheme) {
        WEATHER_DARK.copy(
            barTrack = outline,
            iconCloud = lerp(outline, white, 0.12f),
        )
    } else {
        WEATHER_LIGHT.copy(
            barTrack = outline,
            iconCloud = lerp(outline, white, 0.35f),
        )
    }
}

/** Spacing / shape tokens (dp). Screens take values from here, not literals. */
object Spacing {
    val xs: Dp = 4.dp
    val s: Dp = 8.dp
    val m: Dp = 12.dp
    val l: Dp = 16.dp
    val xl: Dp = 20.dp
    val xxl: Dp = 24.dp
    val xxxl: Dp = 32.dp
    val chipRadius: Dp = 16.dp
    // 12 read as a sticker on a 533dp panel; 24 is the cream-table thickness
    // (CLAY_SPEC §2). This touches many screens at once — deliberate, it is
    // the skin's signature change, kept in its own commit for screenshot diff.
    val cardRadius: Dp = 24.dp
    /** Nested block inside a card; 4dp smaller than its parent, always. */
    val innerCardRadius: Dp = 20.dp
    /** Content block inside a card (event chip, list row block). */
    val blockRadius: Dp = 12.dp
    /** Calendar cell block (26–28dp tall cell + 12 = capsule). */
    val cellRadius: Dp = 12.dp
    /** Selected-cell stroke / small controls (radius.control). */
    val controlRadius: Dp = 14.dp
    // ---- 占位档（设计未定稿，值=现状收敛值）: DESIGN_REQUESTS.md #1 ----------
    // 不允许再发明新值；设计定稿后只改这里的数字 + tokens/radius.json。
    /** Inline chips / steppers (现状 6dp). */
    val microRadius: Dp = 6.dp
    /** Status-bar tag chip (现状 8dp). */
    val tagRadius: Dp = 8.dp
    /** Small control background: picker rows, voice hint (现状 10dp). */
    val controlSmallRadius: Dp = 10.dp
    // ---- BARS_SPEC §2 占位档: Home 激活胶囊 76x62 的固定圆角(16 偏方 20 偏圆) ----
    /** Home active capsule (DESIGN_REQUESTS #6, 占位待设计定稿). */
    val homePillRadius: Dp = 18.dp
    /** Sheet rising from the bottom edge (appList, picker). */
    val sheetRadius: Dp = 28.dp
    /** Full capsule: island, pill chips. */
    val pillRadius: Dp = 999.dp
}

/**
 * STATUSBAR_CONTENT §2.2: the avatar palette. First 8 are the design's
 * picked colors; the remaining 24 are PLACEHOLDERS (占位待设计) filling the
 * 32-color requirement (产品 2026-12-07: 8 不一定够，给 32 色 + 调色板) —
 * even hue steps at a fixed S/L until the designer finalizes the ramp.
 * This file is the token home (AGENTS #5); the custom-picker UI and the
 * finalized values are DESIGN_REQUESTS #9.
 */
val AVATAR_COLORS: List<Color> = listOf(
    Color(0xFFFF8A4C), Color(0xFF2FC4D6), Color(0xFF2F7BF0), Color(0xFF6A5CF0),
    Color(0xFF4FA96B), Color(0xFFD4593F), Color(0xFF8A6FA8), Color(0xFFB08A4F),
    Color(0xFFCB4D4D), Color(0xFFCB6D4D), Color(0xFFCB8C4D), Color(0xFFCBAC4D),
    Color(0xFFCBCB4D), Color(0xFFACCB4D), Color(0xFF8CCB4D), Color(0xFF6DCB4D),
    Color(0xFF4DCB4D), Color(0xFF4DCB6D), Color(0xFF4DCB8C), Color(0xFF4DCBAC),
    Color(0xFF4DCBCB), Color(0xFF4DACCB), Color(0xFF4D8CCB), Color(0xFF4D6DCB),
    Color(0xFF4D4DCB), Color(0xFF6D4DCB), Color(0xFF8C4DCB), Color(0xFFAC4DCB),
    Color(0xFFCB4DCB), Color(0xFFCB4DAC), Color(0xFFCB4D8C), Color(0xFFCB4D6D),
)

/** Stable: same index always lands on the same color. */
fun avatarColor(index: Int): Color = AVATAR_COLORS[Math.floorMod(index, AVATAR_COLORS.size)]

/**
 * Touch-target tokens.
 *
 * These exist because the wall is driven by a finger at arm's length on a
 * panel whose edge is partly covered by the frame. Two rules follow, and both
 * are release gates rather than style preferences:
 *
 *  - nothing interactive is smaller than [minTarget]. Drawn glyphs may be
 *    smaller (a 16 dp icon is legible); the *hit* area is padded up to
 *    [minTarget] by the parent.
 *  - nothing interactive sits inside [EdgeInsets], because the shell eats
 *    those touches before the system ever sees them.
 *
 * [minTarget] is deliberately **not** multiplied by the user font scale: a
 * larger type size is a vision preference, a larger hit area is a finger
 * requirement, and multiplying both makes a 1.3× setting drop half a row of
 * content. It *does* ride along with [LocalUiScale], because that setting is a
 * whole-UI density change (dp and sp grow together, like an OS resolution
 * switch) — Compose handles that automatically through the scaled density.
 */
object Touch {
    /** Smallest allowed hit area, in dp. */
    val minTarget: Dp = 48.dp

    /** Preferred size for a control a user aims at from across a room. */
    val comfortableTarget: Dp = 56.dp

    /** Minimum gap between two adjacent hit areas, to stop mis-taps. */
    val minGap: Dp = 8.dp

    /**
     * [minTarget] in pixels for a classic View, which does its own hit maths
     * and therefore has to apply the UI scale itself — unlike Compose, where
     * the scaled density already turns `.dp` into the right pixel count.
     */
    fun minTargetPx(density: Float, uiScale: Float): Float = minTarget.value * density * uiScale
}

/**
 * Per-edge insets (dp) that keep content clear of the physical frame.
 *
 * Measured on frame hardware: the shell covers 10–20 dp of the panel on each
 * side, and touches there never reach the app. This is a physical property of
 * one wall, not a global preference, so the value is stored per device and
 * synced over the protocol — the phone shows what the wall reports.
 */
data class EdgeInsets(
    val left: Dp,
    val top: Dp,
    val right: Dp,
    val bottom: Dp,
) {
    companion object {
        /**
         * Nothing, until a frame says otherwise.
         *
         * This used to be 24 dp on every edge as a blanket "covers the measured
         * 10–20 dp occlusion". Two things were wrong with that:
         *
         *  - it applied a *physical* property of one piece of frame hardware to
         *    every panel, including ones that occlude nothing (the LX04 speaker
         *    reports no cutout and no stable insets at all);
         *  - 24 dp is 60 px at 240 dpi regardless of panel size, so on an
         *    800x480 screen the four edges ate 15% of the width and 25% of the
         *    height. The smaller the panel, the more the margin cost — exactly
         *    backwards, since a small panel is the one that cannot spare it.
         *
         * The default is therefore zero and the value is what the shell actually
         * reports (or what the owner sets in Settings → Display). A frame that
         * covers 20 dp must be told so once, per device, which is what this
         * setting already is.
         */
        val Default = EdgeInsets(0.dp, 0.dp, 0.dp, 0.dp)
        val None = Default
    }
}

/**
 * Type-scale tokens (sp, at scale 1.0). Screens take values from here, not
 * literals; the user font-size setting multiplies them (see [LocalFontScale]).
 */
object AppType {

    // ---- 字距占位档（DESIGN_REQUESTS.md #2）---------------------------------
    /** Status-bar clock digits tracking (现状 1sp). */
    val TRACKING_CLOCK: TextUnit = 1.sp
    /** Section-header letter spacing (现状 1.2sp). */
    val TRACKING_HEAD: TextUnit = 1.2.sp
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

    /**
     * A semantic level ("Large") does not map to one fixed multiplier on every
     * device: the same level should read slightly larger on a 1920dp TV than
     * on a 10" tablet, because viewing distance and base typography differ.
     * The stored setting stays the semantic level; this table turns it into
     * the actual multiplier for the device class.
     */
    fun scaleFor(level: Float, deviceWidthDp: Int): Float = when {
        deviceWidthDp >= 1600 -> level * 1.06f   // TV:     0.90 / 1.06 / 1.22 / 1.38
        deviceWidthDp >= 960 -> level * 1.03f    // tablet: 0.88 / 1.03 / 1.18 / 1.34
        else -> level                            // phone / portrait: unchanged
    }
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
    /** Hairline separators between flat sections (replaces card-on-card stacking). */
    val divider: Color,
    /** Grid: selected-day fill, today fill, text on fills, base day text. */
    val gridSelected: Color,
    val gridToday: Color,
    val gridOnFill: Color,
    val gridText: Color,
    /** Out-of-month numerals; CLAY gives it its own value, older skins reuse variant. */
    val gridTextDim: Color = Color.Unspecified,
    /** Today block hairline; CLAY light needs it, most surfaces do not. */
    val gridTodayStroke: Color = Color.Unspecified,
    /**
     * Draw selected/today as rounded blocks instead of circles around the
     * numeral (CLAY_SPEC §3). A flag like [facsimile]: renderers learn the
     * style from the palette they are already handed.
     */
    val gridBlockCells: Boolean = false,
    /** Feed dot colors, index-stable across skins. */
    val feedDots: List<Color>,
    /**
     * Printed facsimile rather than a display palette.
     *
     * Lives on the palette, not the skin enum, because every renderer already
     * receives a `PaletteSpec`/`GridPalette` and none of them receives a `Skin`.
     * Putting it here means the classic Views learn the style from the colour
     * they are already handed, with no new parameter threaded through eight
     * call sites.
     */
    val facsimile: Boolean = false,
)

data class SkinSpec(
    val id: String,
    val label: String,
    val light: PaletteSpec,
    val dark: PaletteSpec,
)

enum class Skin(val spec: SkinSpec) {
    CLAY(Skins.clay),
    CLASSIC(Skins.classic),
    MONO(Skins.mono),
    PAPER(Skins.paper);

    /**
     * Whether this skin is a printed facsimile.
     *
     * Used by the classic-View renderers to pick a serif face and draw the
     * printed rules between cells. A flag rather than a typeface field on
     * [SkinSpec]: the spec describes *colour*, and the typeface belongs with
     * the drawing code that owns the paint.
     */
    val facsimile: Boolean get() = this == PAPER

    companion object {
        fun from(raw: String?): Skin = entries.firstOrNull { it.name.equals(raw, true) } ?: CLAY
    }
}

private object Skins {

    // Index-stable across skins: feed dots keep their identity on re-skin.
    private val feedDots = listOf(
        Color(0xFF9A5B2B), Color(0xFF2B6C9A), Color(0xFF4C9A2B),
        Color(0xFF8A2B9A), Color(0xFF9A2B45), Color(0xFF2B9A8A),
    )

    /**
     * CLAY: the cream-table claymorphism skin, shipped as its own package
     * (:skin-clay). Every raw value lives there; this is the translation into
     * the app's spec. Feed dots extend the shared six with two hues so the
     * dots match the clay icon accents (CLAY_SPEC §1.2) — index-stable, the
     * old six keep their slots.
     */
    private fun clay(r: ClayTokens.Roles) = PaletteSpec(
        background = Color(r.background.toInt()),
        surface = Color(r.surface.toInt()),
        surfaceVariant = Color(r.surfaceVariant.toInt()),
        surfaceContainer = Color(r.surfaceContainer.toInt()),
        primary = Color(r.primary.toInt()),
        onPrimary = Color(r.onPrimary.toInt()),
        primaryContainer = Color(r.primaryContainer.toInt()),
        secondaryContainer = Color(r.secondaryContainer.toInt()),
        onSurface = Color(r.onSurface.toInt()),
        onSurfaceVariant = Color(r.onSurfaceVariant.toInt()),
        outline = Color(r.outline.toInt()),
        error = Color(r.error.toInt()),
        divider = Color(r.divider.toInt()),
        gridSelected = Color(r.gridSelected.toInt()),
        gridToday = Color(r.gridToday.toInt()),
        gridOnFill = Color(r.gridOnFill.toInt()),
        gridText = Color(r.gridText.toInt()),
        gridTextDim = Color(r.gridTextDim.toInt()),
        gridTodayStroke = Color(r.gridTodayStroke.toInt()),
        feedDots = r.feedDots.map { Color(it.toInt()) },
        gridBlockCells = true,
    )

    val clay = SkinSpec(
        id = "clay",
        label = "Clay",
        light = clay(ClayTokens.Light),
        dark = clay(ClayTokens.Dark),
    )

    val classic = SkinSpec(
        id = "classic",
        label = "Classic",
        light = PaletteSpec(
            background = Color(0xFFF4F2ED),
            surface = Color(0xFFFFFFFF),
            surfaceVariant = Color(0xFFEDEAE3),
            surfaceContainer = Color(0xFFFFFFFF),
            primary = Color(0xFF3E5A4B),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFDCE7DF),
            secondaryContainer = Color(0xFFEFE8DB),
            onSurface = Color(0xFF1B1B18),
            onSurfaceVariant = Color(0xFF6B675E),
            outline = Color(0xFFB7B1A5),
            error = Color(0xFFA14A3F),
            divider = Color(0xFFE4E0D6),
            gridSelected = Color(0xFFDCE7DF),
            gridToday = Color(0xFFF1EEE6),
            gridOnFill = Color(0xFF1B1B18),
            gridText = Color(0xFF23231F),
            feedDots = feedDots,
        ),
        dark = PaletteSpec(
            background = Color(0xFF121211),
            surface = Color(0xFF1C1C1A),
            surfaceVariant = Color(0xFF262623),
            surfaceContainer = Color(0xFF1C1C1A),
            primary = Color(0xFFA9C4B0),
            onPrimary = Color(0xFF10241A),
            primaryContainer = Color(0xFF2B3B31),
            secondaryContainer = Color(0xFF322D24),
            onSurface = Color(0xFFE9E6DF),
            onSurfaceVariant = Color(0xFFA6A198),
            outline = Color(0xFF565149),
            error = Color(0xFFE08A7E),
            divider = Color(0xFF2D2D28),
            gridSelected = Color(0xFF2B3B31),
            gridToday = Color(0xFF22221F),
            gridOnFill = Color(0xFFE9E6DF),
            gridText = Color(0xFFDCD9D1),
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
            divider = Color(0xFFE3DCCC),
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
            divider = Color(0xFF2E2C27),
            gridSelected = Color(0xFF5A3D12),
            gridToday = Color(0xFF2E3529),
            gridOnFill = Color(0xFFEDE8DD),
            gridText = Color(0xFFEDE8DD),
            feedDots = feedDots,
        ),
    )

    /**
     * Facsimile: a printed desk calendar, not a screen.
     *
     * The other two skins are digital palettes on a display. This one imitates
     * paper — ink on stock, thin printed rules between cells, a serif for the
     * numerals, and a subtle texture (drawn by the grid, not a bitmap, so there
     * is no asset to ship and no decode cost on first frame). It is the skin for
     * a wall that is meant to look like it has always been in the house.
     *
     * The dark variant is deliberately *not* an inverted print. A paper
     * calendar cannot be read by candlelight; the honest dark version is a
     * dimmed sheet, which is what this is.
     */
    val paper = SkinSpec(
        id = "paper",
        label = "Facsimile",
        light = PaletteSpec(
            background = Color(0xFFF7F3E8),
            surface = Color(0xFFFBF8F0),
            surfaceVariant = Color(0xFFEFE9D9),
            surfaceContainer = Color(0xFFFBF8F0),
            primary = Color(0xFF7A2E22),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFF0DCD4),
            secondaryContainer = Color(0xFFE8E2D0),
            onSurface = Color(0xFF2A2419),
            onSurfaceVariant = Color(0xFF6E6452),
            outline = Color(0xFFB9AE96),
            error = Color(0xFF9A3325),
            divider = Color(0xFFD8CFB8),
            gridSelected = Color(0xFFEFD9CF),
            gridToday = Color(0xFFE8E2D0),
            gridOnFill = Color(0xFF2A2419),
            gridText = Color(0xFF2A2419),
            feedDots = feedDots,
            facsimile = true,
        ),
        dark = PaletteSpec(
            background = Color(0xFF17150F),
            surface = Color(0xFF1E1B14),
            surfaceVariant = Color(0xFF2A261C),
            surfaceContainer = Color(0xFF1E1B14),
            primary = Color(0xFFD9A08F),
            onPrimary = Color(0xFF3A1B12),
            primaryContainer = Color(0xFF4A2A20),
            secondaryContainer = Color(0xFF33301F),
            onSurface = Color(0xFFE7DFC9),
            onSurfaceVariant = Color(0xFFA99E85),
            outline = Color(0xFF6B6350),
            error = Color(0xFFE09A8A),
            divider = Color(0xFF2E2A20),
            gridSelected = Color(0xFF4A2A20),
            gridToday = Color(0xFF33301F),
            gridOnFill = Color(0xFFE7DFC9),
            gridText = Color(0xFFE7DFC9),
            feedDots = feedDots,
            facsimile = true,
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
        outlineVariant = p.divider,
        error = p.error,
    )
}

/** The same palette, flattened for the classic-View grid renderer. */
data class GridPalette(
    val selectedBg: Int,
    val todayBg: Int,
    val onFill: Int,
    val text: Int,
    val accent: Int,
    /** Secondary text (the "+N" overflow hint). */
    val muted: Int,
    val dots: List<Int>,
    /**
     * The page behind the grid.
     *
     * The grid itself paints no background because on the wall it sits on the
     * screen's own surface. An offscreen frame has no such surface, so it needs
     * the colour to fill first — otherwise a PNG shows a transparent page and
     * every e-ink client renders it as black.
     */
    val paper: Int,
    /** Hairline for the agenda card outline. */
    val outline: Int,
    /** Out-of-month numerals (falls back to [muted] when the skin has none). */
    val dim: Int,
    /** Today-block hairline; falls back to [todayBg] where none is needed. */
    val todayStroke: Int,
    /** Printed facsimile: serif numerals and rules between cells. */
    val facsimile: Boolean = false,
    /** Rounded-block selected/today cells instead of circles. */
    val blockCells: Boolean = false,
    /** Weekend column tint (DESIGN §4); the surface behind Sat/Sun columns. */
    val surface: Int = 0xFFFFFFFF.toInt(),
    /** Chip title text (DESIGN §5); the time prefix is feed-mixed onto it. */
    val onSurface: Int = 0xFF1C1B1F.toInt(),
    /** Event chip tint over the page: 10% light, 18% dark (DESIGN §5/§8). */
    val chipAlpha: Float = 0.10f,
)

fun gridPaletteOf(p: PaletteSpec): GridPalette = GridPalette(
    selectedBg = p.gridSelected.toArgb(),
    todayBg = p.gridToday.toArgb(),
    onFill = p.gridOnFill.toArgb(),
    text = p.gridText.toArgb(),
    accent = p.primary.toArgb(),
    muted = p.onSurfaceVariant.toArgb(),
    dots = p.feedDots.map { it.toArgb() },
    paper = p.background.toArgb(),
    outline = p.outline.toArgb(),
    dim = p.gridTextDim.takeOrElse { p.onSurfaceVariant }.toArgb(),
    todayStroke = p.gridTodayStroke.takeOrElse { p.gridToday }.toArgb(),
    blockCells = p.gridBlockCells,
    facsimile = p.facsimile,
    surface = p.surface.toArgb(),
    onSurface = p.onSurface.toArgb(),
    // DESIGN §8: same geometry and alpha on dark, only the token changes —
    // and the chip tint goes 10% -> 18% because dark backgrounds need more
    // of the feed hue to read as tinted at all.
    chipAlpha = if (p.background.luminance() < 0.5f) 0.18f else 0.10f,
)


/**
 * Design-px → dp (DESIGN_BASELINE §1/§4, 决策 2026-12-07: 不依赖设备 dpi).
 *
 * The 1920x1080 canvas is the only coordinate system; this converts a design
 * value into dp by the SCREEN's scale `min(w/1920, h/1080)`. On a density-1.0
 * kiosk board 1 design px renders as 1 px (n designPx == n dp); on a denser
 * panel the shrink cancels the density, so the same proportion holds. No call
 * site may hard-multiply design values by density.
 *
 * The scale anchors on the PHYSICAL display (real pixels), not
 * `LocalConfiguration` dp: Configuration.screenHeightDp excludes system bars
 * even when the shell draws edge-to-edge, so on API<35 a bench panel reported
 * e.g. 720−42dp and every design value silently rendered ~6% small — the
 * side panel landed at x1474 instead of 1448 and nothing else added up
 * (found by pixel measurement 2026-12-07).
 */
@Composable
fun designPx(n: Float): Dp {
    val (wPx, hPx, density) = realDisplayMetrics()
    val scale = minOf(
        wPx / density / 1920f,
        hPx / density / 1080f,
    )
    return (n * scale).dp
}

/**
 * PHYSICAL display size + density. resources.displayMetrics still carves out
 * hidden system-bar inset frames (a bench panel reported height 1056 of 1080
 * with the nav bar invisible), which shrinks the whole canvas ~5%; the
 * B-route contract is against the glass.
 */
data class RealDisplay(val widthPx: Int, val heightPx: Int, val density: Float)

@Composable
fun realDisplayMetrics(): RealDisplay {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    return if (android.os.Build.VERSION.SDK_INT >= 30) {
        val wm = ctx.getSystemService(android.content.Context.WINDOW_SERVICE)
            as android.view.WindowManager
        val m = wm.currentWindowMetrics.bounds
        RealDisplay(m.width(), m.height(), ctx.resources.displayMetrics.density)
    } else {
        @Suppress("DEPRECATION")
        val d = (ctx.getSystemService(android.content.Context.WINDOW_SERVICE)
            as android.view.WindowManager).defaultDisplay
        val m = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        d.getRealMetrics(m)
        RealDisplay(m.widthPixels, m.heightPixels, m.density)
    }
}

/** Integer overload for the common literal call sites. */
@Composable
fun designPx(n: Int): Dp = designPx(n.toFloat())
