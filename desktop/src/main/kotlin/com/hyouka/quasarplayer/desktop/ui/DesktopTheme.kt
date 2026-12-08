package com.hyouka.quasarplayer.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyouka.quasarplayer.ui.theme.QuasarPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Collections
import javax.imageio.ImageIO

val QuasarDarkColorScheme = darkColorScheme(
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

val QuasarLightColorScheme = lightColorScheme(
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

private val BaseTypography = Typography()

val QuasarTypography = Typography(
    headlineMedium = BaseTypography.headlineMedium.copy(
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp
    ),
    headlineSmall = BaseTypography.headlineSmall.copy(
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.25).sp
    ),
    titleLarge = BaseTypography.titleLarge.copy(
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = BaseTypography.titleMedium.copy(
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp
    ),
    bodyLarge = BaseTypography.bodyLarge.copy(
        lineHeight = 22.sp
    ),
    bodyMedium = BaseTypography.bodyMedium.copy(
        lineHeight = 20.sp
    ),
    labelLarge = BaseTypography.labelLarge.copy(
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.1.sp
    )
)

fun Modifier.handCursor(): Modifier = this.pointerHoverIcon(PointerIcon.Hand)

/**
 * Triggers [onRightClick] on desktop secondary mouse button press (desktop equivalent of mobile long-press).
 */
fun Modifier.onRightClick(onRightClick: () -> Unit): Modifier = this.pointerInput(onRightClick) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent()
            if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                event.changes.forEach { it.consume() }
                onRightClick()
            }
        }
    }
}

/**
 * Crisp Compose vector emblem matching the Quasar Player logo.
 */
@Composable
fun QuasarBrandMark(
    size: Dp = 36.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sx = w / 108f
        val sy = h / 108f

        // Rounded dark plate
        drawRoundRect(
            color = Color(QuasarPalette.BrandPlate),
            topLeft = Offset(2f * sx, 2f * sy),
            size = Size(104f * sx, 104f * sy),
            cornerRadius = CornerRadius(26f * sx, 26f * sy)
        )

        val cx = w / 2f
        val cy = h / 2f
        val fgScale = 1.16f

        // Tilted accretion ellipse
        rotate(degrees = -20f, pivot = Offset(cx, cy)) {
            val rx = 33.75f * sx * fgScale
            val ry = 12.15f * sy * fgScale
            drawOval(
                color = Color(QuasarPalette.BrandViolet),
                topLeft = Offset(cx - rx, cy - ry),
                size = Size(rx * 2f, ry * 2f),
                style = Stroke(width = 2.6f * sx, cap = StrokeCap.Round)
            )
        }

        // Outer 4-point star
        val outer = Path().apply {
            val rLong = 20.7f * sx * fgScale
            val rMid = 5.85f * sx * fgScale
            moveTo(cx, cy - rLong)
            lineTo(cx + rMid, cy - rMid)
            lineTo(cx + rLong, cy)
            lineTo(cx + rMid, cy + rMid)
            lineTo(cx, cy + rLong)
            lineTo(cx - rMid, cy + rMid)
            lineTo(cx - rLong, cy)
            lineTo(cx - rMid, cy - rMid)
            close()
        }
        drawPath(outer, color = Color(QuasarPalette.BrandViolet))

        // Bright inner star core
        val inner = Path().apply {
            val rLong = 11.7f * sx * fgScale
            val rMid = 3.15f * sx * fgScale
            moveTo(cx, cy - rLong)
            lineTo(cx + rMid, cy - rMid)
            lineTo(cx + rLong, cy)
            lineTo(cx + rMid, cy + rMid)
            lineTo(cx, cy + rLong)
            lineTo(cx - rMid, cy + rMid)
            lineTo(cx - rLong, cy)
            lineTo(cx - rMid, cy - rMid)
            close()
        }
        drawPath(inner, color = Color(QuasarPalette.BrandStarlight))
    }
}

/**
 * Extracts a vibrant, pleasing ambient accent color from a track's local cover artwork
 * for the Now Playing pane's radial atmospheric glow.
 */
object DesktopArtworkGlowCache {
    private val cache = Collections.synchronizedMap(LinkedHashMap<String, Color>(64, 0.75f, true))

    fun get(path: String?): Color? = path?.let { cache[it] }

    suspend fun extractAccent(path: String?): Color? {
        if (path.isNullOrBlank()) return null
        cache[path]?.let { return it }
        return withContext(Dispatchers.IO) {
            try {
                val f = File(path)
                if (!f.exists() || !f.isFile) return@withContext null
                val img = ImageIO.read(f) ?: return@withContext null
                try {
                    val stepX = (img.width / 16).coerceAtLeast(1)
                    val stepY = (img.height / 16).coerceAtLeast(1)

                    var rSum = 0.0
                    var gSum = 0.0
                    var bSum = 0.0
                    var weightSum = 0.0
                    val hsb = FloatArray(3)

                    var y = 0
                    while (y < img.height) {
                        var x = 0
                        while (x < img.width) {
                            val rgb = img.getRGB(x, y)
                            val r = (rgb shr 16) and 0xFF
                            val g = (rgb shr 8) and 0xFF
                            val b = rgb and 0xFF
                            java.awt.Color.RGBtoHSB(r, g, b, hsb)
                            val sat = hsb[1]
                            val bri = hsb[2]
                            // Favor colorful, mid-to-bright pixels (ignore pure black/white margins)
                            if (bri in 0.18f..0.95f) {
                                val weight = 0.2 + (sat * sat * 3.0)
                                rSum += r * weight
                                gSum += g * weight
                                bSum += b * weight
                                weightSum += weight
                            }
                            x += stepX
                        }
                        y += stepY
                    }

                    if (weightSum <= 0.0) return@withContext null
                    val avgR = (rSum / weightSum).toInt().coerceIn(0, 255)
                    val avgG = (gSum / weightSum).toInt().coerceIn(0, 255)
                    val avgB = (bSum / weightSum).toInt().coerceIn(0, 255)

                    // Boost saturation slightly so the ambient glow feels lush without washing out text
                    java.awt.Color.RGBtoHSB(avgR, avgG, avgB, hsb)
                    val boosted = java.awt.Color.HSBtoRGB(
                        hsb[0],
                        (hsb[1] * 1.15f).coerceIn(0.32f, 0.85f),
                        hsb[2].coerceIn(0.45f, 0.82f)
                    )
                    val result = Color(
                        red = ((boosted shr 16) and 0xFF) / 255f,
                        green = ((boosted shr 8) and 0xFF) / 255f,
                        blue = (boosted and 0xFF) / 255f,
                        alpha = 1f
                    )
                    cache[path] = result
                    result
                } finally {
                    img.flush()
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}
