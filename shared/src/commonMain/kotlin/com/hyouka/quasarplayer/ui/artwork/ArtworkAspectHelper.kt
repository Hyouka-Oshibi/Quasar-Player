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
 * Shared aspect-ratio & letterbox/pillarbox-trimming math used by Desktop and Android
 * Playing screens so vertical, square, and horizontal artwork look consistent
 * everywhere without causing layout jumps.
 */
object ArtworkAspectHelper {
    const val MIN_ADAPTIVE_RATIO = 0.70f // Tall portrait (~7:10 / 3:4)
    const val MAX_ADAPTIVE_RATIO = 1.78f // Widescreen 16:9

    private const val NEAR_SQUARE_MIN = 0.94f
    private const val NEAR_SQUARE_MAX = 1.06f
    private const val BLACK_CHANNEL_THRESHOLD = 24
    private const val UNIFORM_EDGE_TOLERANCE = 24
    private const val OPPOSITE_EDGE_TOLERANCE = 36
    private const val MIN_ALPHA = 200
    private const val SAMPLE_POINTS = 18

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
     * Fast two-pass edge scanner that detects symmetric letterbox and pillarbox bars:
     * - Pass 1 trims top & bottom horizontal bars (e.g. 4:3 YouTube hqdefault 480x360 -> 480x270,
     *   or square art centered inside a vertical 9:16 frame).
     * - Pass 2 scans inside the vertically trimmed region to trim left & right vertical pillarboxes
     *   (e.g. YouTube Topic 16:9 1280x720 or double-boxed 480x360 with a centered square cover
     *   surrounded by black, dark-gray, white, or solid-color side bars).
     */
    fun detectLetterboxCrop(
        width: Int,
        height: Int,
        sampleArgb: (x: Int, y: Int) -> Int
    ): ArtworkCropBounds {
        val full = ArtworkCropBounds(0, 0, width, height)
        if (width < 48 || height < 48) return full

        val origRatio = width.toFloat() / height.toFloat()
        val origIsNearSquare = origRatio in NEAR_SQUARE_MIN..NEAR_SQUARE_MAX

        fun alphaOf(argb: Int) = (argb ushr 24) and 0xFF
        fun redOf(argb: Int) = (argb ushr 16) and 0xFF
        fun greenOf(argb: Int) = (argb ushr 8) and 0xFF
        fun blueOf(argb: Int) = argb and 0xFF

        fun isNearBlack(r: Int, g: Int, b: Int): Boolean =
            max(r, max(g, b)) <= BLACK_CHANNEL_THRESHOLD

        fun maxDiff(argb: Int, refR: Int, refG: Int, refB: Int): Int {
            if (alphaOf(argb) < MIN_ALPHA) return 255
            return max(
                abs(redOf(argb) - refR),
                max(abs(greenOf(argb) - refG), abs(blueOf(argb) - refB))
            )
        }

        // Compute median RGB of a 1D sample array along a row or column; returns null if translucent or non-uniform
        fun measureUniformColor(samples: IntArray): Triple<Int, Int, Int>? {
            val rs = IntArray(samples.size)
            val gs = IntArray(samples.size)
            val bs = IntArray(samples.size)
            for (i in samples.indices) {
                val p = samples[i]
                if (alphaOf(p) < MIN_ALPHA) return null
                rs[i] = redOf(p)
                gs[i] = greenOf(p)
                bs[i] = blueOf(p)
            }
            rs.sort(); gs.sort(); bs.sort()
            val mid = samples.size / 2
            val refR = rs[mid]; val refG = gs[mid]; val refB = bs[mid]
            var matching = 0
            for (p in samples) {
                if (maxDiff(p, refR, refG, refB) <= UNIFORM_EDGE_TOLERANCE) matching++
            }
            // At least 90% of samples on the outer edge must share the same solid color
            return if (matching * 10 >= samples.size * 9) Triple(refR, refG, refB) else null
        }

        fun sampleRow(y: Int, minX: Int, maxX: Int): IntArray {
            val span = (maxX - minX).coerceAtLeast(1)
            val margin = (span * 0.08f).roundToInt().coerceAtLeast(1)
            val start = (minX + margin).coerceIn(0, width - 1)
            val end = (maxX - margin).coerceIn(start, width - 1)
            val usable = (end - start).coerceAtLeast(1)
            return IntArray(SAMPLE_POINTS) { i ->
                val x = start + (usable * i) / (SAMPLE_POINTS - 1).coerceAtLeast(1)
                sampleArgb(x.coerceIn(0, width - 1), y.coerceIn(0, height - 1))
            }
        }

        fun sampleCol(x: Int, minY: Int, maxY: Int): IntArray {
            val span = (maxY - minY).coerceAtLeast(1)
            val margin = (span * 0.08f).roundToInt().coerceAtLeast(1)
            val start = (minY + margin).coerceIn(0, height - 1)
            val end = (maxY - margin).coerceIn(start, height - 1)
            val usable = (end - start).coerceAtLeast(1)
            return IntArray(SAMPLE_POINTS) { i ->
                val y = start + (usable * i) / (SAMPLE_POINTS - 1).coerceAtLeast(1)
                sampleArgb(x.coerceIn(0, width - 1), y.coerceIn(0, height - 1))
            }
        }

        fun matchesBar(samples: IntArray, ref: Triple<Int, Int, Int>): Boolean {
            var matching = 0
            for (p in samples) {
                if (maxDiff(p, ref.first, ref.second, ref.third) <= UNIFORM_EDGE_TOLERANCE) {
                    matching++
                }
            }
            // Tolerate up to ~11% JPEG edge noise / corner watermark pixels
            return matching * 9 >= samples.size * 8
        }

        fun edgesCompatible(a: Triple<Int, Int, Int>, b: Triple<Int, Int, Int>): Boolean {
            return max(
                abs(a.first - b.first),
                max(abs(a.second - b.second), abs(a.third - b.third))
            ) <= OPPOSITE_EDGE_TOLERANCE
        }

        // --- Pass 1: Symmetric Top & Bottom horizontal bars ---
        var cropTop = 0
        var cropBottom = 0
        val topEdgeRef = measureUniformColor(sampleRow(1.coerceAtMost(height - 1), 0, width - 1))
        val bottomEdgeRef = measureUniformColor(sampleRow((height - 2).coerceAtLeast(0), 0, width - 1))
        if (topEdgeRef != null && bottomEdgeRef != null && edgesCompatible(topEdgeRef, bottomEdgeRef)) {
            val bothBlack = isNearBlack(topEdgeRef.first, topEdgeRef.second, topEdgeRef.third) &&
                isNearBlack(bottomEdgeRef.first, bottomEdgeRef.second, bottomEdgeRef.third)
            // On already-square art, only trim pure-black letterboxes (never colored vinyl borders)
            if (!origIsNearSquare || bothBlack) {
                val maxTrimY = (height * 0.28f).roundToInt()
                var t = 0
                while (t < maxTrimY && matchesBar(sampleRow(t, 0, width - 1), topEdgeRef)) t++
                var b = 0
                while (b < maxTrimY && matchesBar(sampleRow(height - 1 - b, 0, width - 1), bottomEdgeRef)) b++

                val minBarY = (height * 0.04f).roundToInt().coerceAtLeast(2)
                val symToleranceY = max(4f, max(t, b) * 0.35f)
                if (t >= minBarY && b >= minBarY &&
                    abs(t - b) <= symToleranceY &&
                    (t + b) <= height * 0.56f
                ) {
                    cropTop = t
                    cropBottom = b
                }
            }
        }

        val innerTop = cropTop
        val innerBottom = (height - 1 - cropBottom).coerceAtLeast(innerTop)
        val innerH = innerBottom - innerTop + 1

        // --- Pass 2: Symmetric Left & Right vertical pillarboxes inside [innerTop..innerBottom] ---
        var cropLeft = 0
        var cropRight = 0
        val afterVRatio = width.toFloat() / innerH.toFloat()
        val afterVIsNearSquare = afterVRatio in NEAR_SQUARE_MIN..NEAR_SQUARE_MAX
        val leftEdgeRef = measureUniformColor(sampleCol(1.coerceAtMost(width - 1), innerTop, innerBottom))
        val rightEdgeRef = measureUniformColor(sampleCol((width - 2).coerceAtLeast(0), innerTop, innerBottom))
        if (leftEdgeRef != null && rightEdgeRef != null && edgesCompatible(leftEdgeRef, rightEdgeRef)) {
            val bothBlack = isNearBlack(leftEdgeRef.first, leftEdgeRef.second, leftEdgeRef.third) &&
                isNearBlack(rightEdgeRef.first, rightEdgeRef.second, rightEdgeRef.third)
            // On already-square art, only trim pure-black pillarboxes; on wide frames (e.g. 16:9 Topic tracks),
            // also trim solid dark-gray, white, or colored pillarboxes framing a centered square cover.
            if (!afterVIsNearSquare || bothBlack) {
                val maxTrimX = (width * 0.30f).roundToInt()
                var l = 0
                while (l < maxTrimX && matchesBar(sampleCol(l, innerTop, innerBottom), leftEdgeRef)) l++
                var r = 0
                while (r < maxTrimX && matchesBar(sampleCol(width - 1 - r, innerTop, innerBottom), rightEdgeRef)) r++

                val minBarX = (width * 0.04f).roundToInt().coerceAtLeast(2)
                val symToleranceX = max(4f, max(l, r) * 0.35f)
                if (l >= minBarX && r >= minBarX &&
                    abs(l - r) <= symToleranceX &&
                    (l + r) <= width * 0.58f
                ) {
                    cropLeft = l
                    cropRight = r
                }
            }
        }

        val newW = width - cropLeft - cropRight
        val newH = height - cropTop - cropBottom
        if (cropLeft == 0 && cropTop == 0 && cropRight == 0 && cropBottom == 0) return full
        if (newW < width * 0.40f || newH < height * 0.42f) return full

        // Guard against trimming a completely solid/monochrome cover: verify inner artwork differs from trimmed bar color
        val barRef = when {
            cropLeft > 0 && leftEdgeRef != null -> leftEdgeRef
            cropTop > 0 && topEdgeRef != null -> topEdgeRef
            else -> Triple(0, 0, 0)
        }
        val cx = cropLeft + newW / 2
        val cy = cropTop + newH / 2
        val sampleOffsets = listOf(
            0 to 0,
            -newW / 4 to 0, newW / 4 to 0,
            0 to -newH / 4, 0 to newH / 4,
            -newW / 4 to -newH / 4, newW / 4 to newH / 4
        )
        val hasDistinctInnerContent = sampleOffsets.any { (dx, dy) ->
            val p = sampleArgb(
                (cx + dx).coerceIn(cropLeft, cropLeft + newW - 1),
                (cy + dy).coerceIn(cropTop, cropTop + newH - 1)
            )
            maxDiff(p, barRef.first, barRef.second, barRef.third) > UNIFORM_EDGE_TOLERANCE
        }
        if (!hasDistinctInnerContent) return full

        return ArtworkCropBounds(cropLeft, cropTop, newW, newH)
    }
}
