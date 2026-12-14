package com.hyouka.quasarplayer

import com.hyouka.quasarplayer.ui.settings.AppUpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateCheckerTest {

    @Test
    fun isNewerVersion_handlesSemverAndVPrefix() {
        assertTrue(AppUpdateChecker.isNewerVersion("0.9.4", "0.9.3"))
        assertTrue(AppUpdateChecker.isNewerVersion("v0.10.0", "0.9.3"))
        assertTrue(AppUpdateChecker.isNewerVersion("1.0.0", "0.9.9"))
        assertFalse(AppUpdateChecker.isNewerVersion("0.9.3", "0.9.3"))
        assertFalse(AppUpdateChecker.isNewerVersion("v0.9.3", "0.9.3"))
        assertFalse(AppUpdateChecker.isNewerVersion("0.9.2", "0.9.3"))
        assertFalse(AppUpdateChecker.isNewerVersion("0.9.3-beta", "0.9.3"))
    }

    @Test
    fun normalizeVersionDisplay_prefixesVOnce() {
        assertEquals("v0.9.3", AppUpdateChecker.normalizeVersionDisplay("0.9.3"))
        assertEquals("v0.9.3", AppUpdateChecker.normalizeVersionDisplay("v0.9.3"))
        assertEquals("v0.9.3", AppUpdateChecker.normalizeVersionDisplay("V0.9.3"))
    }

    @Test
    fun parseReleaseJson_extractsTagNotesAndApkUrl() {
        val json = """
            {
              "tag_name": "0.9.4",
              "name": "Quasar Player 0.9.4",
              "body": "- Added playlist sharing\n- Bug fixes",
              "html_url": "https://github.com/Hyouka-Oshibi/QuasarPlayer/releases/tag/0.9.4",
              "assets": [
                {
                  "name": "checksums.txt",
                  "browser_download_url": "https://example.com/checksums.txt"
                },
                {
                  "name": "QuasarPlayer.0.9.4.apk",
                  "browser_download_url": "https://github.com/Hyouka-Oshibi/QuasarPlayer/releases/download/0.9.4/QuasarPlayer.0.9.4.apk"
                }
              ]
            }
        """.trimIndent()

        val release = AppUpdateChecker.parseReleaseJson(json)
        assertNotNull(release)
        assertEquals("0.9.4", release!!.tagName)
        assertEquals("Quasar Player 0.9.4", release.releaseName)
        assertEquals("- Added playlist sharing\n- Bug fixes", release.releaseNotes)
        assertEquals(
            "https://github.com/Hyouka-Oshibi/QuasarPlayer/releases/download/0.9.4/QuasarPlayer.0.9.4.apk",
            release.apkDownloadUrl
        )
    }

    @Test
    fun parseReleaseJson_withoutApkAssetReturnsNullApkUrl() {
        val json = """
            {
              "tag_name": "v1.0.0",
              "html_url": "https://github.com/Hyouka-Oshibi/QuasarPlayer/releases/tag/v1.0.0",
              "assets": []
            }
        """.trimIndent()

        val release = AppUpdateChecker.parseReleaseJson(json)
        assertNotNull(release)
        assertNull(release!!.apkDownloadUrl)
    }

    @Test
    fun parseReleaseJson_selectsMatchingEditionApk() {
        val json = """
            {
              "tag_name": "0.10.6",
              "name": "Quasar Player 0.10.6",
              "body": "Bare and Full editions",
              "html_url": "https://github.com/Hyouka-Oshibi/Quasar-Player/releases/tag/0.10.6",
              "assets": [
                {
                  "name": "QuasarPlayer-bare.0.10.6.apk",
                  "browser_download_url": "https://example.com/QuasarPlayer-bare.0.10.6.apk"
                },
                {
                  "name": "QuasarPlayer.0.10.6.apk",
                  "browser_download_url": "https://example.com/QuasarPlayer.0.10.6.apk"
                }
              ]
            }
        """.trimIndent()

        val bare = AppUpdateChecker.parseReleaseJson(json, preferBareApk = true)
        val full = AppUpdateChecker.parseReleaseJson(json, preferBareApk = false)
        assertEquals("https://example.com/QuasarPlayer-bare.0.10.6.apk", bare?.apkDownloadUrl)
        assertEquals("https://example.com/QuasarPlayer.0.10.6.apk", full?.apkDownloadUrl)
    }
}
