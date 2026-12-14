package com.hyouka.quasarplayer.iosui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

private enum class IosDestination(val label: String) {
    LIBRARY("Library"),
    SEARCH("Search"),
    PLAYING("Playing"),
    SYNC("Sync"),
    SETTINGS("Settings")
}

/**
 * Entry point called from SwiftUI to render Quasar Player's 1:1 Android-replica
 * Compose Multiplatform Material 3 UI edge-to-edge on iPhone & iPad.
 *
 * Adaptive breakpoints match Android MainActivity.kt 1:1:
 * - < 600.dp: Compact Phone Bottom NavigationBar
 * - 600..839.dp: Medium Tablet / Landscape Phone NavigationRail
 * - >= 840.dp: Expanded iPad 2-Pane Split (Left NavRail + Content 58% | Right Live Playing 42%)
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
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isSplitPane = maxWidth >= 840.dp
            val useNavRail = maxWidth >= 600.dp

            LaunchedEffect(isSplitPane, destination, state.downloaderEnabled) {
                if (isSplitPane && destination == IosDestination.PLAYING) {
                    destination = IosDestination.LIBRARY
                }
                if (!state.downloaderEnabled && destination == IosDestination.SEARCH) {
                    destination = IosDestination.LIBRARY
                }
            }

            val allDestinations = buildList {
                add(IosDestination.LIBRARY)
                if (state.downloaderEnabled) add(IosDestination.SEARCH)
                add(IosDestination.PLAYING)
                add(IosDestination.SYNC)
                add(IosDestination.SETTINGS)
            }
            val railDestinations = if (isSplitPane) {
                allDestinations.filter { it != IosDestination.PLAYING }
            } else {
                allDestinations
            }

            val destinationIcon: (IosDestination) -> androidx.compose.ui.graphics.vector.ImageVector = { dest ->
                when (dest) {
                    IosDestination.LIBRARY -> Icons.Default.Folder
                    IosDestination.SEARCH -> Icons.Default.Search
                    IosDestination.PLAYING -> if (state.isPlaying) Icons.Default.PlayArrow else Icons.Default.Pause
                    IosDestination.SYNC -> Icons.Default.Devices
                    IosDestination.SETTINGS -> Icons.Default.Settings
                }
            }

            val destinationLabel: (IosDestination) -> String = { dest ->
                if (dest == IosDestination.PLAYING) {
                    if (state.isPlaying) "Playing" else "Pausing"
                } else {
                    dest.label
                }
            }

            val activeScreenContent: @Composable () -> Unit = {
                when (destination) {
                    IosDestination.LIBRARY -> IosLibraryScreen(
                        state = state,
                        actions = actions,
                        searchQuery = sharedSearchQuery,
                        onSearchQueryChange = { sharedSearchQuery = it },
                        initialPlaylistName = pendingPlaylistJump,
                        onClearInitialPlaylist = { pendingPlaylistJump = null },
                        onJumpToPlaying = {
                            if (!isSplitPane) destination = IosDestination.PLAYING
                        }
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

            if (!useNavRail) {
                // Compact iPhone Portrait (< 600.dp): Bottom NavigationBar
                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = MaterialTheme.colorScheme.background,
                    contentWindowInsets = WindowInsets.safeDrawing,
                    bottomBar = {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            tonalElevation = 0.dp
                        ) {
                            allDestinations.forEach { dest ->
                                val icon = destinationIcon(dest)
                                val label = destinationLabel(dest)
                                NavigationBarItem(
                                    selected = destination == dest,
                                    onClick = { destination = dest },
                                    icon = {
                                        if (dest == IosDestination.SYNC && state.syncInvites.isNotEmpty()) {
                                            BadgedBox(badge = { Badge { Text("${state.syncInvites.size}") } }) {
                                                Icon(icon, contentDescription = label)
                                            }
                                        } else {
                                            Icon(icon, contentDescription = label)
                                        }
                                    },
                                    label = { Text(label, maxLines = 1) }
                                )
                            }
                        }
                    }
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        activeScreenContent()
                    }
                }
            } else {
                // Medium (600..839.dp) & Expanded iPad (>= 840.dp): Left NavigationRail + optional 2-Pane Split
                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = MaterialTheme.colorScheme.background,
                    contentWindowInsets = WindowInsets(0, 0, 0, 0)
                ) { padding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                    ) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            windowInsets = WindowInsets.safeDrawing.only(
                                WindowInsetsSides.Vertical + WindowInsetsSides.Start
                            )
                        ) {
                            Spacer(modifier = Modifier.weight(1f))
                            railDestinations.forEach { dest ->
                                val icon = destinationIcon(dest)
                                val label = destinationLabel(dest)
                                NavigationRailItem(
                                    selected = destination == dest,
                                    onClick = { destination = dest },
                                    icon = {
                                        if (dest == IosDestination.SYNC && state.syncInvites.isNotEmpty()) {
                                            BadgedBox(badge = { Badge { Text("${state.syncInvites.size}") } }) {
                                                Icon(icon, contentDescription = label)
                                            }
                                        } else {
                                            Icon(icon, contentDescription = label)
                                        }
                                    },
                                    label = { Text(label, maxLines = 1) }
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
                                    .windowInsetsPadding(
                                        WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical)
                                    )
                            ) {
                                activeScreenContent()
                            }

                            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))

                            Box(
                                modifier = Modifier
                                    .weight(0.42f)
                                    .widthIn(min = 320.dp, max = 480.dp)
                                    .fillMaxHeight()
                                    .windowInsetsPadding(
                                        WindowInsets.safeDrawing.only(
                                            WindowInsetsSides.Vertical + WindowInsetsSides.End
                                        )
                                    )
                            ) {
                                IosPlayingScreen(
                                    state = state,
                                    actions = actions,
                                    onJumpToLibrary = { destination = IosDestination.LIBRARY },
                                    onOpenPlaylist = { plName ->
                                        pendingPlaylistJump = plName
                                        destination = IosDestination.LIBRARY
                                    }
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .windowInsetsPadding(
                                        WindowInsets.safeDrawing.only(
                                            WindowInsetsSides.Vertical + WindowInsetsSides.End
                                        )
                                    )
                            ) {
                                activeScreenContent()
                            }
                        }
                    }
                }
            }
        }
    }
}
