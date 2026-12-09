package com.hyouka.quasarplayer.iosui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyouka.quasarplayer.data.Playlist
import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.hyouka.quasarplayer.data.Track

@Composable
fun IosLibraryScreen(
    state: IosUiSnapshot,
    actions: IosPlatformActions,
    initialPlaylistName: String? = null,
    onClearInitialPlaylist: () -> Unit = {},
    onJumpToPlaying: () -> Unit
) {
    var selectedSubTab by remember { mutableIntStateOf(0) } // 0 = Tracks, 1 = Playlists
    var query by remember { mutableStateOf("") }
    var openPlaylistName by remember { mutableStateOf<String?>(null) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var sheetTrack by remember { mutableStateOf<Track?>(null) }
    var playlistDialogTrack by remember { mutableStateOf<Track?>(null) }

    LaunchedEffect(initialPlaylistName) {
        if (!initialPlaylistName.isNullOrBlank()) {
            selectedSubTab = 1
            openPlaylistName = initialPlaylistName
            onClearInitialPlaylist()
        }
    }

    val openPlaylist = remember(openPlaylistName, state.playlists) {
        openPlaylistName?.let { name -> state.playlists.firstOrNull { it.name.equals(name, ignoreCase = true) } }
    }

    if (openPlaylist != null) {
        IosPlaylistDetailScreen(
            playlist = openPlaylist,
            state = state,
            actions = actions,
            onBack = { openPlaylistName = null },
            onJumpToPlaying = onJumpToPlaying
        )
        return
    }

    val filteredTracks = remember(state.tracks, query) {
        val q = query.trim()
        if (q.isEmpty()) state.tracks
        else state.tracks.filter {
            it.title.contains(q, ignoreCase = true) ||
                (it.artist?.contains(q, ignoreCase = true) == true)
        }
    }

    val detectedPlaylist = remember(query) { PlaylistShareCodec.decode(query) }
    val detectedTrack = remember(query) { PlaylistShareCodec.decodeTrack(query) }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Exact Android Material 3 TabRow (Tracks | Playlists)
            TabRow(selectedTabIndex = selectedSubTab) {
                Tab(
                    selected = selectedSubTab == 0,
                    onClick = { selectedSubTab = 0 },
                    text = { Text("Tracks (${state.tracks.size})") }
                )
                Tab(
                    selected = selectedSubTab == 1,
                    onClick = { selectedSubTab = 1 },
                    text = { Text("Playlists (${state.playlists.size})") }
                )
            }

            // Search + Import + Rescan bar (matches Android LibraryScreen)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = {
                        Text(
                            if (selectedSubTab == 0) "Search tracks or paste code..." else "Search playlists...",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { showImportDialog = true }) {
                    Icon(Icons.Default.Download, contentDescription = "Import Code", tint = MaterialTheme.colorScheme.primary)
                }
                IconButton(onClick = { actions.rescanLibrary() }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Rescan")
                }
            }

            // Import banner
            val imp = state.importBanner
            if (imp.isImporting) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Column(Modifier.weight(1f)) {
                            Text("Importing '${imp.playlistName}'", style = MaterialTheme.typography.labelLarge)
                            Text(
                                "${imp.completedCount}/${imp.totalCount} • ${imp.currentTitle}",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            } else if (!imp.summaryMessage.isNullOrBlank()) {
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(imp.summaryMessage, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { actions.dismissImportSummary() }) { Text("Dismiss") }
                    }
                }
            }

            // Smart QPL / QTR code detection card
            if (detectedPlaylist != null) {
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Shared Playlist: ${detectedPlaylist.name}", style = MaterialTheme.typography.titleSmall)
                            Text("${detectedPlaylist.items.size} tracks", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Button(onClick = {
                            query = ""
                            actions.importSharedPlaylist(detectedPlaylist)
                        }) { Text("Import") }
                    }
                }
            } else if (detectedTrack != null) {
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Shared Song: ${detectedTrack.title}", style = MaterialTheme.typography.titleSmall)
                            Text("Tap to download or play", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Button(onClick = {
                            query = ""
                            actions.importSingleSharedTrack(detectedTrack)
                        }) { Text("Get") }
                    }
                }
            }

            if (selectedSubTab == 0) {
                if (filteredTracks.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                            Icon(Icons.Default.LibraryMusic, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(8.dp))
                            Text(
                                if (state.tracks.isEmpty()) "No tracks yet" else "No matching tracks",
                                style = MaterialTheme.typography.titleMedium
                            )
                            if (state.tracks.isEmpty()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "Search & download songs or add audio files in Files -> On My iPhone -> Quasar Player.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        itemsIndexed(filteredTracks, key = { _, t -> t.id }) { idx, track ->
                            val isCurrent = state.currentTrack?.id == track.id
                            IosTrackRow(
                                track = track,
                                isCurrent = isCurrent,
                                isForeground = state.isForeground,
                                onClick = {
                                    if (isCurrent) onJumpToPlaying()
                                    else actions.playTracks(filteredTracks, idx, null)
                                },
                                onMoreClick = { sheetTrack = track }
                            )
                        }
                    }
                }
            } else {
                val tracksById = remember(state.tracks) { state.tracks.associateBy { it.id } }
                val filteredPlaylists = remember(state.playlists, query) {
                    val q = query.trim()
                    if (q.isEmpty()) state.playlists
                    else state.playlists.filter { it.name.contains(q, ignoreCase = true) }
                }
                if (filteredPlaylists.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.QueueMusic, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(8.dp))
                            Text("No playlists yet", style = MaterialTheme.typography.titleMedium)
                        }
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 84.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        itemsIndexed(filteredPlaylists, key = { _, p -> p.name }) { _, playlist ->
                            val plTracks = playlist.trackIds.mapNotNull { tracksById[it] }
                            val totalMs = plTracks.sumOf { it.durationMs }
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { openPlaylistName = playlist.name }
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    // First-song cover thumbnail on playlist icon (1:1 Android)
                                    IosTrackArt(
                                        pathOrUrl = plTracks.firstOrNull()?.artworkPath,
                                        isForeground = state.isForeground,
                                        size = 52.dp,
                                        cornerRadius = 10.dp
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            playlist.name,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            "${plTracks.size} songs • ${formatTotalDuration(totalMs)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        if (!playlist.author.isNullOrBlank()) {
                                            Text(
                                                "by ${playlist.author}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                    Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }

        if (selectedSubTab == 1) {
            FloatingActionButton(
                onClick = { showCreatePlaylist = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = "New Playlist")
            }
        }
    }

    if (showCreatePlaylist) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreatePlaylist = false },
            title = { Text("Create Playlist") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Playlist Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (name.isNotBlank()) actions.createPlaylist(name.trim(), emptyList())
                        showCreatePlaylist = false
                    },
                    enabled = name.isNotBlank()
                ) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showCreatePlaylist = false }) { Text("Cancel") } }
        )
    }

    if (showImportDialog) {
        var raw by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text("Import Share Code") },
            text = {
                OutlinedTextField(
                    value = raw,
                    onValueChange = { raw = it },
                    label = { Text("Paste QPL1 / QPL2 / QTR1 code") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val pl = PlaylistShareCodec.decode(raw)
                        val tr = PlaylistShareCodec.decodeTrack(raw)
                        if (pl != null) actions.importSharedPlaylist(pl)
                        else if (tr != null) actions.importSingleSharedTrack(tr)
                        showImportDialog = false
                    },
                    enabled = raw.isNotBlank()
                ) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { showImportDialog = false }) { Text("Cancel") } }
        )
    }

    val activeSheet = sheetTrack
    if (activeSheet != null) {
        IosTrackActionBottomSheet(
            track = activeSheet,
            isForeground = state.isForeground,
            onDismiss = { sheetTrack = null },
            onShare = {
                sheetTrack = null
                val enc = PlaylistShareCodec.encodeTrack(activeSheet) { it.sourceUrl }
                actions.shareText(PlaylistShareCodec.formatTrackShareMessage(activeSheet, enc.code))
            },
            onCopyName = {
                sheetTrack = null
                actions.copyToClipboard(activeSheet.title)
            },
            onAddToPlaylist = {
                sheetTrack = null
                playlistDialogTrack = activeSheet
            },
            onDelete = {
                sheetTrack = null
                actions.deleteTrack(activeSheet)
            }
        )
    }

    val plTarget = playlistDialogTrack
    if (plTarget != null) {
        IosAddToPlaylistDialog(
            track = plTarget,
            playlists = state.playlists,
            onDismiss = { playlistDialogTrack = null },
            onCreateAndAdd = { name ->
                actions.createPlaylist(name, listOf(plTarget.id))
                playlistDialogTrack = null
            },
            onAddToExisting = { plName ->
                actions.addTrackToPlaylist(plTarget, plName)
                playlistDialogTrack = null
            }
        )
    }
}

