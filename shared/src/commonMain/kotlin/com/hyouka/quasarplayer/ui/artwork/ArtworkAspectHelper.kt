package com.hyouka.quasarplayer.ui.artwork

import com.hyouka.quasarplayer.ui.settings.ArtworkAspectMode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

data class ArtworkCropBounds(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int
) {
    val isFullFrame: Boolean get() = left == 0 && top == 0
}

/**
 * Shared aspect-ratio & letterbox-trimming math used by Desktop and Android
 * Playing screens so vertical, square, and horizontal artwork look consistent
 * everywhere without causing layout jumps.
 */
object ArtworkAspectHelper {
    const val MIN_ADAPTIVE_RATIO = 0.70f // Tall portrait (~7:10 / 3:4)
    const val MAX_ADAPTIVE_RATIO = 1.78f // Widescreen 16:9

    private const val NEAR_SQUARE_MIN = 0.94f
    private const val NEAR_SQUARE_MAX = 1.06f
    private const val BLACK_CHANNEL_THRESHOLD = 18
    private const val MIN_ALPHA = 200
    private const val SAMPLE_POINTS = 16

    fun computeDisplayAspectRatio(
        width: Int,
        height: Int,
        mode: ArtworkAspectMode
    ): Float {
        if (mode == ArtworkAspectMode.SQUARE || width <= 0 || height <= 0) return 1f
        val raw = width.toFloat() / height.toFloat()
        if (raw in NEAR_SQUARE_MIN..NEAR_SQUARE_MAX) return 1f
        return raw.coerceIn(MIN_ADAPTIVE_RATIO, MAX_ADAPTIVE_RATIO)
    }

    /**
     * Fits a card of [aspectRatio] (width / height) inside a fixed bounding box
     * ([maxWidth] x [maxHeight]) without overflowing either axis.
     */
    fun fitBoxSize(
        maxWidth: Float,
        maxHeight: Float,
        aspectRatio: Float
    ): Pair<Float, Float> {
        if (maxWidth <= 0f || maxHeight <= 0f) return 0f to 0f
        val safeRatio = aspectRatio.coerceIn(MIN_ADAPTIVE_RATIO, MAX_ADAPTIVE_RATIO)
        val containerRatio = maxWidth / maxHeight
        return if (containerRatio > safeRatio) {
            val h = maxHeight
            val w = (h * safeRatio).coerceAtMost(maxWidth)
            w to h
        } else {
            val w = maxWidth
            val h = (w / safeRatio).coerceAtMost(maxHeight)
            w to h
        }
    }

    /**
     * Fast edge scanner that detects symmetric black letterbox/pillarbox bars
     * (commonly baked into 4:3 YouTube thumbnails). Returns full bounds when no
     * clear symmetric bars exist or when artwork itself is dark/solid black.
     */
    fun detectLetterboxCrop(
        width: Int,
        height: Int,
        sampleArgb: (x: Int, y: Int) -> Int
    ): ArtworkCropBounds {
        val full = ArtworkCropBounds(0, 0, width, height)
        if (width < 48 || height < 48) return full

        fun isDarkBarPixel(argb: Int): Boolean {
            val a = (argb ushr 24) and 0xFF
            if (a < MIN_ALPHA) return false
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            return max(r, max(g, b)) <= BLACK_CHANNEL_THRESHOLD
        }

        fun isDarkRow(y: Int): Boolean {
            val marginX = (width * 0.08f).roundToInt().coerceAtLeast(1)
            val usableW = (width - marginX * 2).coerceAtLeast(1)
            for (i in 0 until SAMPLE_POINTS) {
                val x = marginX + (usableW * i) / (SAMPLE_POINTS - 1).coerceAtLeast(1)
                if (!isDarkBarPixel(sampleArgb(x.coerceIn(0, width - 1), y))) return false
            }
            return true
        }

        fun isDarkCol(x: Int): Boolean {
            val marginY = (height * 0.08f).roundToInt().coerceAtLeast(1)
            val usableH = (height - marginY * 2).coerceAtLeast(1)
            for (i in 0 until SAMPLE_POINTS) {
                val y = marginY + (usableH * i) / (SAMPLE_POINTS - 1).coerceAtLeast(1)
                if (!isDarkBarPixel(sampleArgb(x, y.coerceIn(0, height - 1)))) return false
            }
            return true
        }

        val maxTrimY = (height * 0.24f).roundToInt()
        val maxTrimX = (width * 0.24f).roundToInt()

        var topTrim = 0
        while (topTrim < maxTrimY && isDarkRow(topTrim)) topTrim++

        var bottomTrim = 0
        while (bottomTrim < maxTrimY && isDarkRow(height - 1 - bottomTrim)) bottomTrim++

        var leftTrim = 0
        while (leftTrim < maxTrimX && isDarkCol(leftTrim)) leftTrim++

        var rightTrim = 0
        while (rightTrim < maxTrimX && isDarkCol(width - 1 - rightTrim)) rightTrim++

        val minBarY = (height * 0.04f).roundToInt().coerceAtLeast(2)
        val minBarX = (width * 0.04f).roundToInt().coerceAtLeast(2)

        val validVerticalBars = topTrim >= minBarY && bottomTrim >= minBarY &&
            abs(topTrim - bottomTrim) <= max(topTrim, bottomTrim) * 0.35f &&
            (topTrim + bottomTrim) <= height * 0.45f

        val validHorizontalBars = leftTrim >= minBarX && rightTrim >= minBarX &&
            abs(leftTrim - rightTrim) <= max(leftTrim, rightTrim) * 0.35f &&
            (leftTrim + rightTrim) <= width * 0.45f

        val finalTop = if (validVerticalBars) topTrim else 0
        val finalBottom = if (validVerticalBars) bottomTrim else 0
        val finalLeft = if (validHorizontalBars) leftTrim else 0
        val finalRight = if (validHorizontalBars) rightTrim else 0

        val newW = width - finalLeft - finalRight
        val newH = height - finalTop - finalBottom
        if (newW < width * 0.5f || newH < height * 0.5f) return full
        if (finalLeft == 0 && finalTop == 0 && finalRight == 0 && finalBottom == 0) return full

        // Guard against trimming an all-black cover: confirm the inner center isn't also pure black
        val cx = finalLeft + newW / 2
        val cy = finalTop + newH / 2
        val sampleOffsets = listOf(0 to 0, -newW / 5 to 0, newW / 5 to 0, 0 to -newH / 5, 0 to newH / 5)
        val hasVisibleContent = sampleOffsets.any { (dx, dy) ->
            !isDarkBarPixel(
                sampleArgb(
                    (cx + dx).coerceIn(finalLeft, finalLeft + newW - 1),
                    (cy + dy).coerceIn(finalTop, finalTop + newH - 1)
                )
            )
        }
        if (!hasVisibleContent) return full

        return ArtworkCropBounds(finalLeft, finalTop, newW, newH)
    }
}
