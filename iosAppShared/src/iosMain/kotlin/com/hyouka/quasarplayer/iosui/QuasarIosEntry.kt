package com.hyouka.quasarplayer.iosui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

private enum class IosDestination {
    LIBRARY, SEARCH, PLAYING, SYNC, SETTINGS
}

/**
 * Entry point called from SwiftUI to render Quasar Player's 1:1 Android-replica
 * Compose Multiplatform Material 3 UI edge-to-edge on iPhone & iPad.
 */
fun MainViewController(
    stateHolder: IosUiStateHolder,
    actions: IosPlatformActions
): UIViewController = ComposeUIViewController(
    configure = {
        enforceStrictPlistSanityCheck = false
    }
) {
    val state by stateHolder.state.collectAsState()
    var destination by remember { mutableStateOf(IosDestination.LIBRARY) }
    var pendingPlaylistJump by remember { mutableStateOf<String?>(null) }
    var sharedSearchQuery by remember { mutableStateOf("") }

    QuasarIosTheme(appTheme = state.theme) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(
                        selected = destination == IosDestination.LIBRARY,
                        onClick = { destination = IosDestination.LIBRARY },
                        icon = { Icon(Icons.Default.Folder, contentDescription = "Library") },
                        label = { Text("Library", maxLines = 1) }
                    )
                    NavigationBarItem(
                        selected = destination == IosDestination.SEARCH,
                        onClick = { destination = IosDestination.SEARCH },
                        icon = { Icon(Icons.Default.Search, contentDescription = "Search") },
                        label = { Text("Search", maxLines = 1) }
                    )
                    NavigationBarItem(
                        selected = destination == IosDestination.PLAYING,
                        onClick = { destination = IosDestination.PLAYING },
                        icon = {
                            Icon(
                                if (state.isPlaying) Icons.Default.PlayArrow else Icons.Default.Pause,
                                contentDescription = if (state.isPlaying) "Playing" else "Pausing"
                            )
                        },
                        label = { Text(if (state.isPlaying) "Playing" else "Pausing", maxLines = 1) }
                    )
                    NavigationBarItem(
                        selected = destination == IosDestination.SYNC,
                        onClick = { destination = IosDestination.SYNC },
                        icon = {
                            BadgedBox(
                                badge = {
                                    if (state.syncInvites.isNotEmpty()) {
                                        Badge { Text("${state.syncInvites.size}") }
                                    }
                                }
                            ) {
                                Icon(Icons.Default.Devices, contentDescription = "Sync")
                            }
                        },
                        label = { Text("Sync", maxLines = 1) }
                    )
                    NavigationBarItem(
                        selected = destination == IosDestination.SETTINGS,
                        onClick = { destination = IosDestination.SETTINGS },
                        icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                        label = { Text("Settings", maxLines = 1) }
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when (destination) {
                    IosDestination.LIBRARY -> IosLibraryScreen(
                        state = state,
                        actions = actions,
                        searchQuery = sharedSearchQuery,
                        onSearchQueryChange = { sharedSearchQuery = it },
                        initialPlaylistName = pendingPlaylistJump,
                        onClearInitialPlaylist = { pendingPlaylistJump = null },
                        onJumpToPlaying = { destination = IosDestination.PLAYING }
                    )
                    IosDestination.SEARCH -> IosSearchScreen(
                        state = state,
                        actions = actions,
                        searchQuery = sharedSearchQuery,
                        onSearchQueryChange = { sharedSearchQuery = it }
                    )
                    IosDestination.PLAYING -> IosPlayingScreen(
                        state = state,
                        actions = actions,
                        onJumpToLibrary = { destination = IosDestination.LIBRARY },
                        onOpenPlaylist = { plName ->
                            pendingPlaylistJump = plName
                            destination = IosDestination.LIBRARY
                        }
                    )
                    IosDestination.SYNC -> IosSyncScreen(
                        state = state,
                        actions = actions
                    )
                    IosDestination.SETTINGS -> IosSettingsScreen(
                        state = state,
                        actions = actions
                    )
                }
            }
        }
    }
}
