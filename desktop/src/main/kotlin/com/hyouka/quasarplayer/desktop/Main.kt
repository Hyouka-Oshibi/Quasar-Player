package com.hyouka.quasarplayer.desktop

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.hyouka.quasarplayer.data.Playlist
import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.hyouka.quasarplayer.data.SharedTrack
import com.hyouka.quasarplayer.data.SharedTrackItem
import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.desktop.ui.*
import com.hyouka.quasarplayer.sync.QuasarSyncEngine
import com.hyouka.quasarplayer.sync.SyncCommandAction
import com.hyouka.quasarplayer.sync.SyncHostBridge
import com.hyouka.quasarplayer.sync.SyncIdentity
import com.hyouka.quasarplayer.sync.SyncPlaybackSnapshot
import com.hyouka.quasarplayer.ui.settings.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Dimension
import java.awt.Frame
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent

private enum class DesktopTab(val label: String) {
    LIBRARY("Library"),
    SEARCH("Search"),
    PLAYING("Playing"),
    SYNC("Sync"),
    SETTINGS("Settings")
}

fun main() = application {
    val settingsRepository = remember { DesktopSettingsRepository() }
    val toolManager = remember { DesktopToolManager() }
    val libraryRepository = remember { DesktopLibraryRepository(settingsRepository, toolManager) }
    val sourceExtractor = remember { DesktopSourceExtractor(toolManager) }
    val downloader = remember { DesktopDownloader(libraryRepository, toolManager) }
    val audioPlayer = remember { DesktopAudioPlayer(settingsRepository, toolManager) }
    LaunchedEffect(toolManager, audioPlayer) {
        toolManager.onPrepareFfmpegReplacement = { audioPlayer.releaseFfmpegForUpdate() }
    }
    val syncEngine = remember {
        val platform = toolManager.os.name
        val initialId = settingsRepository.getOrCreateSyncIdentity(platform)
        QuasarSyncEngine(
            initialIdentity = initialId,
            bridge = object : SyncHostBridge {
                override fun getPlaybackSnapshot(): SyncPlaybackSnapshot {
                    val s = audioPlayer.state.value
                    return SyncPlaybackSnapshot(
                        isPlaying = s.isPlaying,
                        trackTitle = s.currentTrack?.title,
                        trackArtist = s.currentTrack?.artist,
                        positionMs = s.currentPositionMs,
                        durationMs = s.durationMs,
                        shuffleEnabled = s.shuffleModeEnabled,
                        repeatMode = s.repeatMode,
                        activePlaylistName = s.activePlaylistName
                    )
                }

                override fun executeCommand(action: SyncCommandAction) {
                    when (action) {
                        SyncCommandAction.SHUFFLE -> audioPlayer.toggleShuffle()
                        SyncCommandAction.PREVIOUS -> audioPlayer.skipToPrevious()
                        SyncCommandAction.PLAY_PAUSE -> audioPlayer.togglePlayPause()
                        SyncCommandAction.NEXT -> audioPlayer.skipToNext()
                        SyncCommandAction.REPEAT -> audioPlayer.cycleRepeatMode()
                        SyncCommandAction.PAUSE -> audioPlayer.pause()
                    }
                }

                override fun getLocalTracks(): List<Track> = libraryRepository.loadCachedIndex()
                override fun getLocalPlaylists(): List<Playlist> = libraryRepository.listPlaylists()
                override fun readTrackPurl(track: Track): String? = libraryRepository.readPurlFromTrack(track)
                override fun onIdentityChanged(identity: SyncIdentity) {
                    settingsRepository.saveSyncIdentity(identity)
                }
                override fun getSleepEnabled(): Boolean = settingsRepository.current.sleepModeEnabled
                override fun getSleepEndTimestampMs(): Long = settingsRepository.current.sleepModeEndTimestamp
                override fun applySyncedSleepState(enabled: Boolean, endTimestampMs: Long) {
                    settingsRepository.setSleepMode(enabled, endTimestampMs)
                }
            }
        )
    }

    LaunchedEffect(Unit) {
        syncEngine.start()
        var lastPair = settingsRepository.current.sleepModeEnabled to settingsRepository.current.sleepModeEndTimestamp
        settingsRepository.data.collect { s ->
            val curPair = s.sleepModeEnabled to s.sleepModeEndTimestamp
            if (curPair != lastPair) {
                lastPair = curPair
                syncEngine.notifyLocalSleepModeChanged(s.sleepModeEnabled, s.sleepModeEndTimestamp)
            }
        }
    }

    val initialSettings = remember { settingsRepository.current }
    val windowState = rememberWindowState(
        placement = if (initialSettings.windowMaximized) WindowPlacement.Maximized else WindowPlacement.Floating,
        size = DpSize(
            initialSettings.windowWidth.coerceAtLeast(430f).dp,
            initialSettings.windowHeight.coerceAtLeast(600f).dp
        ),
        position = WindowPosition(Alignment.Center)
    )
    val appIconPainter = remember { QuasarDesktopIcon.bitmapPainter() }
    val appIconImages = remember { QuasarDesktopIcon.multiResolutionIcons() }

    fun persistWindowState() {
        val isMax = windowState.placement == WindowPlacement.Maximized
        val w = if (!isMax) windowState.size.width.value else null
        val h = if (!isMax) windowState.size.height.value else null
        settingsRepository.setWindowState(w, h, isMax)
    }

    LaunchedEffect(windowState.size, windowState.placement) {
        delay(250L)
        persistWindowState()
    }

    Window(
        onCloseRequest = {
            persistWindowState()
            syncEngine.stop()
            audioPlayer.release()
            exitApplication()
        },
        state = windowState,
        title = "Quasar Player",
        icon = appIconPainter,
        onPreviewKeyEvent = { event ->
            if (event.type == KeyEventType.KeyDown && event.isCtrlPressed) {
                when (event.key) {
                    Key.DirectionRight -> {
                        audioPlayer.skipToNext()
                        true
                    }
                    Key.DirectionLeft -> {
                        audioPlayer.skipToPrevious()
                        true
                    }
                    Key.P -> {
                        audioPlayer.togglePlayPause()
                        true
                    }
                    else -> false
                }
            } else {
                false
            }
        }
    ) {
        LaunchedEffect(window) {
            window.minimumSize = Dimension(430, 600)
            window.iconImages = appIconImages
        }

        // Foreground-only gate: pause artwork decoding, letterbox cropping, glow & UI animations while minimized/hidden
        var isWindowForeground by remember { mutableStateOf(!windowState.isMinimized) }
        LaunchedEffect(windowState.isMinimized) {
            isWindowForeground = !windowState.isMinimized && window.isShowing
        }
        DisposableEffect(window) {
            fun syncForeground() {
                val iconified = (window.extendedState and Frame.ICONIFIED) != 0
                isWindowForeground = window.isShowing && !iconified && !windowState.isMinimized
            }
            val winListener = object : WindowAdapter() {
                override fun windowIconified(e: WindowEvent?) { isWindowForeground = false }
                override fun windowDeiconified(e: WindowEvent?) { syncForeground() }
                override fun windowActivated(e: WindowEvent?) { syncForeground() }
            }
            val compListener = object : ComponentAdapter() {
                override fun componentHidden(e: ComponentEvent?) { isWindowForeground = false }
                override fun componentShown(e: ComponentEvent?) { syncForeground() }
            }
            window.addWindowListener(winListener)
            window.addComponentListener(compListener)
            syncForeground()
            onDispose {
                window.removeWindowListener(winListener)
                window.removeComponentListener(compListener)
            }
        }

        LaunchedEffect(isWindowForeground) {
            audioPlayer.uiPositionUpdatesEnabled = isWindowForeground
            if (isWindowForeground) {
                audioPlayer.syncPositionNow()
            }
        }

        CompositionLocalProvider(LocalDesktopForeground provides isWindowForeground) {
            QuasarDesktopApp(
                window = window,
                settingsRepository = settingsRepository,
                toolManager = toolManager,
                libraryRepository = libraryRepository,
                sourceExtractor = sourceExtractor,
                downloader = downloader,
                audioPlayer = audioPlayer,
                syncEngine = syncEngine,
                onExitApplication = {
                    persistWindowState()
                    syncEngine.stop()
                    audioPlayer.release()
                    exitApplication()
                }
            )
        }
    }
}

