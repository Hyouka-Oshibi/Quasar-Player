package com.hyouka.quasarplayer.desktop.ui

import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage

/**
 * Renders the exact Quasar Player vector icon (matching Android's ic_launcher_foreground/background)
 * at crisp multi-resolution sizes for the Desktop title bar, taskbar, and Alt-Tab switcher.
 */
object QuasarDesktopIcon {

    fun render(size: Int): BufferedImage {
        val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)

            val scale = size / 108.0
            g.scale(scale, scale)

            // Rounded dark purple icon plate (#2B1150)
            g.color = Color(0x2B, 0x11, 0x50)
            g.fill(RoundRectangle2D.Double(4.0, 4.0, 100.0, 100.0, 24.0, 24.0))

            // Slightly zoom the foreground graphic so it fills desktop icons boldly
            val fgTransform = AffineTransform(g.transform)
            g.translate(54.0, 54.0)
            g.scale(1.18, 1.18)
            g.translate(-54.0, -54.0)

            // Tilted accretion ring (-20 deg, #8B5CF6)
            val ringSave = g.transform
            g.rotate(Math.toRadians(-20.0), 54.0, 54.0)
            g.color = Color(0x8B, 0x5C, 0xF6)
            g.stroke = BasicStroke(2.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(Ellipse2D.Double(54.0 - 33.75, 54.0 - 12.15, 67.5, 24.3))
            g.transform = ringSave

            // Outer 4-point star glow (#8B5CF6)
            val outerStar = Path2D.Double().apply {
                moveTo(54.0, 33.3)
                lineTo(59.85, 48.15)
                lineTo(74.7, 54.0)
                lineTo(59.85, 59.85)
                lineTo(54.0, 74.7)
                lineTo(48.15, 59.85)
                lineTo(33.3, 54.0)
                lineTo(48.15, 48.15)
                closePath()
            }
            g.color = Color(0x8B, 0x5C, 0xF6)
            g.fill(outerStar)

            // Inner bright star core (#F1E9FF)
            val innerStar = Path2D.Double().apply {
                moveTo(54.0, 42.3)
                lineTo(57.15, 50.85)
                lineTo(65.7, 54.0)
                lineTo(57.15, 57.15)
                lineTo(54.0, 65.7)
                lineTo(50.85, 57.15)
                lineTo(42.3, 54.0)
                lineTo(50.85, 50.85)
                closePath()
            }
            g.color = Color(0xF1, 0xE9, 0xFF)
            g.fill(innerStar)

            g.transform = fgTransform
        } finally {
            g.dispose()
        }
        return img
    }

    fun multiResolutionIcons(): List<BufferedImage> =
        listOf(16, 24, 32, 48, 64, 128, 256).map { render(it) }

    fun bitmapPainter(): BitmapPainter =
        BitmapPainter(render(256).toComposeImageBitmap())
}
