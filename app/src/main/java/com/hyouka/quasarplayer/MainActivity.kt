package com.hyouka.quasarplayer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.draw.clipToBounds
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.hyouka.quasarplayer.data.LibraryRepository
import com.hyouka.quasarplayer.data.PlaylistImporter
import com.hyouka.quasarplayer.playback.PlayerController
import com.hyouka.quasarplayer.source.Downloader
import com.hyouka.quasarplayer.source.SourceExtractor
import com.hyouka.quasarplayer.source.YtDlpUpdaterBridge
import com.hyouka.quasarplayer.sync.QuasarSyncEngine
import com.hyouka.quasarplayer.sync.SyncCommandAction
import com.hyouka.quasarplayer.sync.SyncHostBridge
import com.hyouka.quasarplayer.sync.SyncIdentity
import com.hyouka.quasarplayer.sync.SyncPlaybackSnapshot
import com.hyouka.quasarplayer.ui.library.LibraryScreen
import com.hyouka.quasarplayer.ui.playing.PlayingScreen
import com.hyouka.quasarplayer.ui.search.SearchScreen
import com.hyouka.quasarplayer.ui.settings.AppTheme
import com.hyouka.quasarplayer.ui.settings.AppUpdateChecker
import com.hyouka.quasarplayer.ui.settings.AppUpdateDialog
import com.hyouka.quasarplayer.ui.settings.GitHubReleaseInfo
import com.hyouka.quasarplayer.ui.settings.SettingsRepository
import com.hyouka.quasarplayer.ui.settings.SettingsScreen
import com.hyouka.quasarplayer.ui.settings.UpdateCheckResult
import com.hyouka.quasarplayer.ui.sync.SyncScreen
import com.hyouka.quasarplayer.ui.theme.QuasarTheme
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed class Destination(val route: String, val label: String) {
    data object Library : Destination("library", "Library")
    data object Search : Destination("search", "Search")
    data object Playing : Destination("playing", "Playing")
    data object Sync : Destination("sync", "Sync")
    data object Settings : Destination("settings", "Settings")
}

data class LibraryJumpRequest(
    val id: Long = System.nanoTime(),
    val playlistName: String? = null,
    val scrollToTrackId: String? = null,
    val openPlaylistsTab: Boolean = false
)

private val destinations = if (EditionConfig.HAS_DOWNLOADER) {
    listOf(Destination.Library, Destination.Search, Destination.Playing, Destination.Sync, Destination.Settings)
} else {
    listOf(Destination.Library, Destination.Playing, Destination.Sync, Destination.Settings)
}

class MainActivity : ComponentActivity() {

    private lateinit var libraryRepository: LibraryRepository
    private lateinit var playerController: PlayerController
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var sourceExtractor: SourceExtractor
    private lateinit var downloader: Downloader
    private lateinit var playlistImporter: PlaylistImporter
    private lateinit var syncEngine: QuasarSyncEngine
    private var multicastLock: WifiManager.MulticastLock? = null
    private val pendingRoute = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    @Volatile private var cachedSleepEnabled: Boolean = false
    @Volatile private var cachedSleepEndMs: Long = 0L

