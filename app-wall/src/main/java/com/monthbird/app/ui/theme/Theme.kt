package com.monthbird.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/** Active palette; renderers outside MaterialTheme's tree read it from here. */
val LocalAppPalette = staticCompositionLocalOf { Skin.CLAY.spec.light }

/** User font-size multiplier (from Settings → Display); UI reads it for raw sp uses. */
val LocalFontScale = staticCompositionLocalOf { 1.0f }

/**
 * Whole-UI density multiplier from the display-size picker. Distinct from
 * font scale: this makes every dp and sp physically larger together (like an
 * OS resolution change), while font scale moves only text.
 */
val LocalUiScale = staticCompositionLocalOf { 1.0f }

/** Window width in *post-scale* dp — what layouts actually get to use. */
@Composable
fun uiScreenWidthDp(): Int {
    // Real glass size, not Configuration/displayMetrics dp: both carve out
    // (hidden) system-bar insets and shrank the canvas ~5% on the bench (see
    // realDisplayMetrics, 2026-12-07).
    val r = realDisplayMetrics()
    return ((r.widthPx / r.density) / LocalUiScale.current).roundToInt()
}

/** Window height in *post-scale* dp. */
@Composable
fun uiScreenHeightDp(): Int {
    val r = realDisplayMetrics()
    return ((r.heightPx / r.density) / LocalUiScale.current).roundToInt()
}

/** Scales every M3 text style — one knob drives all Compose typography. */
private fun scaledTypography(scale: Float): Typography {
    val base = Typography()
    return Typography(
        displayLarge = base.displayLarge.scaled(scale),
        displayMedium = base.displayMedium.scaled(scale),
        displaySmall = base.displaySmall.scaled(scale),
        headlineLarge = base.headlineLarge.scaled(scale),
        headlineMedium = base.headlineMedium.scaled(scale),
        headlineSmall = base.headlineSmall.scaled(scale),
        titleLarge = base.titleLarge.scaled(scale),
        titleMedium = base.titleMedium.scaled(scale),
        titleSmall = base.titleSmall.scaled(scale),
        bodyLarge = base.bodyLarge.scaled(scale),
        bodyMedium = base.bodyMedium.scaled(scale),
        bodySmall = base.bodySmall.scaled(scale),
        labelLarge = base.labelLarge.scaled(scale),
        labelMedium = base.labelMedium.scaled(scale),
        labelSmall = base.labelSmall.scaled(scale),
    )
}

private fun TextStyle.scaled(scale: Float): TextStyle =
    if (scale == 1.0f) this else copy(fontSize = (fontSize.value * scale).sp)

@Composable
fun MonthbirdTheme(
    skin: Skin = Skin.CLAY,
    darkTheme: Boolean = isSystemInDarkTheme(),
    fontScale: Float = 1.0f,
    uiScale: Float = 1.0f,
    content: @Composable () -> Unit,
) {
    val palette = if (darkTheme) skin.spec.dark else skin.spec.light
    val baseDensity = LocalDensity.current
    // The stored level is semantic; the device class decides the multiplier
    // (a TV's "Large" is not the same ratio as a phone's "Large").
    val effectiveFontScale = AppType.scaleFor(fontScale, LocalConfiguration.current.screenWidthDp)
    // Display-size scaling is a density change, exactly like the OS: dp and sp
    // grow together, so layout proportions survive. Font scale stays separate.
    val scaledDensity = androidx.compose.runtime.remember(baseDensity, uiScale) {
        Density(baseDensity.density * uiScale, baseDensity.fontScale)
    }
    MaterialTheme(
        colorScheme = colorSchemeOf(palette, darkTheme),
        typography = scaledTypography(effectiveFontScale),
        content = {
            CompositionLocalProvider(
                LocalDensity provides scaledDensity,
                LocalAppPalette provides palette,
                LocalFontScale provides effectiveFontScale,
                LocalUiScale provides uiScale,
            ) {
                // Paint the canvas here: screens that do not draw their own
                // background (role picker, wizard) otherwise show the
                // platform's default window colour.
                androidx.compose.material3.Surface(
                    color = MaterialTheme.colorScheme.background,
                    modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                ) {
                    content()
                }
            }
        },
    )
}
