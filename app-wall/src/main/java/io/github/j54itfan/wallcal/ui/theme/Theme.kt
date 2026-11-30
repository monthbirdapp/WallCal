package io.github.monthbirdapp.wallcal.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/** Active palette; renderers outside MaterialTheme's tree read it from here. */
val LocalAppPalette = staticCompositionLocalOf { Skin.CLASSIC.spec.light }

@Composable
fun WallCalTheme(
    skin: Skin = Skin.CLASSIC,
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val palette = if (darkTheme) skin.spec.dark else skin.spec.light
    MaterialTheme(
        colorScheme = colorSchemeOf(palette, darkTheme),
        content = {
            androidx.compose.runtime.CompositionLocalProvider(LocalAppPalette provides palette) {
                content()
            }
        },
    )
}
