package com.hyouka.quasarplayer.ui.artwork

import com.hyouka.quasarplayer.ui.settings.ArtworkAspectMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkAspectHelperTest {

    @Test
    fun computeDisplayAspectRatioHandlesVerticalSquareAndHorizontal() {
        assertEquals(1f, ArtworkAspectHelper.computeDisplayAspectRatio(500, 500, ArtworkAspectMode.ADAPTIVE), 0.001f)
        assertEquals(1f, ArtworkAspectHelper.computeDisplayAspectRatio(500, 515, ArtworkAspectMode.ADAPTIVE), 0.001f)
        assertEquals(
            16f / 9f,
            ArtworkAspectHelper.computeDisplayAspectRatio(1280, 720, ArtworkAspectMode.ADAPTIVE),
            0.01f
        )
        assertEquals(
            ArtworkAspectHelper.MIN_ADAPTIVE_RATIO,
            ArtworkAspectHelper.computeDisplayAspectRatio(720, 1280, ArtworkAspectMode.ADAPTIVE),
            0.001f
        )
        assertEquals(
            0.75f,
            ArtworkAspectHelper.computeDisplayAspectRatio(600, 800, ArtworkAspectMode.ADAPTIVE),
            0.001f
        )
        assertEquals(1f, ArtworkAspectHelper.computeDisplayAspectRatio(1280, 720, ArtworkAspectMode.SQUARE), 0.001f)
    }

    @Test
    fun detectLetterboxCropTrimsYoutubeHorizontalBlackBars() {
        val w = 480
        val h = 360
        val bar = 45
        val crop = ArtworkAspectHelper.detectLetterboxCrop(w, h) { _, y ->
            if (y < bar || y >= h - bar) 0xFF000000.toInt() else 0xFFCBA6F7.toInt()
        }
        assertEquals(0, crop.left)
        assertEquals(bar, crop.top)
        assertEquals(w, crop.width)
        assertEquals(270, crop.height)
    }

    @Test
    fun detectLetterboxCropPreservesAllBlackArtwork() {
        val crop = ArtworkAspectHelper.detectLetterboxCrop(400, 400) { _, _ ->
            0xFF000000.toInt()
        }
        assertEquals(0, crop.left)
        assertEquals(0, crop.top)
        assertEquals(400, crop.width)
        assertEquals(400, crop.height)
    }

    @Test
    fun fitBoxSizeNeverOverflowsBounds() {
        val (wWide, hWide) = ArtworkAspectHelper.fitBoxSize(400f, 300f, 16f / 9f)
        assertTrue(wWide <= 400.01f && hWide <= 300.01f)
        assertEquals(400f, wWide, 0.1f)

        val (wTall, hTall) = ArtworkAspectHelper.fitBoxSize(400f, 300f, 0.72f)
        assertTrue(wTall <= 400.01f && hTall <= 300.01f)
        assertEquals(300f, hTall, 0.1f)
    }
}
