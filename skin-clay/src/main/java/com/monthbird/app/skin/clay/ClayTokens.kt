package com.monthbird.app.skin.clay

/**
 * The CLAY skin's raw tokens — the only place its hex values live.
 *
 * Plain ARGB Longs on purpose: this module has no Compose dependency, so the
 * same package can later serve a classic-View-only build or a web target.
 * :app-wall translates these into its PaletteSpec / GridPalette; nothing in
 * the app reads hex for CLAY from anywhere else.
 *
 * Source of truth: design-out/tokens/clay-tokens.json (regenerable via the
 * deliverable's build_tokens.py); the extras mirror its lightExtra/darkExtra.
 */
object ClayTokens {
    val light = Light
    val dark = Dark

    object Light {
        val background: Long = 0xFFFBF7F1
        val surface: Long = 0xFFF7F1E9
        val surfaceVariant: Long = 0xFFFFFCF5
        val surfaceContainer: Long = 0xFFEDE5DA
        val primary: Long = 0xFFFF8A4C
        val onPrimary: Long = 0xFF3A1B0A
        val primaryContainer: Long = 0xFFFFE3D4
        val secondaryContainer: Long = 0xFFF0E8DB
        val onSurface: Long = 0xFF26211D
        val onSurfaceVariant: Long = 0xFF968A7E
        val outline: Long = 0xFFE0D6C6
        val error: Long = 0xFFC4453C
        val onError: Long = 0xFFFFF6EC
        val divider: Long = 0xFFEFE7DB
        val scrim: Long = 0xFF26211D
        val gridSelected: Long = 0xFFFF8A4C
        val gridToday: Long = 0xFFFFFFFF
        val gridOnFill: Long = 0xFF3A1B0A
        val gridText: Long = 0xFF26211D
        val gridTextDim: Long = 0xFFB9ADA0
        val gridTodayStroke: Long = 0xFFEDE3D5
        val feedDots: List<Long> = listOf(
            0xFFFF8A4C, 0xFF2F7BF0, 0xFF3E9A57, 0xFF8B5CF6,
            0xFFE0576F, 0xFF16A98F, 0xFFC05FA8, 0xFF8BC53F,
        )
    }

    object Dark {
        val background: Long = 0xFF1A1714
        val surface: Long = 0xFF221E1A
        val surfaceVariant: Long = 0xFF2C2721
        val surfaceContainer: Long = 0xFF141110
        val primary: Long = 0xFFFF9A63
        val onPrimary: Long = 0xFF2A1206
        val primaryContainer: Long = 0xFF4A2A17
        val secondaryContainer: Long = 0xFF332C26
        val onSurface: Long = 0xFFF2E9DF
        val onSurfaceVariant: Long = 0xFFA99C8E
        val outline: Long = 0xFF3E362F
        val error: Long = 0xFFE8736A
        val onError: Long = 0xFF2A1206
        val divider: Long = 0xFF2B2622
        val scrim: Long = 0xFF000000
        val gridSelected: Long = 0xFFFF9A63
        val gridToday: Long = 0xFF2C2721
        val gridOnFill: Long = 0xFF2A1206
        val gridText: Long = 0xFFF2E9DF
        val gridTextDim: Long = 0xFF6E655C
        // Dark needs no hairline: gridToday already separates from background.
        val gridTodayStroke: Long = 0xFF2C2721
        val feedDots: List<Long> = listOf(
            0xFFFFA070, 0xFF6AA6FF, 0xFF5FBF7C, 0xFFA98BFF,
            0xFFFF8A9C, 0xFF3FC7AC, 0xFFE08BC4, 0xFFA8D45E,
        )
    }
}