    companion object {
        const val ACTION_VIEW_PLAYING = "com.hyouka.quasarplayer.ACTION_VIEW_PLAYING"
        const val EXTRA_TARGET_SCREEN = "target_screen"
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: android.content.Intent?) {
        if (intent == null) return
        val action = intent.action
        val targetScreen = intent.getStringExtra(EXTRA_TARGET_SCREEN)
        if (action == ACTION_VIEW_PLAYING || targetScreen == "playing") {
            intent.removeExtra(EXTRA_TARGET_SCREEN)
            pendingRoute.value = Destination.Playing.route
            return
        }

        if (action == android.content.Intent.ACTION_VIEW) {
            val uris = mutableListOf<android.net.Uri>()
            intent.data?.let { uris.add(it) }
            intent.clipData?.let { clipData ->
                for (i in 0 until clipData.itemCount) {
                    val itemUri = clipData.getItemAt(i).uri
                    if (itemUri != null && !uris.contains(itemUri)) {
                        uris.add(itemUri)
                    }
                }
            }

            if (uris.isNotEmpty()) {
                for (uri in uris) {
                    try {
                        if (uri.scheme == "content" && (intent.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0) {
                            contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                    } catch (_: Exception) {}
                }

                lifecycleScope.launch(Dispatchers.IO) {
                    val tracks = uris.mapNotNull { resolveTrackFromUri(it) }
                    if (tracks.isNotEmpty()) {
                        withContext(Dispatchers.Main) {
                            playerController.playTrackList(tracks, 0)
                            pendingRoute.value = Destination.Playing.route
                        }
                    }
                }
            }
        }
    }

    private fun resolveTrackFromUri(uri: android.net.Uri): com.hyouka.quasarplayer.data.Track? {
        return try {
            var displayName: String? = null

            if (uri.scheme == "content") {
                try {
                    val cursor = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                    cursor?.use {
                        if (it.moveToFirst()) {
                            val nameIndex = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                            if (nameIndex != -1) {
                                displayName = it.getString(nameIndex)
                            }
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            } else if (uri.scheme == "file" || uri.path?.startsWith("/") == true) {
                val path = uri.path ?: uri.toString()
                displayName = java.io.File(path).name
            }

            val fallbackTitle = (displayName ?: uri.lastPathSegment ?: "External Audio").substringBeforeLast('.')
            var title = fallbackTitle.ifBlank { "External Audio" }
            var artist: String? = "External Audio"
            var durationMs = 0L
            var artworkPath: String? = null
            var hasEmbeddedArt = false

            val trackId = libraryRepository.generateStableId(uri.toString())

            try {
                val retriever = android.media.MediaMetadataRetriever()
                retriever.setDataSource(this, uri)
                val metaTitle = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE)
                val metaArtist = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST)
                val metaDuration = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()

                if (!metaTitle.isNullOrBlank()) title = metaTitle
                if (!metaArtist.isNullOrBlank()) artist = metaArtist
                if (metaDuration != null && metaDuration > 0L) durationMs = metaDuration

                val picture = retriever.embeddedPicture
                if (picture != null && picture.isNotEmpty()) {
                    val artDir = java.io.File(filesDir, "artworks").apply { mkdirs() }
                    val artFile = java.io.File(artDir, "$trackId.jpg")
                    artFile.writeBytes(picture)
                    artworkPath = artFile.absolutePath
                    hasEmbeddedArt = true
                }
                retriever.release()
            } catch (e: Exception) {
                e.printStackTrace()
            }

            com.hyouka.quasarplayer.data.Track(
                id = trackId,
                uri = uri.toString(),
                title = title,
                artist = artist,
                durationMs = durationMs,
                hasEmbeddedArt = hasEmbeddedArt,
                artworkPath = artworkPath,
                lastModified = System.currentTimeMillis()
            )
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        var keepSplash = true
        splashScreen.setKeepOnScreenCondition { keepSplash }
        super.onCreate(savedInstanceState)

        settingsRepository = SettingsRepository(applicationContext)
        libraryRepository = LibraryRepository(applicationContext, settingsRepository)
        playerController = PlayerController(applicationContext, libraryRepository)
        sourceExtractor = SourceExtractor(applicationContext)
        downloader = Downloader(applicationContext, libraryRepository, sourceExtractor, settingsRepository)
        playlistImporter = PlaylistImporter(libraryRepository, sourceExtractor, downloader)
        syncEngine = createAndroidSyncEngine()
        acquireWifiMulticastLock()
        syncEngine.start()

        // Observe local Sleep Mode changes and propagate to LAN Sync group (skip initial emission)
        lifecycleScope.launch(Dispatchers.IO) {
            var initialized = false
            kotlinx.coroutines.flow.combine(
                settingsRepository.sleepModeEnabledFlow,
                settingsRepository.sleepModeEndTimestampFlow
            ) { enabled, endMs -> enabled to endMs }
                .collect { (enabled, endMs) ->
                    cachedSleepEnabled = enabled
                    cachedSleepEndMs = endMs
                    if (initialized) {
                        syncEngine.notifyLocalSleepModeChanged(enabled, endMs)
                    } else {
                        initialized = true
                    }
                }
        }

        handleIntent(intent)

        setContent {
            val themeState by settingsRepository.themeFlow.collectAsState(initial = null)
            
            LaunchedEffect(themeState) {
                if (themeState != null) {
                    keepSplash = false
                }
            }
            
            val darkTheme = when (themeState ?: AppTheme.SYSTEM) {
                AppTheme.LIGHT -> false
                AppTheme.DARK -> true
                AppTheme.SYSTEM -> isSystemInDarkTheme()
            }

            DisposableEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = if (darkTheme) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(
                            android.graphics.Color.TRANSPARENT,
                            android.graphics.Color.TRANSPARENT
                        )
                    },
                    navigationBarStyle = if (darkTheme) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(
                            android.graphics.Color.TRANSPARENT,
                            android.graphics.Color.TRANSPARENT
                        )
                    }
                )
                onDispose {}
            }

            RequestPermissionsOnLaunch()

            var startupUpdateRelease by remember { mutableStateOf<GitHubReleaseInfo?>(null) }
            val installedAppVersion = remember { AppUpdateChecker.getInstalledVersion(applicationContext) }

            if (EditionConfig.HAS_DOWNLOADER) {
                LaunchedEffect(Unit) {
                    withContext(Dispatchers.IO) {
                        try {
                            val lastCheck = settingsRepository.lastYtdlpCheckFlow.firstOrNull() ?: 0L
                            val now = System.currentTimeMillis()
                            if (now - lastCheck > 3 * 24 * 3600 * 1000L) {
                                YtDlpUpdaterBridge.update(applicationContext)
                                settingsRepository.setLastYtdlpCheck(now)
                            }
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                }
            }

            // Check GitHub Releases automatically on launch when connected to Wi-Fi
            LaunchedEffect(Unit) {
                withContext(Dispatchers.IO) {
                    try {
                        if (AppUpdateChecker.isOnWifi(applicationContext)) {
                            val skippedTag = settingsRepository.skippedUpdateVersionFlow.firstOrNull().orEmpty()
                            val result = AppUpdateChecker.checkLatestRelease(installedAppVersion)
                            if (result is UpdateCheckResult.UpdateAvailable &&
                                !result.release.tagName.equals(skippedTag, ignoreCase = true)
                            ) {
                                withContext(Dispatchers.Main) {
                                    startupUpdateRelease = result.release
                                }
                            }
                        }
                    } catch (_: Exception) {}
                }
            }

            QuasarTheme(darkTheme = darkTheme) {
                AppScaffold(
                    libraryRepository = libraryRepository,
                    playerController = playerController,
                    settingsRepository = settingsRepository,
                    sourceExtractor = sourceExtractor,
                    downloader = downloader,
                    playlistImporter = playlistImporter,
                    syncEngine = syncEngine,
                    pendingRoute = pendingRoute,
                    onRouteHandled = { pendingRoute.value = null }
                )

                startupUpdateRelease?.let { release ->
                    AppUpdateDialog(
                        release = release,
                        currentVersion = installedAppVersion,
                        onDismiss = { startupUpdateRelease = null },
                        onSkipVersion = {
                            lifecycleScope.launch(Dispatchers.IO) {
                                settingsRepository.setSkippedUpdateVersion(release.tagName)
                            }
                            startupUpdateRelease = null
                        }
                    )
                }
            }
        }
    }

    private fun createAndroidSyncEngine(): QuasarSyncEngine {
        val prefs = getSharedPreferences("quasar_sync_prefs", Context.MODE_PRIVATE)
        val deviceId = prefs.getString("device_id", null)?.takeIf { it.isNotBlank() }
            ?: UUID.randomUUID().toString().replace("-", "").take(16).also {
                prefs.edit().putString("device_id", it).apply()
            }
        val defaultModel = Build.MODEL?.trim().orEmpty().ifEmpty { "Android Device" }
        val deviceName = prefs.getString("device_name", null)?.takeIf { it.isNotBlank() }
            ?: defaultModel.also { prefs.edit().putString("device_name", it).apply() }
        val groupId = prefs.getString("group_id", null)?.takeIf { it.isNotBlank() }
        val groupName = prefs.getString("group_name", null)?.takeIf { it.isNotBlank() }
        val groupJoinedAtMs = prefs.getLong("group_joined_at_ms", 0L)
        val mainHandler = Handler(Looper.getMainLooper())

        return QuasarSyncEngine(
            initialIdentity = SyncIdentity(
                deviceId = deviceId,
                deviceName = deviceName,
                platform = "ANDROID",
                groupId = groupId,
                groupName = groupName,
                groupJoinedAtMs = groupJoinedAtMs
            ),
            bridge = object : SyncHostBridge {
                override fun getPlaybackSnapshot(): SyncPlaybackSnapshot {
                    val s = playerController.state.value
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
                    mainHandler.post {
                        when (action) {
                            SyncCommandAction.SHUFFLE -> playerController.toggleShuffle()
                            SyncCommandAction.PREVIOUS -> playerController.skipToPrevious()
                            SyncCommandAction.PLAY_PAUSE -> playerController.togglePlayPause()
                            SyncCommandAction.NEXT -> playerController.skipToNext()
                            SyncCommandAction.REPEAT -> playerController.toggleRepeatMode()
                            SyncCommandAction.PAUSE -> playerController.pause()
                        }
                    }
                }

                override fun getLocalTracks() = libraryRepository.loadCachedIndex()
                override fun getLocalPlaylists() = libraryRepository.listPlaylists()
                override fun readTrackPurl(track: com.hyouka.quasarplayer.data.Track): String? =
                    libraryRepository.readOpusPurl(track)

                override fun onIdentityChanged(identity: SyncIdentity) {
                    prefs.edit()
                        .putString("device_id", identity.deviceId)
                        .putString("device_name", identity.deviceName)
                        .putString("group_id", identity.groupId)
                        .putString("group_name", identity.groupName)
                        .putLong("group_joined_at_ms", identity.groupJoinedAtMs)
                        .apply()
                }

                override fun getSleepEnabled(): Boolean = cachedSleepEnabled

                override fun getSleepEndTimestampMs(): Long = cachedSleepEndMs

                override fun applySyncedSleepState(enabled: Boolean, endTimestampMs: Long) {
                    cachedSleepEnabled = enabled
                    cachedSleepEndMs = if (enabled) endTimestampMs else 0L
                    lifecycleScope.launch(Dispatchers.IO) {
                        settingsRepository.setSleepModeEndTimestamp(if (enabled) endTimestampMs else 0L)
                        settingsRepository.setSleepModeEnabled(enabled)
                    }
                }
            }
        )
    }

    private fun acquireWifiMulticastLock() {
        try {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            multicastLock = wifi.createMulticastLock("QuasarSyncLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        try { syncEngine.stop() } catch (_: Exception) {}
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (_: Exception) {}
        playerController.release()
        super.onDestroy()
    }
}

@Composable
private fun RequestPermissionsOnLaunch() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val permissionsToRequest = remember {
        val list = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.READ_MEDIA_AUDIO)
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            list.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        list
    }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ -> }

    LaunchedEffect(Unit) {
        val missing = permissionsToRequest.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            launcher.launch(missing.toTypedArray())
        }
    }
}