@Composable
private fun IosTrackRow(
    track: Track,
    isCurrent: Boolean,
    isForeground: Boolean,
    onClick: () -> Unit,
    onMoreClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
                else MaterialTheme.colorScheme.surfaceContainerLow
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        IosTrackArt(pathOrUrl = track.artworkPath, isForeground = isForeground, size = 48.dp, cornerRadius = 8.dp)
        Column(Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = track.artist ?: "Unknown Artist",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = formatMs(track.durationMs),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        IconButton(onClick = onMoreClick, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Default.MoreVert, contentDescription = "Options", modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun IosPlaylistDetailScreen(
    playlist: Playlist,
    state: IosUiSnapshot,
    actions: IosPlatformActions,
    onBack: () -> Unit,
    onJumpToPlaying: () -> Unit
) {
    val tracksById = remember(state.tracks) { state.tracks.associateBy { it.id } }
    val plTracks = remember(playlist, tracksById) { playlist.trackIds.mapNotNull { tracksById[it] } }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text(
                playlist.name,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = {
                actions.deletePlaylist(playlist.name)
                onBack()
            }) {
                Icon(Icons.Default.Delete, contentDescription = "Delete Playlist", tint = MaterialTheme.colorScheme.error)
            }
        }

        Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    IosTrackArt(
                        pathOrUrl = plTracks.firstOrNull()?.artworkPath,
                        isForeground = state.isForeground,
                        size = 64.dp,
                        cornerRadius = 12.dp
                    )
                    Column(Modifier.weight(1f)) {
                        Text(playlist.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${plTracks.size} tracks • ${formatTotalDuration(plTracks.sumOf { it.durationMs })}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { actions.playTracks(plTracks, 0, playlist.name) },
                        enabled = plTracks.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Play")
                    }
                    FilledTonalButton(
                        onClick = {
                            val enc = PlaylistShareCodec.encode(
                                playlistName = playlist.name,
                                tracks = plTracks,
                                author = playlist.author,
                                note = playlist.note,
                                readPurl = { it.sourceUrl }
                            )
                            actions.shareText(
                                PlaylistShareCodec.formatShareMessage(playlist.name, playlist.author, playlist.note, enc.code)
                            )
                        },
                        enabled = plTracks.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Share")
                    }
                }
            }
        }

        LazyColumn(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            itemsIndexed(plTracks, key = { idx, t -> "${t.id}_$idx" }) { idx, track ->
                val isCurrent = state.currentTrack?.id == track.id
                IosTrackRow(
                    track = track,
                    isCurrent = isCurrent,
                    isForeground = state.isForeground,
                    onClick = {
                        if (isCurrent) onJumpToPlaying()
                        else actions.playTracks(plTracks, idx, playlist.name)
                    },
                    onMoreClick = {
                        val updated = plTracks.filterIndexed { i, _ -> i != idx }.map { it.id }
                        actions.updatePlaylistTrackOrder(playlist.name, updated)
                    }
                )
            }
        }
    }
}
