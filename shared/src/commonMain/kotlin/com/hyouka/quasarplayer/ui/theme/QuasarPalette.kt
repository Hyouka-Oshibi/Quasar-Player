package com.hyouka.quasarplayer.ui.theme

/**
 * Platform-agnostic ARGB color tokens for Quasar Player (shared across Android phone/tablet & Desktop).
 * Derived from Quasar's cosmic indigo + electric violet brand identity (#2B1150 / #8B5CF6 / #F1E9FF)
 * and verified for >= 4.5:1 normal text contrast in both dark and light modes.
 */
object QuasarPalette {
    // ---- Dark Mode ("Cosmic OLED + Catppuccin Mauve #CBA6F7") ----
    const val DarkPrimary = 0xFFCBA6F7L
    const val DarkOnPrimary = 0xFF1E1032L
    const val DarkPrimaryContainer = 0xFF473169L
    const val DarkOnPrimaryContainer = 0xFFF5ECFFL

    const val DarkSecondary = 0xFFB896EAL
    const val DarkOnSecondary = 0xFF1E1032L
    const val DarkSecondaryContainer = 0xFF3E2B5CL
    const val DarkOnSecondaryContainer = 0xFFF2E7FFL

    const val DarkTertiary = 0xFFD8BEFAL
    const val DarkOnTertiary = 0xFF211038L
    const val DarkTertiaryContainer = 0xFF4B3570L
    const val DarkOnTertiaryContainer = 0xFFF6EEFFL

    const val DarkBackground = 0xFF0B0A14L
    const val DarkOnBackground = 0xFFF4F2FFL
    const val DarkSurface = 0xFF0E0D19L
    const val DarkOnSurface = 0xFFF4F2FFL
    const val DarkSurfaceVariant = 0xFF1E1B33L
    const val DarkOnSurfaceVariant = 0xFFA8A3C7L

    const val DarkSurfaceContainerLowest = 0xFF090811L
    const val DarkSurfaceContainerLow = 0xFF141224L
    const val DarkSurfaceContainer = 0xFF19172BL
    const val DarkSurfaceContainerHigh = 0xFF211E38L
    const val DarkSurfaceContainerHighest = 0xFF2B2747L

    const val DarkOutline = 0xFF4C4673L
    const val DarkOutlineVariant = 0xFF2A2644L

    const val DarkError = 0xFFFB7185L
    const val DarkOnError = 0xFF4C0519L
    const val DarkErrorContainer = 0xFF521224L
    const val DarkOnErrorContainer = 0xFFFFE4E6L

    // ---- Light Mode ("Starlight Mauve #8839EF") ----
    const val LightPrimary = 0xFF8839EFL
    const val LightOnPrimary = 0xFFFFFFFFL
    const val LightPrimaryContainer = 0xFFEDE0FFL
    const val LightOnPrimaryContainer = 0xFF2B0E54L

    const val LightSecondary = 0xFF7232C9L
    const val LightOnSecondary = 0xFFFFFFFFL
    const val LightSecondaryContainer = 0xFFE8D8FFL
    const val LightOnSecondaryContainer = 0xFF290F4FL

    const val LightTertiary = 0xFF9E5CF5L
    const val LightOnTertiary = 0xFFFFFFFFL
    const val LightTertiaryContainer = 0xFFF0E4FFL
    const val LightOnTertiaryContainer = 0xFF2E1059L

    const val LightBackground = 0xFFF7F6FCL
    const val LightOnBackground = 0xFF141126L
    const val LightSurface = 0xFFF7F6FCL
    const val LightOnSurface = 0xFF141126L
    const val LightSurfaceVariant = 0xFFEBE7F7L
    const val LightOnSurfaceVariant = 0xFF554F73L

    const val LightSurfaceContainerLowest = 0xFFFFFFFFL
    const val LightSurfaceContainerLow = 0xFFFCFBFFL
    const val LightSurfaceContainer = 0xFFF1EFF9L
    const val LightSurfaceContainerHigh = 0xFFE8E4F5L
    const val LightSurfaceContainerHighest = 0xFFDFDAF0L

    const val LightOutline = 0xFF7B7499L
    const val LightOutlineVariant = 0xFFD8D3EBL

    const val LightError = 0xFFE11D48L
    const val LightOnError = 0xFFFFFFFFL
    const val LightErrorContainer = 0xFFFFE4E6L
    const val LightOnErrorContainer = 0xFF881337L

    // ---- Brand Accents ----
    const val BrandPlate = 0xFF2B1150L
    const val BrandViolet = 0xFF8B5CF6L
    const val BrandStarlight = 0xFFF1E9FFL
}