@Composable
private fun AppScaffold(
    libraryRepository: LibraryRepository,
    playerController: PlayerController,
    settingsRepository: SettingsRepository,
    sourceExtractor: SourceExtractor,
    downloader: Downloader,
    playlistImporter: PlaylistImporter,
    syncEngine: QuasarSyncEngine,
    pendingRoute: kotlinx.coroutines.flow.StateFlow<String?>,
    onRouteHandled: () -> Unit
) {
    val navController = rememberNavController()
    val coroutineScope = rememberCoroutineScope()
    val targetRoute by pendingRoute.collectAsState()
    val incomingInvites by syncEngine.incomingInvites.collectAsState()
    var pendingLibraryJump by remember { mutableStateOf<LibraryJumpRequest?>(null) }

    val navigateToLibrary: (LibraryJumpRequest) -> Unit = { request ->
        pendingLibraryJump = request
        navController.navigate(Destination.Library.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isSplitPane = maxWidth >= 840.dp
        val useNavRail = maxWidth >= 600.dp

        val backStackEntry by navController.currentBackStackEntryAsState()
        val currentDestination = backStackEntry?.destination

        // If the window expands to 2-pane while the single-pane Playing route was active,
        // switch the left pane back to Library so Playing isn't duplicated in both panes.
        LaunchedEffect(isSplitPane, currentDestination?.route) {
            if (isSplitPane && currentDestination?.route == Destination.Playing.route) {
                navController.navigate(Destination.Library.route) {
                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            }
        }

        LaunchedEffect(targetRoute, isSplitPane) {
            targetRoute?.let { route ->
                if (!(isSplitPane && route == Destination.Playing.route)) {
                    navController.navigate(route) {
                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
                onRouteHandled()
            }
        }

        val navHostContent: @Composable (Modifier) -> Unit = { navModifier ->
            NavHost(
                navController = navController,
                startDestination = Destination.Library.route,
                modifier = navModifier.clipToBounds(),
                enterTransition = {
                    val initialIndex = destinations.indexOfFirst { it.route == initialState.destination.route }
                    val targetIndex = destinations.indexOfFirst { it.route == targetState.destination.route }
                    if (targetIndex > initialIndex) {
                        slideInHorizontally(
                            initialOffsetX = { fullWidth -> fullWidth },
                            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)
                        ) + fadeIn(animationSpec = tween(220))
                    } else {
                        slideInHorizontally(
                            initialOffsetX = { fullWidth -> -fullWidth },
                            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)
                        ) + fadeIn(animationSpec = tween(220))
                    }
                },
                exitTransition = {
                    val initialIndex = destinations.indexOfFirst { it.route == initialState.destination.route }
                    val targetIndex = destinations.indexOfFirst { it.route == targetState.destination.route }
                    if (targetIndex > initialIndex) {
                        slideOutHorizontally(
                            targetOffsetX = { fullWidth -> -fullWidth },
                            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)
                        ) + fadeOut(animationSpec = tween(220))
                    } else {
                        slideOutHorizontally(
                            targetOffsetX = { fullWidth -> fullWidth },
                            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)
                        ) + fadeOut(animationSpec = tween(220))
                    }
                }
            ) {
                composable(Destination.Library.route) {
                    LibraryScreen(
                        libraryRepository = libraryRepository,
                        playerController = playerController,
                        playlistImporter = playlistImporter,
                        sourceExtractor = sourceExtractor,
                        downloader = downloader,
                        pendingJumpRequest = pendingLibraryJump,
                        onPendingJumpHandled = { pendingLibraryJump = null },
                        onNavigateToOnlineSearch = { query ->
                            if (EditionConfig.HAS_DOWNLOADER) {
                                libraryRepository.savedSearchQuery = query
                                navController.navigate(Destination.Search.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }
                        },
                        onNavigateToPlaying = {
                            if (!isSplitPane) {
                                navController.navigate(Destination.Playing.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }
                        },
                        isSplitPane = isSplitPane
                    )
                }
                if (EditionConfig.HAS_DOWNLOADER) {
                    composable(Destination.Search.route) {
                        SearchScreen(
                            libraryRepository = libraryRepository,
                            sourceExtractor = sourceExtractor,
                            downloader = downloader,
                            playerController = playerController,
                            playlistImporter = playlistImporter,
                            onLibraryUpdated = { coroutineScope.launch { libraryRepository.scanLibrary() } },
                            onShowTrackInLibrary = { trackId ->
                                navigateToLibrary(LibraryJumpRequest(scrollToTrackId = trackId))
                            },
                            onOpenPlaylistsTab = {
                                navigateToLibrary(LibraryJumpRequest(openPlaylistsTab = true))
                            }
                        )
                    }
                }
                composable(Destination.Playing.route) {
                    PlayingScreen(
                        playerController = playerController,
                        libraryRepository = libraryRepository,
                        settingsRepository = settingsRepository,
                        onOpenPlaylist = { playlistName ->
                            navigateToLibrary(LibraryJumpRequest(playlistName = playlistName))
                        },
                        onShowTrackInPlaylist = { playlistName, trackId ->
                            navigateToLibrary(
                                LibraryJumpRequest(
                                    playlistName = playlistName,
                                    scrollToTrackId = trackId
                                )
                            )
                        },
                        onShowTrackInLibrary = { trackId ->
                            navigateToLibrary(
                                LibraryJumpRequest(
                                    playlistName = null,
                                    scrollToTrackId = trackId
                                )
                            )
                        }
                    )
                }
                composable(Destination.Sync.route) {
                    SyncScreen(
                        syncEngine = syncEngine,
                        libraryRepository = libraryRepository,
                        sourceExtractor = sourceExtractor,
                        downloader = downloader,
                        playerController = playerController,
                        playlistImporter = playlistImporter,
                        onLibraryUpdated = { coroutineScope.launch { libraryRepository.scanLibrary() } },
                        onShowTrackInLibrary = { trackId ->
                            navigateToLibrary(LibraryJumpRequest(scrollToTrackId = trackId))
                        },
                        onOpenPlaylistsTab = {
                            navigateToLibrary(LibraryJumpRequest(openPlaylistsTab = true))
                        },
                        onSearchOnline = { query ->
                            if (EditionConfig.HAS_DOWNLOADER) {
                                libraryRepository.savedSearchQuery = query
                                navController.navigate(Destination.Search.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }
                        }
                    )
                }
                composable(Destination.Settings.route) {
                    SettingsScreen(
                        settingsRepository = settingsRepository,
                        onRescanLibrary = { coroutineScope.launch { libraryRepository.scanLibrary() } },
                        onCheckIntegrity = {
                            var brokenCount = 0
                            withContext(Dispatchers.IO) {
                                brokenCount = libraryRepository.checkIntegrity()
                                libraryRepository.scanLibrary()
                            }
                            brokenCount
                        }
                    )
                }
            }
        }

        if (!useNavRail) {
            // Compact Phone Portrait (< 600dp): Classic 4-tab Bottom NavigationBar
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                bottomBar = {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        tonalElevation = 0.dp
                    ) {
                        val playerState by playerController.state.collectAsState()

                        destinations.forEach { dest ->
                            val isPlayingDest = dest == Destination.Playing
                            val icon = when (dest) {
                                Destination.Library -> Icons.Filled.Folder
                                Destination.Search -> Icons.Filled.Search
                                Destination.Playing -> if (playerState.isPlaying) Icons.Filled.PlayArrow else Icons.Filled.Pause
                                Destination.Sync -> Icons.Filled.Devices
                                Destination.Settings -> Icons.Filled.Settings
                            }
                            val label = if (isPlayingDest) {
                                if (playerState.isPlaying) "Playing" else "Pausing"
                            } else {
                                dest.label
                            }
                            val selected = currentDestination?.hierarchy?.any { it.route == dest.route } == true

                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    navController.navigate(dest.route) {
                                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = {
                                    if (dest == Destination.Sync && incomingInvites.isNotEmpty()) {
                                        BadgedBox(badge = { Badge { Text("${incomingInvites.size}") } }) {
                                            Icon(icon, contentDescription = label)
                                        }
                                    } else {
                                        Icon(icon, contentDescription = label)
                                    }
                                },
                                label = { Text(label) }
                            )
                        }
                    }
                }
            ) { padding ->
                navHostContent(Modifier.padding(padding))
            }
        } else {
            // Medium (600-839dp) & Expanded Tablet (>= 840dp): Left NavigationRail
            // Expanded snaps into a 2-pane split: Left = Library/Search/Settings, Right = live PlayingScreen
            val railDestinations = if (isSplitPane) {
                destinations.filter { it != Destination.Playing }
            } else {
                destinations
            }

            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets(0, 0, 0, 0)
            ) { padding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                ) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        val playerState by playerController.state.collectAsState()
                        Spacer(modifier = Modifier.weight(1f))
                        railDestinations.forEach { dest ->
                            val isPlayingDest = dest == Destination.Playing
                            val icon = when (dest) {
                                Destination.Library -> Icons.Filled.Folder
                                Destination.Search -> Icons.Filled.Search
                                Destination.Playing -> if (playerState.isPlaying) Icons.Filled.PlayArrow else Icons.Filled.Pause
                                Destination.Sync -> Icons.Filled.Devices
                                Destination.Settings -> Icons.Filled.Settings
                            }
                            val label = if (isPlayingDest) {
                                if (playerState.isPlaying) "Playing" else "Pausing"
                            } else {
                                dest.label
                            }
                            val selected = currentDestination?.hierarchy?.any { it.route == dest.route } == true

                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    navController.navigate(dest.route) {
                                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = {
                                    if (dest == Destination.Sync && incomingInvites.isNotEmpty()) {
                                        BadgedBox(badge = { Badge { Text("${incomingInvites.size}") } }) {
                                            Icon(icon, contentDescription = label)
                                        }
                                    } else {
                                        Icon(icon, contentDescription = label)
                                    }
                                },
                                label = { Text(label) }
                            )
                        }
                        Spacer(modifier = Modifier.weight(1f))
                    }

                    VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))

                    if (isSplitPane) {
                        Box(
                            modifier = Modifier
                                .weight(0.58f)
                                .fillMaxHeight()
                                .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Vertical))
                        ) {
                            navHostContent(Modifier.fillMaxSize())
                        }

                        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))

                        Box(
                            modifier = Modifier
                                .weight(0.42f)
                                .widthIn(min = 320.dp, max = 480.dp)
                                .fillMaxHeight()
                        ) {
                            PlayingScreen(
                                playerController = playerController,
                                libraryRepository = libraryRepository,
                                settingsRepository = settingsRepository,
                                onOpenPlaylist = { playlistName ->
                                    navigateToLibrary(LibraryJumpRequest(playlistName = playlistName))
                                },
                                onShowTrackInPlaylist = { playlistName, trackId ->
                                    navigateToLibrary(
                                        LibraryJumpRequest(
                                            playlistName = playlistName,
                                            scrollToTrackId = trackId
                                        )
                                    )
                                },
                                onShowTrackInLibrary = { trackId ->
                                    navigateToLibrary(
                                        LibraryJumpRequest(
                                            playlistName = null,
                                            scrollToTrackId = trackId
                                        )
                                    )
                                },
                                applyVerticalSystemBarPadding = true
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Vertical + WindowInsetsSides.End))
                        ) {
                            navHostContent(Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }
    }
}
