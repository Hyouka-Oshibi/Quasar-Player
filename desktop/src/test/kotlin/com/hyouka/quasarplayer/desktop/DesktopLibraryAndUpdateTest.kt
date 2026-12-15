package com.hyouka.quasarplayer.desktop

import com.hyouka.quasarplayer.data.Playlist
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DesktopLibraryAndUpdateTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun stableTrackIdIsDeterministicAndCaseInsensitive() {
        val id1 = DesktopLibraryRepository.generateStableIdFromName("Song Title [testVideo01].opus")
        val id2 = DesktopLibraryRepository.generateStableIdFromName("  song title [testvideo01].opus ")
        assertEquals(12, id1.length)
        assertEquals(id1, id2)
    }

    @Test
    fun playlistM3uRoundTripPreservesAuthorNotePinningAndOrder() {
        val dataDir = tempFolder.newFolder("data")
        val musicDir = tempFolder.newFolder("music")
        val settings = DesktopSettingsRepository(File(dataDir, "settings.json"))
        settings.setMusicFolder(musicDir.absolutePath)
        val tools = DesktopToolManager(File(dataDir, "bin"))
        val repo = DesktopLibraryRepository(settings, tools)

        val pl = Playlist(
            name = "Late Night Vibes",
            created = System.currentTimeMillis(),
            trackIds = mutableListOf("aaaaaaaaaaaa", "bbbbbbbbbbbb", "cccccccccccc"),
            author = "Hyouka",
            note = "Chill synthwave set"
        )
        repo.savePlaylist(pl)
        repo.setPlaylistPinned(pl.name, true)

        val loaded = repo.listPlaylists()
        assertEquals(1, loaded.size)
        val first = loaded.first()
        assertEquals("Late Night Vibes", first.name)
        assertEquals("Hyouka", first.author)
        assertEquals("Chill synthwave set", first.note)
        assertTrue(first.isPinned)
        assertEquals(listOf("aaaaaaaaaaaa", "bbbbbbbbbbbb", "cccccccccccc"), first.trackIds)
    }

    @Test
    fun semverComparisonWorksForDesktopReleases() {
        assertTrue(DesktopUpdateChecker.isRemoteNewer("0.10.0", "v0.10.1"))
        assertTrue(DesktopUpdateChecker.isRemoteNewer("0.10.0", "1.0.0"))
        assertFalse(DesktopUpdateChecker.isRemoteNewer("0.10.0", "0.10.0"))
        assertFalse(DesktopUpdateChecker.isRemoteNewer("0.10.0", "0.9.7"))
    }

    @Test
    fun updaterSelectsCorrectInstallerAssetPerOs() {
        val assets = listOf(
            DesktopReleaseAsset("QuasarPlayer-v0.10.0.apk", "https://example.com/a.apk", 10),
            DesktopReleaseAsset("QuasarPlayer-v0.10.0-windows-x64.msi", "https://example.com/w.msi", 20),
            DesktopReleaseAsset("QuasarPlayer-v0.10.0-macos-arm64.dmg", "https://example.com/ma.dmg", 30),
            DesktopReleaseAsset("QuasarPlayer-v0.10.0-macos-x64.dmg", "https://example.com/mx.dmg", 30),
            DesktopReleaseAsset("QuasarPlayer-v0.10.0-linux-x64.deb", "https://example.com/l.deb", 40)
        )
        assertEquals(
            "QuasarPlayer-v0.10.0-windows-x64.msi",
            DesktopUpdateChecker.selectAssetForCurrentOs(assets, "Windows 11", "amd64")?.name
        )
        assertEquals(
            "QuasarPlayer-v0.10.0-macos-arm64.dmg",
            DesktopUpdateChecker.selectAssetForCurrentOs(assets, "Mac OS X", "aarch64")?.name
        )
        assertEquals(
            "QuasarPlayer-v0.10.0-macos-x64.dmg",
            DesktopUpdateChecker.selectAssetForCurrentOs(assets, "Mac OS X", "x86_64")?.name
        )
        assertEquals(
            "QuasarPlayer-v0.10.0-linux-x64.deb",
            DesktopUpdateChecker.selectAssetForCurrentOs(assets, "Linux", "amd64")?.name
        )
    }

    @Test
    fun toolVersionComparisonHandlesFfmpegAndYtDlpStrings() {
        assertEquals("9.1", DesktopToolManager.extractDottedVersion("9.1-essentials_build-www.gyan.dev"))
        assertEquals("7.1.1", DesktopToolManager.extractDottedVersion("n7.1.1-2-g123456"))
        assertEquals("2026.12.12", DesktopToolManager.extractDottedVersion("2026.12.12"))

        assertFalse(DesktopToolManager.isRemoteVersionNewer("9.1-essentials_build-www.gyan.dev", "9.1"))
        assertFalse(DesktopToolManager.isRemoteVersionNewer("9.1.0", "9.1"))
        assertTrue(DesktopToolManager.isRemoteVersionNewer("9.1-essentials_build-www.gyan.dev", "9.1.1"))
        assertTrue(DesktopToolManager.isRemoteVersionNewer("7.1.1", "9.1"))
        assertFalse(DesktopToolManager.isRemoteVersionNewer("9.1", "7.1.1"))

        assertTrue(DesktopToolManager.isRemoteVersionNewer("2026.12.06", "2026.12.12"))
        assertFalse(DesktopToolManager.isRemoteVersionNewer("2026.12.12", "2026.12.12"))
        assertFalse(DesktopToolManager.isRemoteVersionNewer("2026.12.12", "2026.12.06"))
    }

    @Test
    fun managedYtDlpRemovalDeletesManagedBinary() = kotlinx.coroutines.runBlocking {
        val binDir = tempFolder.newFolder("managed-bin")
        val manager = DesktopToolManager(binDir)
        val exeName = if (manager.os == DesktopOs.WINDOWS) "yt-dlp.exe" else "yt-dlp"
        val fakeYtDlp = File(binDir, exeName)
        fakeYtDlp.writeText("stub")

        val before = manager.refreshStatus()
        assertTrue(before.isYtDlpManaged)

        val removeRes = manager.removeYtDlp()
        assertTrue(removeRes.isSuccess)
        assertFalse(fakeYtDlp.exists())
        assertFalse(manager.status.value.isYtDlpManaged)
    }

    @Test
    fun windowsUpdateContextNormalizesInstallDirAndBuildsSilentUpgradeScript() {
        assertEquals(
            "C:\\Users\\Hyouka\\AppData\\Local\\Quasar Player",
            DesktopUpdateChecker.normalizeWindowsDirPath("  \"C:\\Users\\Hyouka\\AppData\\Local\\Quasar Player\\\"  ")
        )
        assertEquals("C:\\", DesktopUpdateChecker.normalizeWindowsDirPath("C:\\"))
        assertNull(DesktopUpdateChecker.normalizeWindowsDirPath("   "))

        val fromJpackage = DesktopUpdateChecker.detectWindowsInstallContext(
            jpackageAppPath = "D:\\Apps\\Quasar Player\\Quasar Player.exe",
            localAppData = null,
            registryLookup = { null }
        )
        assertEquals("D:\\Apps\\Quasar Player", fromJpackage.installDir)
        assertEquals("D:\\Apps\\Quasar Player\\Quasar Player.exe", fromJpackage.executablePath)

        val fromRegistry = DesktopUpdateChecker.detectWindowsInstallContext(
            jpackageAppPath = null,
            localAppData = null,
            registryLookup = { "E:\\Music\\Quasar Player\\" }
        )
        assertEquals("E:\\Music\\Quasar Player", fromRegistry.installDir)
        assertEquals("E:\\Music\\Quasar Player\\Quasar Player.exe", fromRegistry.executablePath)

        val script = DesktopUpdateChecker.buildWindowsMsiUpdaterScript(
            msiPath = "C:\\Users\\O'Brien\\.quasarplayer\\updates\\QuasarPlayer-0.10.7-windows-x64.msi",
            appPid = 4242L,
            installDir = "D:\\Apps\\O'Brien's Quasar\\",
            executablePath = "D:\\Apps\\O'Brien's Quasar\\Quasar Player.exe"
        )
        assertTrue(script.contains("\$appPid = 4242"))
        assertTrue(script.contains("C:\\Users\\O''Brien\\.quasarplayer\\updates\\QuasarPlayer-0.10.7-windows-x64.msi"))
        assertTrue(script.contains("D:\\Apps\\O''Brien''s Quasar"))
        assertTrue(script.contains("'/qb!'"))
        assertTrue(script.contains("'QUASAR_APP_UPDATE=1'"))
        assertTrue(script.contains("INSTALLDIR="))
        assertTrue(script.contains("WaitForExit(15000)"))
    }

    @Test
    fun settingsPersistsLastImportDirectoryAndPickerResolvesStartDir() {
        val dataDir = tempFolder.newFolder("picker-data")
        val csvDir = tempFolder.newFolder("csv-playlists")
        val csvFile = File(csvDir, "favorites.csv").apply { writeText("Track Name,Artist Name\nSong,Artist\n") }

        val settingsFile = File(dataDir, "settings.json")
        val repo1 = DesktopSettingsRepository(settingsFile)
        repo1.setLastImportDirectory(csvDir.absolutePath)

        val repo2 = DesktopSettingsRepository(settingsFile)
        assertEquals(csvDir.absolutePath, repo2.current.lastImportDirectory)

        assertEquals(csvDir, DesktopNativeFilePicker.resolveStartDirectory(csvDir.absolutePath))
        assertEquals(csvDir, DesktopNativeFilePicker.resolveStartDirectory(csvFile.absolutePath))
        assertEquals(csvDir, DesktopNativeFilePicker.resolveStartDirectory("Z:\\nonexistent\\path", csvDir.absolutePath))
    }

    @Test
    fun playlistImporterStacksImportsAndPreservesReportsAndNotifiesMissingTools() = kotlinx.coroutines.runBlocking {
        val dataDir = tempFolder.newFolder("imp-data")
        val musicDir = tempFolder.newFolder("imp-music")
        val settings = DesktopSettingsRepository(File(dataDir, "settings.json"))
        settings.setMusicFolder(musicDir.absolutePath)
        val emptyBin = tempFolder.newFolder("imp-empty-bin")
        val toolManager = DesktopToolManager(emptyBin)
        val libraryRepo = DesktopLibraryRepository(settings, toolManager)
        val extractor = DesktopSourceExtractor(toolManager)
        val downloader = DesktopDownloader(libraryRepo, toolManager)
        val importer = DesktopPlaylistImporter(libraryRepo, extractor, downloader, toolManager) {}

        val existingTrack = com.hyouka.quasarplayer.data.Track(
            id = "track0000001",
            uri = File(musicDir, "local.mp3").absolutePath,
            title = "Local Song",
            artist = "Artist",
            durationMs = 120_000L
        )
        val planLocalOnly = com.hyouka.quasarplayer.data.PlaylistImportPlan(
            playlistName = "First Local",
            slots = listOf(
                com.hyouka.quasarplayer.data.ImportTrackSlot.Matched(
                    item = com.hyouka.quasarplayer.data.SharedTrackItem.LocalFallback("Local Song", "Artist", 120),
                    existingTrack = existingTrack
                )
            )
        )
        val planNeedsDownload = com.hyouka.quasarplayer.data.PlaylistImportPlan(
            playlistName = "Second Online",
            slots = listOf(
                com.hyouka.quasarplayer.data.ImportTrackSlot.MissingDownloadable(
                    com.hyouka.quasarplayer.data.SharedTrackItem.SearchQuery("Missing Song", "Artist", 180)
                )
            )
        )

        importer.enqueueImports(
            listOf(
                Triple(planLocalOnly, "First Local", false),
                Triple(planNeedsDownload, "Second Online", true)
            )
        )

        // Wait up to 3s for both stacked imports to finish
        val deadline = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < deadline) {
            val st = importer.state.value
            if (!st.isImporting && st.queuedImports.isEmpty() && st.completedReports.size >= 2) break
            kotlinx.coroutines.delay(50)
        }

        val finalState = importer.state.value
        assertFalse(finalState.isImporting)
        assertTrue(finalState.queuedImports.isEmpty())
        assertEquals(2, finalState.completedReports.size)
        assertEquals("First Local", finalState.completedReports[0].playlistName)
        assertEquals(1, finalState.completedReports[0].importedEntries.size)
        assertEquals("Second Online", finalState.completedReports[1].playlistName)
        assertEquals(1, finalState.completedReports[1].skippedLocalEntries.size)

        // Verify missing-tool notification helper covers all combinations
        assertTrue(DesktopPlaylistImporter.missingToolsReason(hasYtDlp = false, hasFfmpeg = false)!!.contains("yt-dlp and ffmpeg"))
        assertTrue(DesktopPlaylistImporter.missingToolsReason(hasYtDlp = false, hasFfmpeg = true)!!.contains("yt-dlp"))
        assertTrue(DesktopPlaylistImporter.missingToolsReason(hasYtDlp = true, hasFfmpeg = false)!!.contains("ffmpeg"))
        assertNull(DesktopPlaylistImporter.missingToolsReason(hasYtDlp = true, hasFfmpeg = true))

        // Verify canonical deduplication keys normalize casing, punctuation, and trailing slashes
        assertEquals(
            DesktopPlaylistImporter.canonicalItemKey(com.hyouka.quasarplayer.data.SharedTrackItem.YouTube("AbC123_xyz")),
            DesktopPlaylistImporter.canonicalItemKey(com.hyouka.quasarplayer.data.SharedTrackItem.YouTube("abc123_xyz"))
        )
        assertEquals(
            DesktopPlaylistImporter.canonicalItemKey(com.hyouka.quasarplayer.data.SharedTrackItem.SearchQuery("My Song!", "The Artist", 180)),
            DesktopPlaylistImporter.canonicalItemKey(com.hyouka.quasarplayer.data.SharedTrackItem.SearchQuery("my song", "the artist", 182))
        )
        assertEquals(
            DesktopPlaylistImporter.canonicalItemKey(com.hyouka.quasarplayer.data.SharedTrackItem.DirectUrl("https://example.com/track/1/")),
            DesktopPlaylistImporter.canonicalItemKey(com.hyouka.quasarplayer.data.SharedTrackItem.DirectUrl("HTTPS://EXAMPLE.COM/track/1"))
        )
    }
}
