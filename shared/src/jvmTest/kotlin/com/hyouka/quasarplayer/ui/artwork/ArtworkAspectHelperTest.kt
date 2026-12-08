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
    fun detectLetterboxCropTrimsYoutubeTopicSquareInWideFrame() {
        // 1280x720 Topic video: 720x720 square album cover centered inside dark-gray pillarboxes
        val w = 1280
        val h = 720
        val side = 280
        val crop = ArtworkAspectHelper.detectLetterboxCrop(w, h) { x, _ ->
            if (x < side || x >= w - side) 0xFF20222A.toInt() else 0xFFE86A92.toInt()
        }
        assertEquals(side, crop.left)
        assertEquals(0, crop.top)
        assertEquals(720, crop.width)
        assertEquals(720, crop.height)
    }

    @Test
    fun detectLetterboxCropTrimsDoubleBoxedYoutubeTopicHqDefault() {
        // 480x360 hqdefault.jpg of a YouTube Topic track:
        // 45px black top/bottom bars + 105px solid-color side pillarboxes -> 270x270 square!
        val w = 480
        val h = 360
        val topBar = 45
        val sideBar = 105
        val crop = ArtworkAspectHelper.detectLetterboxCrop(w, h) { x, y ->
            when {
                y < topBar || y >= h - topBar -> 0xFF000000.toInt()
                x < sideBar || x >= w - sideBar -> 0xFF1E1E2E.toInt()
                else -> 0xFF89B4FA.toInt()
            }
        }
        assertEquals(sideBar, crop.left)
        assertEquals(topBar, crop.top)
        assertEquals(270, crop.width)
        assertEquals(270, crop.height)
    }

    @Test
    fun detectLetterboxCropPreservesSquareAlbumWithColoredBorder() {
        val w = 500
        val h = 500
        val border = 40
        val crop = ArtworkAspectHelper.detectLetterboxCrop(w, h) { x, y ->
            if (x < border || x >= w - border || y < border || y >= h - border) {
                0xFFF5F5F5.toInt()
            } else {
                0xFF3344AA.toInt()
            }
        }
        assertEquals(0, crop.left)
        assertEquals(0, crop.top)
        assertEquals(500, crop.width)
        assertEquals(500, crop.height)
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
