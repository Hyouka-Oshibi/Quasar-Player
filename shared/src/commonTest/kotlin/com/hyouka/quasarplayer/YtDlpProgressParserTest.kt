package com.hyouka.quasarplayer

import com.hyouka.quasarplayer.source.YtDlpProgressParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YtDlpProgressParserTest {

    @Test
    fun parsesStandardAndEtaUnknownAndIntegerDownloadLines() {
        val resolving = YtDlpProgressParser.parse("[youtube] dQw4w9WgXcQ: Downloading webpage", currentProgress = -1f)
        assertNotNull(resolving)
        assertEquals(-1f, resolving.progress)
        assertEquals("Resolving...", resolving.statusText)

        val etaUnknown = YtDlpProgressParser.parse(
            "[download]  12.5% of ~   3.45MiB at  500.00KiB/s ETA Unknown (frag 3/24)",
            currentProgress = -1f
        )
        assertNotNull(etaUnknown)
        assertEquals("12%", etaUnknown.statusText)
        assertTrue(etaUnknown.progress > 0.10f && etaUnknown.progress < 0.13f)

        val normal = YtDlpProgressParser.parse(
            "[download]  50.0% of    3.84MiB at    1.25MiB/s ETA 00:02",
            currentProgress = etaUnknown.progress
        )
        assertNotNull(normal)
        assertEquals("50%", normal.statusText)
        assertEquals(0.47f, normal.progress, 0.001f)

        val finished = YtDlpProgressParser.parse(
            "[download] 100% of    3.84MiB in 00:00:01 at 2.50MiB/s",
            currentProgress = normal.progress
        )
        assertNotNull(finished)
        assertEquals("100%", finished.statusText)
        assertEquals(0.94f, finished.progress, 0.001f)
    }

    @Test
    fun ignoresWrapperNegativeFallbackAndPreventsRegression() {
        val current = 0.50f
        assertNull(
            YtDlpProgressParser.parse(
                line = "[info] Writing video thumbnail to disk",
                currentProgress = current,
                fallbackPercent = -1f
            )
        )
        assertNull(
            YtDlpProgressParser.parse(
                line = "[download]  10.0% of 100KiB at 1MiB/s ETA 00:00",
                currentProgress = current
            )
        )
    }

    @Test
    fun parsesPostProcessingAndFfmpegHlsProgress() {
        val hls = YtDlpProgressParser.parse(
            line = "size=     512kB time=00:01:00.00 bitrate= 128.0kbits/s speed=12.3x",
            currentProgress = -1f,
            expectedDurationMs = 120_000L
        )
        assertNotNull(hls)
        assertEquals("50%", hls.statusText)
        assertEquals(0.47f, hls.progress, 0.001f)

        val post = YtDlpProgressParser.parse(
            line = "[ExtractAudio] Destination: track.opus",
            currentProgress = hls.progress
        )
        assertNotNull(post)
        assertEquals("Processing...", post.statusText)
        assertEquals(0.96f, post.progress, 0.001f)
    }
}