@Composable
private fun QuasarDesktopApp(
    window: androidx.compose.ui.awt.ComposeWindow,
    settingsRepository: DesktopSettingsRepository,
    toolManager: DesktopToolManager,
    libraryRepository: DesktopLibraryRepository,
    sourceExtractor: DesktopSourceExtractor,
    downloader: DesktopDownloader,
    audioPlayer: DesktopAudioPlayer,
    syncEngine: QuasarSyncEngine,
    onExitApplication: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val settingsData by settingsRepository.data.collectAsState()
    val playerState by audioPlayer.state.collectAsState()
    val toolStatus by toolManager.status.collectAsState()
    val incomingInvites by syncEngine.incomingInvites.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    val selectedTheme = remember(settingsData.theme) {
        try { AppTheme.valueOf(settingsData.theme) } catch (_: Exception) { AppTheme.SYSTEM }
    }
    val systemDark = isSystemInDarkTheme()
    val darkTheme = when (selectedTheme) {
        AppTheme.LIGHT -> false
        AppTheme.DARK -> true
        AppTheme.SYSTEM -> systemDark
    }
    val colorScheme = if (darkTheme) QuasarDarkColorScheme else QuasarLightColorScheme

    LaunchedEffect(window, darkTheme, colorScheme) {
        DesktopWindowChrome.applyTitleBarTheme(
            window = window,
            darkTheme = darkTheme,
            captionColor = colorScheme.surfaceContainerLow,
            textColor = colorScheme.onSurface
        )
    }

    var tracks by remember { mutableStateOf(libraryRepository.loadCachedIndex()) }
    var playlists by remember { mutableStateOf(libraryRepository.listPlaylists()) }
    var isScanning by remember { mutableStateOf(false) }

    fun refreshFromCacheAndDisk() {
        tracks = libraryRepository.loadCachedIndex()
        playlists = libraryRepository.listPlaylists()
    }

    fun rescanLibrary() {
        scope.launch {
            isScanning = true
            val scanned = libraryRepository.scanLibrary()
            tracks = scanned
            playlists = withContext(Dispatchers.IO) { libraryRepository.listPlaylists() }
            isScanning = false
        }
    }

    val playlistImporter = remember {
        DesktopPlaylistImporter(
            libraryRepository = libraryRepository,
            sourceExtractor = sourceExtractor,
            downloader = downloader,
            toolManager = toolManager,
            onLibraryChanged = {
                scope.launch {
                    tracks = withContext(Dispatchers.IO) { libraryRepository.loadCachedIndex() }
                    playlists = withContext(Dispatchers.IO) { libraryRepository.listPlaylists() }
                }
            }
        )
    }
    val importState by playlistImporter.state.collectAsState()
    val activeDownloads by downloader.activeDownloads.collectAsState()
    var showActiveQueueDialog by remember { mutableStateOf(false) }

    var startupUpdateRelease by remember { mutableStateOf<DesktopReleaseInfo?>(null) }

    LaunchedEffect(Unit) {
        toolManager.refreshStatus()
        rescanLibrary()
        launch(Dispatchers.IO) {
            try {
                val res = DesktopUpdateChecker.checkLatestRelease()
                if (res is DesktopUpdateResult.UpdateAvailable &&
                    !res.release.tagName.equals(settingsRepository.current.skippedUpdateVersion, ignoreCase = true)
                ) {
                    startupUpdateRelease = res.release
                }
            } catch (_: Exception) {}
        }
    }

    fun showMessage(msg: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
        }
    }

    // Navigation & jump state
    var selectedTab by remember { mutableStateOf(DesktopTab.LIBRARY) }
    var libraryJump by remember { mutableStateOf<DesktopLibraryJump?>(null) }

    // Shared dialog states
    var renameTrackTarget by remember { mutableStateOf<Track?>(null) }
    var addToPlaylistTargets by remember { mutableStateOf<List<Track>?>(null) }
    var findInPlaylistsTarget by remember { mutableStateOf<Track?>(null) }
    var deleteTracksConfirm by remember { mutableStateOf<List<Track>?>(null) }
    var importDialogInitialText by remember { mutableStateOf<String?>(null) }
    var sharePlaylistTarget by remember { mutableStateOf<Pair<Playlist, List<Track>>?>(null) }
    var sharedTrackDialogTarget by remember { mutableStateOf<SharedTrack?>(null) }
    var showImportReportDialog by remember { mutableStateOf(false) }

    // Show clickable notification whenever a playlist import finishes
    LaunchedEffect(importState.isImporting, importState.summaryMessage) {
        val summary = importState.summaryMessage
        if (!importState.isImporting && !summary.isNullOrBlank()) {
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = snackbarHostState.showSnackbar(
                message = summary,
                actionLabel = if (importState.failedEntries.isNotEmpty()) "View & Retry" else "View",
                duration = SnackbarDuration.Long
            )
            if (result == SnackbarResult.ActionPerformed) {
                showImportReportDialog = true
            }
        }
    }

    fun shareTrack(track: Track) {
        val encoded = PlaylistShareCodec.encodeTrack(track) { libraryRepository.readPurlFromTrack(it) }
        val msg = PlaylistShareCodec.formatTrackShareMessage(track, encoded.code)
        copyToClipboard(msg)
        showMessage("Copied share code for \"${track.title}\"")
    }

    fun copyTrackName(track: Track) {
        copyToClipboard(track.title)
        showMessage("Copied \"${track.title}\"")
    }

    fun openSharedTrackCode(raw: String) {
        val decoded = PlaylistShareCodec.decodeTrack(raw)
        if (decoded != null) {
            sharedTrackDialogTarget = decoded
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = QuasarTypography,
        shapes = QuasarShapes.Material
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isTwoPane = maxWidth >= 840.dp
            val useRail = maxWidth >= 600.dp

            val downloaderEnabled = toolStatus.hasYtDlp

            // When expanding into 2-pane or disabling yt-dlp, keep left pane on Library
            LaunchedEffect(isTwoPane, downloaderEnabled) {
                if (isTwoPane && selectedTab == DesktopTab.PLAYING) {
                    selectedTab = DesktopTab.LIBRARY
                }
                if (!downloaderEnabled && selectedTab == DesktopTab.SEARCH) {
                    selectedTab = DesktopTab.LIBRARY
                }
            }

            val navItems = remember(isTwoPane, downloaderEnabled) {
                buildList {
                    add(DesktopTab.LIBRARY)
                    if (downloaderEnabled) add(DesktopTab.SEARCH)
                    if (!isTwoPane) add(DesktopTab.PLAYING)
                    add(DesktopTab.SYNC)
                    add(DesktopTab.SETTINGS)
                }
            }

            @Composable
            fun navIcon(tab: DesktopTab) = when (tab) {
                DesktopTab.LIBRARY -> Icons.Default.Folder
                DesktopTab.SEARCH -> Icons.Default.Search
                DesktopTab.PLAYING -> if (playerState.isPlaying) Icons.Default.PlayArrow else Icons.Default.Pause
                DesktopTab.SYNC -> Icons.Default.Devices
                DesktopTab.SETTINGS -> Icons.Default.Settings
            }

            fun navLabel(tab: DesktopTab): String = when (tab) {
                DesktopTab.PLAYING -> if (playerState.isPlaying) "Playing" else "Pausing"
                else -> tab.label
            }

            val playingPaneContent: @Composable (Modifier) -> Unit = { mod ->
                DesktopPlayingPane(
                    audioPlayer = audioPlayer,
                    settingsData = settingsData,
                    onJumpToPlaylist = { plName ->
                        selectedTab = DesktopTab.LIBRARY
                        libraryJump = DesktopLibraryJump(playlistName = plName)
                    },
                    onShowInLibrary = { track ->
                        selectedTab = DesktopTab.LIBRARY
                        libraryJump = DesktopLibraryJump(scrollToTrackId = track.id)
                    },
                    onShowInPlaylist = { track, plName ->
                        selectedTab = DesktopTab.LIBRARY
                        libraryJump = DesktopLibraryJump(playlistName = plName, scrollToTrackId = track.id)
                    },
                    onShareTrack = { shareTrack(it) },
                    onCopyTrackName = { copyTrackName(it) },
                    onFindInPlaylists = { findInPlaylistsTarget = it },
                    onRenameTrack = { renameTrackTarget = it },
                    onAddToPlaylist = { addToPlaylistTargets = listOf(it) },
                    onDeleteTrack = { deleteTracksConfirm = listOf(it) },
                    onInstallToolsClick = {
                        selectedTab = DesktopTab.SETTINGS
                        scope.launch {
                            val res = toolManager.installFfmpeg()
                            if (res.isSuccess) {
                                showMessage("ffmpeg installed & ready for local playback!")
                                rescanLibrary()
                            } else {
                                showMessage("ffmpeg install failed: ${res.exceptionOrNull()?.message}")
                            }
                        }
                    },
                    modifier = mod
                )
            }

            val primaryContent: @Composable (Modifier) -> Unit = { mod ->
                when (selectedTab) {
                    DesktopTab.LIBRARY -> DesktopLibraryPane(
                        tracks = tracks,
                        playlists = playlists,
                        isScanning = isScanning,
                        audioPlayer = audioPlayer,
                        libraryRepository = libraryRepository,
                        settingsRepository = settingsRepository,
                        importState = importState,
                        activeDownloads = activeDownloads,
                        jumpRequest = libraryJump,
                        onJumpHandled = { libraryJump = null },
                        onRescan = { rescanLibrary() },
                        onRefreshPlaylists = { playlists = libraryRepository.listPlaylists() },
                        onPlayTrackFromList = { list, idx, plName ->
                            audioPlayer.playTracks(list, idx, plName)
                        },
                        onFocusPlayingIfNarrow = {
                            if (!isTwoPane) {
                                selectedTab = DesktopTab.PLAYING
                            } else {
                                audioPlayer.togglePlayPause()
                            }
                        },
                        onQueuePlayNext = { track ->
                            showMessage(audioPlayer.queueTrackNext(track))
                        },
                        onShareTrack = { shareTrack(it) },
                        onCopyTrackName = { copyTrackName(it) },
                        onFindInPlaylists = { findInPlaylistsTarget = it },
                        onRenameTrack = { renameTrackTarget = it },
                        onAddTracksToPlaylist = { addToPlaylistTargets = it },
                        onDeleteTracks = { deleteTracksConfirm = it },
                        onOpenImportPlaylist = { importDialogInitialText = it },
                        onOpenSharedTrack = { openSharedTrackCode(it) },
                        onOpenSharePlaylist = { pl, plTracks -> sharePlaylistTarget = pl to plTracks },
                        onOpenActiveQueue = { showActiveQueueDialog = true },
                        onOpenImportReport = { showImportReportDialog = true },
                        onDismissImportSummary = { playlistImporter.dismissSummary() },
                        onShowMessage = { showMessage(it) },
                        modifier = mod
                    )

                    DesktopTab.SEARCH -> DesktopSearchPane(
                        sourceExtractor = sourceExtractor,
                        downloader = downloader,
                        libraryRepository = libraryRepository,
                        audioPlayer = audioPlayer,
                        toolManager = toolManager,
                        onTrackDownloaded = { refreshFromCacheAndDisk() },
                        onOpenImportPlaylist = { importDialogInitialText = it },
                        onOpenSharedTrack = { openSharedTrackCode(it) },
                        onShowMessage = { showMessage(it) },
                        modifier = mod
                    )

                    DesktopTab.PLAYING -> playingPaneContent(mod)

                    DesktopTab.SYNC -> DesktopSyncPane(
                        syncEngine = syncEngine,
                        localTracks = tracks,
                        libraryRepository = libraryRepository,
                        onImportPlaylistCode = { importDialogInitialText = it },
                        onImportTrackCode = { openSharedTrackCode(it) },
                        onShowMessage = { showMessage(it) },
                        modifier = mod
                    )

                    DesktopTab.SETTINGS -> DesktopSettingsPane(
                        settingsRepository = settingsRepository,
                        libraryRepository = libraryRepository,
                        toolManager = toolManager,
                        parentWindow = window,
                        onRescanLibrary = { rescanLibrary() },
                        onShowMessage = { showMessage(it) },
                        onExitForUpdate = onExitApplication,
                        modifier = mod
                    )
                }
            }

            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                bottomBar = {
                    if (!useRail) {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            tonalElevation = 0.dp
                        ) {
                            navItems.forEach { tab ->
                                NavigationBarItem(
                                    selected = selectedTab == tab,
                                    onClick = { selectedTab = tab },
                                    icon = {
                                        if (tab == DesktopTab.SYNC && incomingInvites.isNotEmpty()) {
                                            BadgedBox(badge = { Badge { Text("${incomingInvites.size}") } }) {
                                                Icon(navIcon(tab), contentDescription = navLabel(tab))
                                            }
                                        } else {
                                            Icon(navIcon(tab), contentDescription = navLabel(tab))
                                        }
                                    },
                                    label = { Text(navLabel(tab)) },
                                    modifier = Modifier.handCursor()
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (useRail) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            header = {
                                Box(
                                    modifier = Modifier.padding(top = 14.dp, bottom = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    QuasarBrandMark(size = 38.dp)
                                }
                            }
                        ) {
                            Spacer(Modifier.height(6.dp))
                            navItems.forEach { tab ->
                                NavigationRailItem(
                                    selected = selectedTab == tab,
                                    onClick = { selectedTab = tab },
                                    icon = {
                                        if (tab == DesktopTab.SYNC && incomingInvites.isNotEmpty()) {
                                            BadgedBox(badge = { Badge { Text("${incomingInvites.size}") } }) {
                                                Icon(navIcon(tab), contentDescription = navLabel(tab))
                                            }
                                        } else {
                                            Icon(navIcon(tab), contentDescription = navLabel(tab))
                                        }
                                    },
                                    label = { Text(navLabel(tab)) },
                                    modifier = Modifier.handCursor()
                                )
                            }
                        }
                        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
                    }

                    if (isTwoPane) {
                        Box(modifier = Modifier.weight(1.15f).fillMaxHeight()) {
                            primaryContent(Modifier.fillMaxSize())
                        }
                        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
                        Box(
                            modifier = Modifier
                                .weight(0.85f)
                                .widthIn(min = 360.dp, max = 560.dp)
                                .fillMaxHeight()
                        ) {
                            playingPaneContent(Modifier.fillMaxSize())
                        }
                    } else {
                        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            primaryContent(Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }

        // ---- Shared Dialogs ----

        renameTrackTarget?.let { target ->
            DesktopRenameTrackDialog(
                track = target,
                onDismiss = { renameTrackTarget = null },
                onConfirm = { newTitle, newArtist ->
                    val updated = libraryRepository.renameTrack(target, newTitle, newArtist)
                    if (updated != null) {
                        audioPlayer.syncTrackMetadata(updated)
                        refreshFromCacheAndDisk()
                        showMessage("Renamed to \"${updated.title}\"")
                    }
                    renameTrackTarget = null
                }
            )
        }

        addToPlaylistTargets?.let { chosenTracks ->
            DesktopAddToPlaylistDialog(
                playlists = playlists,
                trackCount = chosenTracks.size,
                onDismiss = { addToPlaylistTargets = null },
                onSelectPlaylist = { pl ->
                    val added = libraryRepository.addTracksToPlaylist(pl, chosenTracks.map { it.id })
                    playlists = libraryRepository.listPlaylists()
                    showMessage(
                        if (added > 0) "Added $added ${if (added == 1) "track" else "tracks"} to \"${pl.name}\""
                        else "Already in \"${pl.name}\""
                    )
                    addToPlaylistTargets = null
                },
                onCreateNewPlaylist = { newName ->
                    val unique = libraryRepository.generateUniquePlaylistName(newName)
                    val pl = Playlist(
                        name = unique,
                        created = System.currentTimeMillis(),
                        trackIds = chosenTracks.map { it.id }.distinct().toMutableList()
                    )
                    libraryRepository.savePlaylist(pl)
                    playlists = libraryRepository.listPlaylists()
                    showMessage("Created \"$unique\" with ${pl.trackIds.size} tracks")
                    addToPlaylistTargets = null
                }
            )
        }

        findInPlaylistsTarget?.let { target ->
            val matching = remember(target, playlists) {
                libraryRepository.findPlaylistsContainingTrack(target.id)
            }
            DesktopFindInPlaylistsDialog(
                track = target,
                matchingPlaylists = matching,
                onDismiss = { findInPlaylistsTarget = null },
                onOpenPlaylist = { pl ->
                    findInPlaylistsTarget = null
                    selectedTab = DesktopTab.LIBRARY
                    libraryJump = DesktopLibraryJump(playlistName = pl.name, scrollToTrackId = target.id)
                }
            )
        }

        deleteTracksConfirm?.let { toDelete ->
            AlertDialog(
                onDismissRequest = { deleteTracksConfirm = null },
                shape = QuasarShapes.Container,
                title = {
                    Text(
                        if (toDelete.size == 1) "Delete \"${toDelete.first().title}\"?"
                        else "Delete ${toDelete.size} tracks?"
                    )
                },
                text = { Text("This permanently deletes the audio file(s) from your disk and removes them from playlists.") },
                confirmButton = {
                    Button(
                        shape = QuasarShapes.Control,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        onClick = {
                            val ids = toDelete.map { it.id }.toSet()
                            audioPlayer.removeDeletedTracks(ids)
                            val count = libraryRepository.deleteTracks(toDelete)
                            refreshFromCacheAndDisk()
                            showMessage("Deleted $count ${if (count == 1) "track" else "tracks"}")
                            deleteTracksConfirm = null
                        }
                    ) { Text("Delete") }
                },
                dismissButton = {
                    TextButton(onClick = { deleteTracksConfirm = null }, shape = QuasarShapes.Control) { Text("Cancel") }
                }
            )
        }

        importDialogInitialText?.let { initial ->
            DesktopImportPlaylistDialog(
                initialText = initial,
                libraryTracks = tracks,
                libraryRepository = libraryRepository,
                sourceExtractor = sourceExtractor,
                toolStatus = toolStatus,
                parentWindow = window,
                lastImportDirectory = settingsData.lastImportDirectory,
                isCurrentlyImporting = importState.isImporting,
                queuedCount = importState.queuedImports.size,
                onRememberImportDirectory = { dir -> settingsRepository.setLastImportDirectory(dir) },
                onOpenSettings = { selectedTab = DesktopTab.SETTINGS },
                onDismiss = { importDialogInitialText = null },
                onConfirmImports = { items ->
                    val wasBusy = importState.isImporting || importState.queuedImports.isNotEmpty()
                    playlistImporter.enqueueImports(items)
                    selectedTab = DesktopTab.LIBRARY
                    libraryJump = DesktopLibraryJump(openPlaylistsTab = true)
                    val msg = when {
                        items.size > 1 && wasBusy -> "Queued ${items.size} playlists for import"
                        items.size > 1 -> "Importing ${items.size} playlists..."
                        wasBusy -> "Queued \"${items.first().second}\" for import"
                        else -> "Importing \"${items.first().second}\"..."
                    }
                    showMessage(msg)
                }
            )
        }

        sharePlaylistTarget?.let { (pl, plTracks) ->
            DesktopSharePlaylistDialog(
                playlist = pl,
                tracks = plTracks,
                defaultAuthor = settingsData.savedLastAuthor,
                libraryRepository = libraryRepository,
                onAuthorUsed = { settingsRepository.setSavedLastAuthor(it) },
                onCopied = { showMessage(it) },
                onDismiss = { sharePlaylistTarget = null }
            )
        }

        sharedTrackDialogTarget?.let { sharedTrack ->
            val slot = remember(sharedTrack, tracks) {
                PlaylistShareCodec.matchSingleTrack(
                    shared = sharedTrack,
                    libraryTracks = tracks,
                    readPurl = { libraryRepository.readPurlFromTrack(it) }
                )
            }
            DesktopSharedTrackDialog(
                sharedTrack = sharedTrack,
                slot = slot,
                onDismiss = { sharedTrackDialogTarget = null },
                onPlayExisting = { existing ->
                    audioPlayer.playTrack(existing)
                    if (selectedTab != DesktopTab.LIBRARY) selectedTab = DesktopTab.LIBRARY
                    showMessage("Playing \"${existing.title}\"")
                },
                onDownloadMissing = { st ->
                    if (!toolStatus.hasYtDlp || !toolStatus.hasFfmpeg) {
                        val missing = buildList {
                            if (!toolStatus.hasYtDlp) add("yt-dlp")
                            if (!toolStatus.hasFfmpeg) add("ffmpeg")
                        }.joinToString(" and ")
                        showMessage("Missing $missing — install in Settings to download songs")
                        selectedTab = DesktopTab.SETTINGS
                        return@DesktopSharedTrackDialog
                    }
                    scope.launch {
                        showMessage("Downloading \"${st.title}\"...")
                        val sr = when (val item = st.item) {
                            is SharedTrackItem.YouTube -> sourceExtractor.resolveYouTubeTrackById(item.videoId)
                            is SharedTrackItem.SoundCloudId -> sourceExtractor.resolveSoundCloudTrackById(item.trackId)
                            is SharedTrackItem.DirectUrl -> sourceExtractor.parseDirectUrl(item.url)
                            is SharedTrackItem.SearchQuery -> sourceExtractor.resolveSearchQuery(item.title, item.artist, item.durationSec)
                            is SharedTrackItem.LocalFallback -> null
                        }
                        if (sr == null) {
                            showMessage("Could not resolve shared track URL")
                            return@launch
                        }
                        val dlRes = downloader.downloadAudio(sr)
                        if (dlRes.isSuccess) {
                            val track = dlRes.getOrThrow()
                            refreshFromCacheAndDisk()
                            audioPlayer.playTrack(track)
                            showMessage("Downloaded & playing \"${track.title}\"")
                        } else {
                            showMessage("Download failed: ${dlRes.exceptionOrNull()?.message}")
                        }
                    }
                }
            )
        }

        if (showActiveQueueDialog) {
            DesktopActiveQueueDialog(
                importState = importState,
                activeDownloads = activeDownloads,
                onRemoveQueuedImport = { queueId -> playlistImporter.removeQueuedImport(queueId) },
                onCancelAll = { playlistImporter.cancelActiveAndQueue() },
                onDismiss = { showActiveQueueDialog = false }
            )
        }

        if (showImportReportDialog && importState.hasReport) {
            DesktopImportReportDialog(
                state = importState,
                onRetryAllFailed = { reportId -> playlistImporter.retryAllFailed(reportId) },
                onRetrySingle = { reportId, entry -> playlistImporter.retrySingleFailed(entry, reportId) },
                onDismissReport = { reportId -> playlistImporter.dismissCompletedReport(reportId) },
                onOpenPlaylist = { plName ->
                    selectedTab = DesktopTab.LIBRARY
                    libraryJump = DesktopLibraryJump(playlistName = plName)
                },
                onDismiss = { showImportReportDialog = false }
            )
        }

        startupUpdateRelease?.let { release ->
            DesktopUpdateDialog(
                release = release,
                onDismiss = { startupUpdateRelease = null },
                onSkipVersion = {
                    settingsRepository.setSkippedUpdateVersion(release.tagName)
                    startupUpdateRelease = null
                },
                onExitForUpdate = onExitApplication
            )
        }
    }
}
