package com.hyouka.quasarplayer.iosui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyouka.quasarplayer.ui.settings.AppTheme
import com.hyouka.quasarplayer.ui.theme.QuasarPalette

private val QuasarIosDarkScheme = darkColorScheme(
    primary = Color(QuasarPalette.DarkPrimary),
    onPrimary = Color(QuasarPalette.DarkOnPrimary),
    primaryContainer = Color(QuasarPalette.DarkPrimaryContainer),
    onPrimaryContainer = Color(QuasarPalette.DarkOnPrimaryContainer),
    secondary = Color(QuasarPalette.DarkSecondary),
    onSecondary = Color(QuasarPalette.DarkOnSecondary),
    secondaryContainer = Color(QuasarPalette.DarkSecondaryContainer),
    onSecondaryContainer = Color(QuasarPalette.DarkOnSecondaryContainer),
    tertiary = Color(QuasarPalette.DarkTertiary),
    onTertiary = Color(QuasarPalette.DarkOnTertiary),
    tertiaryContainer = Color(QuasarPalette.DarkTertiaryContainer),
    onTertiaryContainer = Color(QuasarPalette.DarkOnTertiaryContainer),
    background = Color(QuasarPalette.DarkBackground),
    onBackground = Color(QuasarPalette.DarkOnBackground),
    surface = Color(QuasarPalette.DarkSurface),
    onSurface = Color(QuasarPalette.DarkOnSurface),
    surfaceVariant = Color(QuasarPalette.DarkSurfaceVariant),
    onSurfaceVariant = Color(QuasarPalette.DarkOnSurfaceVariant),
    surfaceContainerLowest = Color(QuasarPalette.DarkSurfaceContainerLowest),
    surfaceContainerLow = Color(QuasarPalette.DarkSurfaceContainerLow),
    surfaceContainer = Color(QuasarPalette.DarkSurfaceContainer),
    surfaceContainerHigh = Color(QuasarPalette.DarkSurfaceContainerHigh),
    surfaceContainerHighest = Color(QuasarPalette.DarkSurfaceContainerHighest),
    outline = Color(QuasarPalette.DarkOutline),
    outlineVariant = Color(QuasarPalette.DarkOutlineVariant),
    error = Color(QuasarPalette.DarkError),
    onError = Color(QuasarPalette.DarkOnError),
    errorContainer = Color(QuasarPalette.DarkErrorContainer),
    onErrorContainer = Color(QuasarPalette.DarkOnErrorContainer)
)

private val QuasarIosLightScheme = lightColorScheme(
    primary = Color(QuasarPalette.LightPrimary),
    onPrimary = Color(QuasarPalette.LightOnPrimary),
    primaryContainer = Color(QuasarPalette.LightPrimaryContainer),
    onPrimaryContainer = Color(QuasarPalette.LightOnPrimaryContainer),
    secondary = Color(QuasarPalette.LightSecondary),
    onSecondary = Color(QuasarPalette.LightOnSecondary),
    secondaryContainer = Color(QuasarPalette.LightSecondaryContainer),
    onSecondaryContainer = Color(QuasarPalette.LightOnSecondaryContainer),
    tertiary = Color(QuasarPalette.LightTertiary),
    onTertiary = Color(QuasarPalette.LightOnTertiary),
    tertiaryContainer = Color(QuasarPalette.LightTertiaryContainer),
    onTertiaryContainer = Color(QuasarPalette.LightOnTertiaryContainer),
    background = Color(QuasarPalette.LightBackground),
    onBackground = Color(QuasarPalette.LightOnBackground),
    surface = Color(QuasarPalette.LightSurface),
    onSurface = Color(QuasarPalette.LightOnSurface),
    surfaceVariant = Color(QuasarPalette.LightSurfaceVariant),
    onSurfaceVariant = Color(QuasarPalette.LightOnSurfaceVariant),
    surfaceContainerLowest = Color(QuasarPalette.LightSurfaceContainerLowest),
    surfaceContainerLow = Color(QuasarPalette.LightSurfaceContainerLow),
    surfaceContainer = Color(QuasarPalette.LightSurfaceContainer),
    surfaceContainerHigh = Color(QuasarPalette.LightSurfaceContainerHigh),
    surfaceContainerHighest = Color(QuasarPalette.LightSurfaceContainerHighest),
    outline = Color(QuasarPalette.LightOutline),
    outlineVariant = Color(QuasarPalette.LightOutlineVariant),
    error = Color(QuasarPalette.LightError),
    onError = Color(QuasarPalette.LightOnError),
    errorContainer = Color(QuasarPalette.LightErrorContainer),
    onErrorContainer = Color(QuasarPalette.LightOnErrorContainer)
)

// Exact 1:1 match to Android QuasarTheme.kt
private val QuasarIosShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(16.dp)
)

private val BaseIosTypography = Typography()

private val QuasarIosTypography = Typography(
    headlineMedium = BaseIosTypography.headlineMedium.copy(
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp
    ),
    headlineSmall = BaseIosTypography.headlineSmall.copy(
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.25).sp
    ),
    titleLarge = BaseIosTypography.titleLarge.copy(
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = BaseIosTypography.titleMedium.copy(
        fontWeight = FontWeight.SemiBold
    ),
    bodyLarge = BaseIosTypography.bodyLarge.copy(
        lineHeight = 22.sp
    ),
    bodyMedium = BaseIosTypography.bodyMedium.copy(
        lineHeight = 20.sp
    )
)

@Composable
fun QuasarIosTheme(
    appTheme: AppTheme,
    content: @Composable () -> Unit
) {
    val isDark = when (appTheme) {
        AppTheme.LIGHT -> false
        AppTheme.DARK -> true
        AppTheme.SYSTEM -> isSystemInDarkTheme()
    }
    MaterialTheme(
        colorScheme = if (isDark) QuasarIosDarkScheme else QuasarIosLightScheme,
        typography = QuasarIosTypography,
        shapes = QuasarIosShapes,
        content = content
    )
}

fun formatMs(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSec = ms / 1000L
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    val sStr = if (s < 10) "0$s" else "$s"
    return if (h > 0L) {
        val mStr = if (m < 10) "0$m" else "$m"
        "$h:$mStr:$sStr"
    } else {
        "$m:$sStr"
    }
}

fun formatTotalDuration(ms: Long): String {
    if (ms <= 0L) return "0m"
    val totalMin = ms / 60_000L
    val h = totalMin / 60L
    val m = totalMin % 60L
    return when {
        h > 0L && m > 0L -> "${h}h ${m}m"
        h > 0L -> "${h}h"
        else -> "${m.coerceAtLeast(1)}m"
    }
}
