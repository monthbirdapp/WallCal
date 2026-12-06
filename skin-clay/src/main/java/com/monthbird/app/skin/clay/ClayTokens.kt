package com.monthbird.app.skin.clay

/**
 * The CLAY skin's raw tokens - the only place its hex values live.
 *
 * Plain ARGB Longs on purpose: this module has no Compose dependency, so the
 * same package can later serve a classic-View-only build or a web target.
 * :app-wall translates these into its PaletteSpec / GridPalette; nothing in
 * the app reads hex for CLAY from anywhere else.
 *
 * Source of truth: design-out/tokens/clay-tokens.json; the extras mirror its
 * lightExtra/darkExtra. Dark needs no today hairline: gridToday already
 * separates from the background, so its stroke equals the fill.
 */
object ClayTokens {
    val light = Light
    val dark = Dark

    /** Structural view of one lightness, so a consumer can translate either
     *  without per-field plumbing. ARGB Longs, same encoding as the members. */
    interface Roles {
        val background: Long
        val surface: Long
        val surfaceVariant: Long
        val surfaceContainer: Long
        val primary: Long
        val onPrimary: Long
        val primaryContainer: Long
        val secondaryContainer: Long
        val onSurface: Long
        val onSurfaceVariant: Long
        val outline: Long
        val error: Long
        val onError: Long
        val divider: Long
        val scrim: Long
        val gridSelected: Long
        val gridToday: Long
        val gridOnFill: Long
        val gridText: Long
        val gridTextDim: Long
        val gridTodayStroke: Long
        val feedDots: List<Long>
    }

    object Light : Roles {
        override val background: Long = 0xFFFBF7F1
        override val surface: Long = 0xFFF7F1E9
        override val surfaceVariant: Long = 0xFFFFFCF5
        override val surfaceContainer: Long = 0xFFEDE5DA
        override val primary: Long = 0xFFFF8A4C
        override val onPrimary: Long = 0xFF3A1B0A
        override val primaryContainer: Long = 0xFFFFE3D4
        override val secondaryContainer: Long = 0xFFF0E8DB
        override val onSurface: Long = 0xFF26211D
        override val onSurfaceVariant: Long = 0xFF968A7E
        override val outline: Long = 0xFFE0D6C6
        override val error: Long = 0xFFC4453C
        override val onError: Long = 0xFFFFF6EC
        override val divider: Long = 0xFFEFE7DB
        override val scrim: Long = 0xFF26211D
        override val gridSelected: Long = 0xFFFF8A4C
        override val gridToday: Long = 0xFFFFFFFF
        override val gridOnFill: Long = 0xFF3A1B0A
        override val gridText: Long = 0xFF26211D
        override val gridTextDim: Long = 0xFFB9ADA0
        override val gridTodayStroke: Long = 0xFFEDE3D5
        override val feedDots: List<Long> = listOf(0xFFFF8A4C, 0xFF2F7BF0, 0xFF3E9A57, 0xFF8B5CF6, 0xFFE0576F, 0xFF16A98F, 0xFFC05FA8, 0xFF8BC53F)
    }

    object Dark : Roles {
        override val background: Long = 0xFF1A1714
        override val surface: Long = 0xFF221E1A
        override val surfaceVariant: Long = 0xFF2C2721
        override val surfaceContainer: Long = 0xFF141110
        override val primary: Long = 0xFFFF9A63
        override val onPrimary: Long = 0xFF2A1206
        override val primaryContainer: Long = 0xFF4A2A17
        override val secondaryContainer: Long = 0xFF332C26
        override val onSurface: Long = 0xFFF2E9DF
        override val onSurfaceVariant: Long = 0xFFA99C8E
        override val outline: Long = 0xFF3E362F
        override val error: Long = 0xFFE8736A
        override val onError: Long = 0xFF2A1206
        override val divider: Long = 0xFF2B2622
        override val scrim: Long = 0xFF000000
        override val gridSelected: Long = 0xFFFF9A63
        override val gridToday: Long = 0xFF2C2721
        override val gridOnFill: Long = 0xFF2A1206
        override val gridText: Long = 0xFFF2E9DF
        override val gridTextDim: Long = 0xFF6E655C
        override val gridTodayStroke: Long = 0xFF2C2721
        override val feedDots: List<Long> = listOf(0xFFFFA070, 0xFF6AA6FF, 0xFF5FBF7C, 0xFFA98BFF, 0xFFFF8A9C, 0xFF3FC7AC, 0xFFE08BC4, 0xFFA8D45E)
    }
}
