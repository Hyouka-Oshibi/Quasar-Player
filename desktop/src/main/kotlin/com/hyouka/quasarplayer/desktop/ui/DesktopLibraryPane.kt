package com.hyouka.quasarplayer.desktop.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.hyouka.quasarplayer.data.Playlist
import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.desktop.DesktopAudioPlayer
import com.hyouka.quasarplayer.desktop.DesktopDownloadTask
import com.hyouka.quasarplayer.desktop.DesktopImportState
import com.hyouka.quasarplayer.desktop.DesktopLibraryRepository
import com.hyouka.quasarplayer.desktop.DesktopSettingsRepository
import kotlinx.coroutines.launch

data class DesktopLibraryJump(
    val id: Long = System.nanoTime(),
    val playlistName: String? = null,
    val scrollToTrackId: String? = null,
    val openPlaylistsTab: Boolean = false
)

enum class DesktopSortMode(val label: String) {
    DATE_ADDED("Date Added"),
    TITLE("Title"),
    ARTIST("Artist"),
    DURATION("Duration")
}

@Composable
fun DesktopLibraryPane(
    tracks: List<Track>,
    playlists: List<Playlist>,
    isScanning: Boolean,
    audioPlayer: DesktopAudioPlayer,
    libraryRepository: DesktopLibraryRepository,
    settingsRepository: DesktopSettingsRepository,
    importState: DesktopImportState,
    activeDownloads: List<DesktopDownloadTask> = emptyList(),
    jumpRequest: DesktopLibraryJump?,
    onJumpHandled: () -> Unit,
    onRescan: () -> Unit,
    onRefreshPlaylists: () -> Unit,
    onPlayTrackFromList: (tracks: List<Track>, index: Int, playlistName: String?) -> Unit,
    onFocusPlayingIfNarrow: () -> Unit,
    onQueuePlayNext: (Track) -> Unit,
    onShareTrack: (Track) -> Unit,
    onCopyTrackName: (Track) -> Unit,
    onFindInPlaylists: (Track) -> Unit,
    onRenameTrack: (Track) -> Unit,
    onAddTracksToPlaylist: (List<Track>) -> Unit,
    onDeleteTracks: (List<Track>) -> Unit,
    onOpenImportPlaylist: (String) -> Unit,
    onOpenSharedTrack: (String) -> Unit,
    onOpenSharePlaylist: (Playlist, List<Track>) -> Unit,
    onOpenActiveQueue: () -> Unit = {},
    onOpenImportReport: () -> Unit,
    onDismissImportSummary: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val playerState by audioPlayer.state.collectAsState()
    val settingsData by settingsRepository.data.collectAsState()
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableStateOf(0) } // 0 = Tracks, 1 = Playlists
    var openedPlaylistName by remember { mutableStateOf<String?>(null) }

    // Tracks tab state
    var searchQuery by remember { mutableStateOf("") }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var multiSelectMode by remember { mutableStateOf(false) }
    var selectedTrackIds by remember { mutableStateOf(setOf<String>()) }
    val tracksListState = rememberLazyListState()

    // Playlists tab dialogs
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var editingPlaylist by remember { mutableStateOf<Playlist?>(null) }
    var deletingPlaylist by remember { mutableStateOf<Playlist?>(null) }
    var addingSongsToPlaylist by remember { mutableStateOf<Playlist?>(null) }
    var playlistSearchQuery by remember { mutableStateOf("") }
    val playlistDetailListState = rememberLazyListState()

    val sortMode = remember(settingsData.savedSortMode) {
        try { DesktopSortMode.valueOf(settingsData.savedSortMode) } catch (_: Exception) { DesktopSortMode.DATE_ADDED }
    }
    val sortAscending = settingsData.savedSortAscending

    val tracksById = remember(tracks) { tracks.associateBy { it.id } }

    val filteredSortedTracks = remember(tracks, searchQuery, sortMode, sortAscending) {
        val filtered = PlaylistShareCodec.filterLibraryTracks(tracks, searchQuery)
        val sorted = when (sortMode) {
            DesktopSortMode.DATE_ADDED -> filtered.sortedBy { it.lastModified }
            DesktopSortMode.TITLE -> filtered.sortedBy { it.title.lowercase() }
            DesktopSortMode.ARTIST -> filtered.sortedBy { (it.artist ?: "").lowercase() }
            DesktopSortMode.DURATION -> filtered.sortedBy { it.durationMs }
        }
        if (sortAscending) sorted else sorted.reversed()
    }

    val openedPlaylist = remember(playlists, openedPlaylistName) {
        openedPlaylistName?.let { target ->
            playlists.firstOrNull { it.name.equals(target, ignoreCase = true) }
        }
    }

    // Handle external jump requests (from Playing pane's Show in Playlist / Show in Library / playlist header)
    LaunchedEffect(jumpRequest?.id, tracks, playlists) {
        val req = jumpRequest ?: return@LaunchedEffect
        if (!req.playlistName.isNullOrBlank()) {
            selectedTab = 1
            openedPlaylistName = req.playlistName
            playlistSearchQuery = ""
            if (!req.scrollToTrackId.isNullOrBlank()) {
                val pl = playlists.firstOrNull { it.name.equals(req.playlistName, ignoreCase = true) }
                val idx = pl?.trackIds?.indexOf(req.scrollToTrackId) ?: -1
                if (idx >= 0) {
                    scope.launch { playlistDetailListState.animateScrollToItem(idx) }
                }
            }
        } else if (req.openPlaylistsTab) {
            selectedTab = 1
            openedPlaylistName = null
        } else {
            selectedTab = 0
            openedPlaylistName = null
            searchQuery = ""
            if (!req.scrollToTrackId.isNullOrBlank()) {
                val idx = filteredSortedTracks.indexOfFirst { it.id == req.scrollToTrackId }
                if (idx >= 0) {
                    scope.launch { tracksListState.animateScrollToItem(idx) }
                }
            }
        }
        onJumpHandled()
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Inline Playlist Detail Mode (when a playlist is open)
        if (selectedTab == 1 && openedPlaylist != null) {
            val playlistTracks = remember(openedPlaylist, tracksById) {
                openedPlaylist.trackIds.mapNotNull { tracksById[it] }
            }
            val visiblePlaylistTracks = remember(playlistTracks, playlistSearchQuery) {
                val q = playlistSearchQuery.trim().lowercase()
                if (q.isEmpty()) playlistTracks else {
                    playlistTracks.filter {
                        it.title.lowercase().contains(q) || (it.artist?.lowercase()?.contains(q) == true)
                    }
                }
            }
            val totalDurationMs = remember(playlistTracks) { playlistTracks.sumOf { it.durationMs } }

            // Hero Header with subtle cosmic gradient wash
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
                                Color.Transparent
                            )
                        )
                    )
                    .padding(bottom = 10.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    IconButton(
                        onClick = { openedPlaylistName = null; playlistSearchQuery = "" },
                        modifier = Modifier.handCursor()
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Playlists")
                    }

                    Box(
                        modifier = Modifier
                            .shadow(10.dp, QuasarShapes.Control)
                            .clip(QuasarShapes.Control)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, QuasarShapes.Control)
                    ) {
                        DesktopTrackArt(
                            pathOrUrl = playlistTracks.firstOrNull()?.artworkPath,
                            size = 76.dp,
                            cornerRadius = QuasarShapes.ControlRadius
                        )
                    }

                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = openedPlaylist.name,
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val trackWord = if (playlistTracks.size == 1) "track" else "tracks"
                        val metaLine = buildString {
                            append("${playlistTracks.size} $trackWord • ${formatTotalDuration(totalDurationMs)}")
                            if (!openedPlaylist.author.isNullOrBlank()) append(" • by ${openedPlaylist.author}")
                        }
                        Text(
                            text = metaLine,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!openedPlaylist.note.isNullOrBlank()) {
                            Text(
                                text = "\"${openedPlaylist.note}\"",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    IconButton(onClick = { editingPlaylist = openedPlaylist }, modifier = Modifier.handCursor()) {
                        Icon(Icons.Default.Edit, contentDescription = "Edit Playlist")
                    }
                    IconButton(onClick = { onOpenSharePlaylist(openedPlaylist, playlistTracks) }, modifier = Modifier.handCursor()) {
                        Icon(Icons.Default.Share, contentDescription = "Share Playlist")
                    }
                }

                // Play / Add Songs / In-playlist search row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        shape = QuasarShapes.Control,
                        modifier = Modifier.height(52.dp).handCursor(),
                        onClick = {
                            if (playlistTracks.isNotEmpty()) {
                                onPlayTrackFromList(playlistTracks, 0, openedPlaylist.name)
                            }
                        },
                        enabled = playlistTracks.isNotEmpty()
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Play")
                    }
                    FilledTonalButton(
                        shape = QuasarShapes.Control,
                        modifier = Modifier.height(52.dp).handCursor(),
                        onClick = { addingSongsToPlaylist = openedPlaylist }
                    ) {
                        Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add Songs")
                    }
                    OutlinedTextField(
                        value = playlistSearchQuery,
                        onValueChange = { playlistSearchQuery = it },
                        placeholder = { Text("Filter in playlist...") },
                        singleLine = true,
                        shape = QuasarShapes.Control,
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        trailingIcon = {
                            if (playlistSearchQuery.isNotEmpty()) {
                                IconButton(onClick = { playlistSearchQuery = "" }, modifier = Modifier.handCursor()) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear", modifier = Modifier.size(16.dp))
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            if (visiblePlaylistTracks.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (playlistTracks.isEmpty()) "No songs in this playlist yet" else "No matching tracks",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                // Local mutable ordered list during drag for zero-jank 60fps spring swaps
                val canReorder = playlistSearchQuery.isBlank()
                var orderedPlaylistTracks by remember(openedPlaylist.name, playlistTracks) {
                    mutableStateOf(playlistTracks)
                }
                val displayedList = if (canReorder) orderedPlaylistTracks else visiblePlaylistTracks

                val reorderState = rememberDesktopSmoothReorderState(
                    listState = playlistDetailListState,
                    onMove = { fromIndex, toIndex ->
                        if (fromIndex in orderedPlaylistTracks.indices && toIndex in orderedPlaylistTracks.indices) {
                            val mutable = orderedPlaylistTracks.toMutableList()
                            val moved = mutable.removeAt(fromIndex)
                            mutable.add(toIndex, moved)
                            orderedPlaylistTracks = mutable
                        }
                    },
                    onDragEnd = {
                        openedPlaylist.trackIds.clear()
                        openedPlaylist.trackIds.addAll(orderedPlaylistTracks.map { it.id })
                        libraryRepository.savePlaylist(openedPlaylist)
                        onRefreshPlaylists()
                    }
                )

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .desktopSmoothReorderContainer(reorderState)
                ) {
                    LazyColumn(
                        state = playlistDetailListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 6.dp)
                    ) {
                        itemsIndexed(displayedList, key = { _, t -> t.id }) { idx, track ->
                            val isPlayingThis = playerState.currentTrack?.id == track.id
                            val isBeingDragged = reorderState.draggingKey == track.id

                            Box(
                                modifier = Modifier
                                    .then(
                                        if (!isBeingDragged) {
                                            Modifier.animateItem(
                                                fadeInSpec = null,
                                                fadeOutSpec = null,
                                                placementSpec = spring(
                                                    stiffness = Spring.StiffnessMediumLow,
                                                    dampingRatio = Spring.DampingRatioNoBouncy
                                                )
                                            )
                                        } else Modifier
                                    )
                                    .zIndex(if (isBeingDragged) 2f else 0f)
                                    .onPlaced { coords ->
                                        if (isBeingDragged) {
                                            reorderState.updateDraggedItemPlacement(
                                                key = track.id,
                                                placedTopInList = coords.positionInParent().y,
                                                heightPx = coords.size.height.toFloat()
                                            )
                                        }
                                    }
                                    .graphicsLayer {
                                        translationY = if (isBeingDragged) {
                                            reorderState.getDragTranslationY(track.id)
                                        } else 0f
                                        scaleX = if (isBeingDragged) 1.015f else 1f
                                        scaleY = if (isBeingDragged) 1.015f else 1f
                                    }
                            ) {
                                DesktopTrackRow(
                                    track = track,
                                    isCurrent = isPlayingThis,
                                    isPlaying = playerState.isPlaying,
                                    isSelected = false,
                                    isDragged = isBeingDragged,
                                    suppressHover = reorderState.isDragging,
                                    multiSelectMode = false,
                                    onClick = {
                                        if (isPlayingThis) {
                                            onFocusPlayingIfNarrow()
                                        } else {
                                            val startIdx = displayedList.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
                                            onPlayTrackFromList(displayedList, startIdx, openedPlaylist.name)
                                        }
                                    },
                                    onLongClick = {},
                                    trailingExtra = {
                                        if (canReorder) {
                                            Box(
                                                modifier = Modifier
                                                    .size(34.dp)
                                                    .desktopSmoothDragHandle(reorderState, track.id),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.DragHandle,
                                                    contentDescription = "Drag to reorder",
                                                    tint = if (isBeingDragged) MaterialTheme.colorScheme.primary
                                                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                        }
                                    },
                                    onQueuePlayNext = { onQueuePlayNext(track) },
                                    onShareTrack = { onShareTrack(track) },
                                    onCopyTrackName = { onCopyTrackName(track) },
                                    onFindInPlaylists = { onFindInPlaylists(track) },
                                    onRenameTrack = { onRenameTrack(track) },
                                    onAddToPlaylist = { onAddTracksToPlaylist(listOf(track)) },
                                    onDeleteTrack = { onDeleteTracks(listOf(track)) },
                                    onMoveToTop = if (idx > 0 && canReorder) {
                                        {
                                            val mutable = orderedPlaylistTracks.toMutableList()
                                            val item = mutable.removeAt(idx)
                                            mutable.add(0, item)
                                            orderedPlaylistTracks = mutable
                                            openedPlaylist.trackIds.clear()
                                            openedPlaylist.trackIds.addAll(mutable.map { it.id })
                                            libraryRepository.savePlaylist(openedPlaylist)
                                            onRefreshPlaylists()
                                            onShowMessage("Moved \"${track.title}\" to top")
                                        }
                                    } else null,
                                    onRemoveFromPlaylist = {
                                        libraryRepository.removeTrackFromPlaylist(openedPlaylist, track.id)
                                        onRefreshPlaylists()
                                        onShowMessage("Removed from ${openedPlaylist.name}")
                                    }
                                )
                            }
                        }
                    }

                    // Top & Bottom Mauve auto-scroll edge fade overlays with arrow icons
                    DesktopReorderAutoScrollOverlays(reorderState = reorderState)
                }
            }
        } else {
            // Top segmented tabs: Tracks | Playlists
            PrimaryTabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Tracks (${tracks.size})") }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Playlists (${playlists.size})") }
                )
            }

            // Unified Live Download / Playlist Queue Info Card (visible across Tracks & Playlists, clickable to expand)
            val standaloneDownloads = remember(activeDownloads) { activeDownloads.filterNot { it.fromPlaylistImport } }
            val showActiveCard = importState.isImporting || importState.queuedImports.isNotEmpty() || standaloneDownloads.isNotEmpty()
            if (showActiveCard) {
                Card(
                    shape = QuasarShapes.Control,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                        .clip(QuasarShapes.Control)
                        .handCursor()
                        .clickable { onOpenActiveQueue() }
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (standaloneDownloads.isNotEmpty()) {
                            val first = standaloneDownloads.first()
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    if (standaloneDownloads.size == 1) "Downloading \"${first.title}\""
                                    else "Downloading ${standaloneDownloads.size} songs",
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    first.status,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            if (first.progress >= 0f) {
                                LinearProgressIndicator(
                                    progress = { first.progress.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                        }

                        if (standaloneDownloads.isNotEmpty() && (importState.isImporting || importState.queuedImports.isNotEmpty())) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.16f))
                        }

                        if (importState.isImporting) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "Importing \"${importState.playlistName}\" (${importState.completedDownloads}/${importState.totalDownloads})",
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (importState.failedDownloads > 0) {
                                    Text(
                                        "${importState.failedDownloads} failed",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                            if (!importState.currentTitle.isNullOrBlank()) {
                                Text(
                                    importState.currentTitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            val progress = if (importState.totalDownloads > 0) {
                                importState.completedDownloads.toFloat() / importState.totalDownloads.toFloat()
                            } else 0f
                            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        }

                        if (importState.queuedImports.isNotEmpty()) {
                            val previewNames = importState.queuedImports.take(3).joinToString(", ") { it.targetPlaylistName }
                            val extra = if (importState.queuedImports.size > 3) " +${importState.queuedImports.size - 3} more" else ""
                            Text(
                                "Queued (${importState.queuedImports.size}): $previewNames$extra",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Text(
                            "Click to expand download queue",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // Preserved Completed / Error Summary Card (stays visible across tabs & while new imports run)
            if (importState.completedReports.isNotEmpty() || (!importState.isImporting && !importState.summaryMessage.isNullOrBlank())) {
                val reports = importState.completedReports
                val totalFailed = importState.totalFailedInReports
                val hasErrors = totalFailed > 0 || importState.failedEntries.isNotEmpty()
                val headline = when {
                    reports.size == 1 -> reports.first().summaryMessage
                    reports.size > 1 -> buildString {
                        append("${reports.size} playlists finished")
                        val totalImported = reports.sumOf { it.importedEntries.size }
                        append(" ($totalImported tracks")
                        if (totalFailed > 0) append(", $totalFailed failed")
                        append(")")
                    }
                    else -> importState.summaryMessage.orEmpty()
                }
                Card(
                    shape = QuasarShapes.Control,
                    colors = CardDefaults.cardColors(
                        containerColor = if (hasErrors) {
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f)
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        }
                    ),
                    border = BorderStroke(
                        1.dp,
                        if (hasErrors) MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
                        else MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp)
                        .clip(QuasarShapes.Control)
                        .handCursor()
                        .clickable { onOpenImportReport() }
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                headline,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (hasErrors) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                if (hasErrors) "Click to inspect imported songs & retry failed"
                                else "Click to view imported songs",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (hasErrors) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(onClick = onDismissImportSummary, modifier = Modifier.size(28.dp).handCursor()) {
                            Icon(Icons.Default.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            if (selectedTab == 0) {
                // TRACKS TAB
                Column(modifier = Modifier.fillMaxSize()) {
                    // Search + Sort + Actions row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Search, link or code") },
                            singleLine = true,
                            shape = QuasarShapes.Control,
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        Icon(Icons.Default.Close, contentDescription = "Clear")
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )

                        Box {
                            IconButton(onClick = { sortMenuExpanded = true }) {
                                Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort")
                            }
                            DropdownMenu(
                                expanded = sortMenuExpanded,
                                onDismissRequest = { sortMenuExpanded = false }
                            ) {
                                DesktopSortMode.entries.forEach { mode ->
                                    DropdownMenuItem(
                                        text = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(mode.label, modifier = Modifier.weight(1f))
                                                if (sortMode == mode) {
                                                    Icon(
                                                        if (sortAscending) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                        },
                                        onClick = {
                                            sortMenuExpanded = false
                                            if (sortMode == mode) {
                                                settingsRepository.setSort(mode.name, !sortAscending)
                                            } else {
                                                settingsRepository.setSort(mode.name, mode == DesktopSortMode.TITLE || mode == DesktopSortMode.ARTIST)
                                            }
                                        }
                                    )
                                }
                            }
                        }

                        IconButton(onClick = {
                            multiSelectMode = !multiSelectMode
                            if (!multiSelectMode) selectedTrackIds = emptySet()
                        }) {
                            Icon(
                                Icons.Default.Checklist,
                                contentDescription = "Multi-select",
                                tint = if (multiSelectMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        IconButton(onClick = onRescan, enabled = !isScanning) {
                            if (isScanning) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = "Rescan Folder")
                            }
                        }
                    }

                    // Multi-select action bar
                    if (multiSelectMode) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "${selectedTrackIds.size} selected",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = {
                                    selectedTrackIds = if (selectedTrackIds.size == filteredSortedTracks.size) {
                                        emptySet()
                                    } else {
                                        filteredSortedTracks.map { it.id }.toSet()
                                    }
                                }) {
                                    Text(if (selectedTrackIds.size == filteredSortedTracks.size) "None" else "All")
                                }
                                FilledTonalButton(
                                    shape = QuasarShapes.Control,
                                    onClick = {
                                        val chosen = tracks.filter { it.id in selectedTrackIds }
                                        if (chosen.isNotEmpty()) {
                                            onAddTracksToPlaylist(chosen)
                                            multiSelectMode = false
                                            selectedTrackIds = emptySet()
                                        }
                                    },
                                    enabled = selectedTrackIds.isNotEmpty()
                                ) {
                                    Text("Add to Playlist")
                                }
                                TextButton(
                                    onClick = {
                                        val chosen = tracks.filter { it.id in selectedTrackIds }
                                        if (chosen.isNotEmpty()) {
                                            onDeleteTracks(chosen)
                                            multiSelectMode = false
                                            selectedTrackIds = emptySet()
                                        }
                                    },
                                    enabled = selectedTrackIds.isNotEmpty()
                                ) {
                                    Text("Delete", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }

                    // Smart share-code & external playlist URL detection card in Library search bar
                    val detectedPlaylist = remember(searchQuery) { PlaylistShareCodec.decode(searchQuery) }
                    val detectedTrack = remember(searchQuery) { PlaylistShareCodec.decodeTrack(searchQuery) }
                    val detectedExternalPlaylist = remember(searchQuery, detectedPlaylist) {
                        if (detectedPlaylist == null) com.hyouka.quasarplayer.data.ExternalPlaylistParser.detectPlaylistUrl(searchQuery) else null
                    }
                    if (detectedPlaylist != null) {
                        Card(
                            shape = QuasarShapes.Control,
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Shared Playlist: ${detectedPlaylist.name}", fontWeight = FontWeight.SemiBold)
                                    Text("${detectedPlaylist.items.size} tracks", style = MaterialTheme.typography.bodySmall)
                                }
                                Button(
                                    shape = QuasarShapes.Control,
                                    onClick = {
                                        val code = searchQuery
                                        searchQuery = ""
                                        onOpenImportPlaylist(code)
                                    }
                                ) {
                                    Text("Import")
                                }
                            }
                        }
                    } else if (detectedExternalPlaylist != null) {
                        Card(
                            shape = QuasarShapes.Control,
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Playlist Detected", fontWeight = FontWeight.SemiBold)
                                    Text("Import & download missing tracks", style = MaterialTheme.typography.bodySmall)
                                }
                                Button(
                                    shape = QuasarShapes.Control,
                                    onClick = {
                                        val url = detectedExternalPlaylist.url
                                        searchQuery = ""
                                        onOpenImportPlaylist(url)
                                    }
                                ) {
                                    Text("Import")
                                }
                            }
                        }
                    } else if (detectedTrack != null) {
                        Card(
                            shape = QuasarShapes.Control,
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(Icons.Default.MusicNote, contentDescription = null)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Shared Song: ${detectedTrack.title}", fontWeight = FontWeight.SemiBold)
                                    Text("Tap to play or download", style = MaterialTheme.typography.bodySmall)
                                }
                                Button(
                                    shape = QuasarShapes.Control,
                                    onClick = {
                                        val code = searchQuery
                                        searchQuery = ""
                                        onOpenSharedTrack(code)
                                    }
                                ) {
                                    Text("Open")
                                }
                            }
                        }
                    }

                    if (filteredSortedTracks.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(
                                    Icons.Default.LibraryMusic,
                                    contentDescription = null,
                                    modifier = Modifier.size(48.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                )
                                Text(
                                    text = if (tracks.isEmpty()) "No local audio files found yet" else "No tracks match \"$searchQuery\"",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                if (tracks.isEmpty()) {
                                    Text(
                                        text = "Folder: ${settingsData.musicFolder}\nSearch & download songs or pick a music folder in Settings.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    } else {
                        LazyColumn(
                            state = tracksListState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 16.dp)
                        ) {
                            itemsIndexed(filteredSortedTracks, key = { _, t -> t.id }) { idx, track ->
                                val isCurrent = playerState.currentTrack?.id == track.id
                                DesktopTrackRow(
                                    track = track,
                                    isCurrent = isCurrent,
                                    isPlaying = playerState.isPlaying,
                                    isSelected = track.id in selectedTrackIds,
                                    multiSelectMode = multiSelectMode,
                                    onClick = {
                                        if (multiSelectMode) {
                                            selectedTrackIds = if (track.id in selectedTrackIds) {
                                                selectedTrackIds - track.id
                                            } else {
                                                selectedTrackIds + track.id
                                            }
                                        } else if (isCurrent) {
                                            onFocusPlayingIfNarrow()
                                        } else {
                                            onPlayTrackFromList(filteredSortedTracks, idx, null)
                                        }
                                    },
                                    onLongClick = {
                                        multiSelectMode = true
                                        selectedTrackIds = selectedTrackIds + track.id
                                    },
                                    onQueuePlayNext = { onQueuePlayNext(track) },
                                    onShareTrack = { onShareTrack(track) },
                                    onCopyTrackName = { onCopyTrackName(track) },
                                    onFindInPlaylists = { onFindInPlaylists(track) },
                                    onRenameTrack = { onRenameTrack(track) },
                                    onAddToPlaylist = { onAddTracksToPlaylist(listOf(track)) },
                                    onDeleteTrack = { onDeleteTracks(listOf(track)) }
                                )
                            }
                        }
                    }
                }
            } else {
                // PLAYLISTS TAB
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(shape = QuasarShapes.Control, onClick = { showCreatePlaylistDialog = true }) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("New Playlist")
                        }
                        FilledTonalButton(
                            shape = QuasarShapes.Control,
                            onClick = {
                                val clip = readClipboardText().orEmpty()
                                val initial = if (
                                    PlaylistShareCodec.decode(clip) != null ||
                                    com.hyouka.quasarplayer.data.ExternalPlaylistParser.detectPlaylistUrl(clip) != null
                                ) clip else ""
                                onOpenImportPlaylist(initial)
                            }
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Import Code")
                        }
                    }

                    if (playlists.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                            Text(
                                "No playlists yet. Create one or import a shared QPL1/QPL2 code.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        val pinnedList = playlists.filter { it.isPinned }
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(playlists, key = { it.name }) { playlist ->
                                val plTracks = playlist.trackIds.mapNotNull { tracksById[it] }
                                val totalMs = plTracks.sumOf { it.durationMs }
                                val pinnedIdx = if (playlist.isPinned) pinnedList.indexOfFirst { it.name == playlist.name } else -1
                                var menuOpen by remember { mutableStateOf(false) }
                                val cardInteraction = remember { MutableInteractionSource() }
                                val cardHovered by cardInteraction.collectIsHoveredAsState()
                                val cardBg by animateColorAsState(
                                    targetValue = if (cardHovered) MaterialTheme.colorScheme.surfaceContainerHigh
                                    else MaterialTheme.colorScheme.surfaceContainer,
                                    animationSpec = tween(150)
                                )
                                val cardBorder by animateColorAsState(
                                    targetValue = if (cardHovered) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                                    else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                                    animationSpec = tween(150)
                                )

                                Surface(
                                    shape = QuasarShapes.Control,
                                    color = cardBg,
                                    border = BorderStroke(1.dp, cardBorder),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(QuasarShapes.Control)
                                        .hoverable(cardInteraction)
                                        .handCursor()
                                        .onRightClick { menuOpen = true }
                                        .clickable { openedPlaylistName = playlist.name }
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        DesktopTrackArt(
                                            pathOrUrl = plTracks.firstOrNull()?.artworkPath,
                                            size = 54.dp,
                                            cornerRadius = QuasarShapes.SmallRadius
                                        )

                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                if (playlist.isPinned) {
                                                    Icon(
                                                        Icons.Default.PushPin,
                                                        contentDescription = "Pinned",
                                                        modifier = Modifier.size(15.dp),
                                                        tint = MaterialTheme.colorScheme.primary
                                                    )
                                                }
                                                Text(
                                                    playlist.name,
                                                    style = MaterialTheme.typography.titleMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            val trackWord = if (plTracks.size == 1) "track" else "tracks"
                                            val sub = buildString {
                                                append("${plTracks.size} $trackWord")
                                                if (totalMs > 0L) append(" • ${formatTotalDuration(totalMs)}")
                                                if (!playlist.author.isNullOrBlank()) append(" • by ${playlist.author}")
                                            }
                                            Text(
                                                sub,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (!playlist.note.isNullOrBlank()) {
                                                Text(
                                                    "\"${playlist.note}\"",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }

                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            if (playlist.isPinned && pinnedList.size > 1) {
                                                if (pinnedIdx > 0) {
                                                    IconButton(
                                                        onClick = {
                                                            val mutable = pinnedList.map { it.name }.toMutableList()
                                                            val item = mutable.removeAt(pinnedIdx)
                                                            mutable.add(pinnedIdx - 1, item)
                                                            libraryRepository.setPinnedPlaylistOrder(mutable)
                                                            onRefreshPlaylists()
                                                        },
                                                        modifier = Modifier.size(32.dp).handCursor()
                                                    ) {
                                                        Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move Pin Up", modifier = Modifier.size(18.dp))
                                                    }
                                                }
                                                if (pinnedIdx < pinnedList.lastIndex) {
                                                    IconButton(
                                                        onClick = {
                                                            val mutable = pinnedList.map { it.name }.toMutableList()
                                                            val item = mutable.removeAt(pinnedIdx)
                                                            mutable.add(pinnedIdx + 1, item)
                                                            libraryRepository.setPinnedPlaylistOrder(mutable)
                                                            onRefreshPlaylists()
                                                        },
                                                        modifier = Modifier.size(32.dp).handCursor()
                                                    ) {
                                                        Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move Pin Down", modifier = Modifier.size(18.dp))
                                                    }
                                                }
                                            }
                                            Box {
                                                IconButton(onClick = { menuOpen = true }, modifier = Modifier.handCursor()) {
                                                    Icon(Icons.Default.MoreVert, contentDescription = "Playlist Options")
                                                }
                                                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                                    DropdownMenuItem(
                                                        text = { Text(if (playlist.isPinned) "Unpin" else "Pin to Top") },
                                                        leadingIcon = { Icon(Icons.Default.PushPin, contentDescription = null) },
                                                        onClick = {
                                                            menuOpen = false
                                                            libraryRepository.setPlaylistPinned(playlist.name, !playlist.isPinned)
                                                            onRefreshPlaylists()
                                                        }
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("Edit Playlist") },
                                                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                                        onClick = { menuOpen = false; editingPlaylist = playlist }
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("Share Playlist") },
                                                        leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                                        onClick = { menuOpen = false; onOpenSharePlaylist(playlist, plTracks) }
                                                    )
                                                    HorizontalDivider()
                                                    DropdownMenuItem(
                                                        text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                                                        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                                        onClick = { menuOpen = false; deletingPlaylist = playlist }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Dialogs
    if (showCreatePlaylistDialog) {
        DesktopCreateOrEditPlaylistDialog(
            title = "Create Playlist",
            initialAuthor = settingsData.savedLastAuthor,
            confirmLabel = "Create",
            onDismiss = { showCreatePlaylistDialog = false },
            onConfirm = { name, author, note ->
                val unique = libraryRepository.generateUniquePlaylistName(name)
                if (!author.isNullOrBlank()) settingsRepository.setSavedLastAuthor(author)
                libraryRepository.savePlaylist(
                    Playlist(
                        name = unique,
                        created = System.currentTimeMillis(),
                        author = author,
                        note = note
                    )
                )
                onRefreshPlaylists()
                showCreatePlaylistDialog = false
                onShowMessage("Created playlist \"$unique\"")
            }
        )
    }

    editingPlaylist?.let { pl ->
        DesktopCreateOrEditPlaylistDialog(
            title = "Edit Playlist",
            initialName = pl.name,
            initialAuthor = pl.author.orEmpty(),
            initialNote = pl.note.orEmpty(),
            confirmLabel = "Save",
            onDismiss = { editingPlaylist = null },
            onConfirm = { newName, newAuthor, newNote ->
                val ok = libraryRepository.updatePlaylistDetails(pl, newName, newAuthor, newNote)
                if (ok) {
                    if (openedPlaylistName.equals(pl.name, ignoreCase = true)) {
                        openedPlaylistName = DesktopLibraryRepository.sanitizePlaylistName(newName)
                    }
                    onRefreshPlaylists()
                    onShowMessage("Playlist updated")
                } else {
                    onShowMessage("A playlist with that name already exists")
                }
                editingPlaylist = null
            }
        )
    }

    deletingPlaylist?.let { pl ->
        AlertDialog(
            onDismissRequest = { deletingPlaylist = null },
            shape = QuasarShapes.Container,
            title = { Text("Delete \"${pl.name}\"?") },
            text = { Text("This deletes the playlist file only. Your audio tracks will remain in your library.") },
            confirmButton = {
                Button(
                    shape = QuasarShapes.Control,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        libraryRepository.deletePlaylist(pl)
                        if (openedPlaylistName.equals(pl.name, ignoreCase = true)) {
                            openedPlaylistName = null
                        }
                        onRefreshPlaylists()
                        deletingPlaylist = null
                        onShowMessage("Deleted playlist \"${pl.name}\"")
                    }
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deletingPlaylist = null }, shape = QuasarShapes.Control) { Text("Cancel") }
            }
        )
    }

    addingSongsToPlaylist?.let { pl ->
        DesktopPickSongsForPlaylistDialog(
            playlistName = pl.name,
            allTracks = tracks,
            existingTrackIds = pl.trackIds.toSet(),
            onDismiss = { addingSongsToPlaylist = null },
            onConfirmAdd = { chosen ->
                val added = libraryRepository.addTracksToPlaylist(pl, chosen.map { it.id })
                onRefreshPlaylists()
                if (added > 0) {
                    onShowMessage("Added $added ${if (added == 1) "song" else "songs"} to \"${pl.name}\"")
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DesktopTrackRow(
    track: Track,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isSelected: Boolean,
    isDragged: Boolean = false,
    suppressHover: Boolean = false,
    multiSelectMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    trailingExtra: (@Composable () -> Unit)? = null,
    onQueuePlayNext: () -> Unit,
    onShareTrack: () -> Unit,
    onCopyTrackName: () -> Unit,
    onFindInPlaylists: () -> Unit,
    onRenameTrack: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onDeleteTrack: () -> Unit,
    onMoveToTop: (() -> Unit)? = null,
    onRemoveFromPlaylist: (() -> Unit)? = null
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val effectiveHover = isHovered && !suppressHover

    val rowBg by animateColorAsState(
        targetValue = when {
            isDragged -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
            isSelected -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.78f)
            isCurrent -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.48f)
            effectiveHover -> MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f)
            else -> Color.Transparent
        },
        animationSpec = if (isDragged || suppressHover) tween(0) else tween(140)
    )
    val rowBorderColor = when {
        isDragged -> MaterialTheme.colorScheme.primary
        isCurrent -> MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
        effectiveHover -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
        else -> Color.Transparent
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 2.dp)
            .clip(QuasarShapes.Control)
            .background(rowBg)
            .border(1.dp, rowBorderColor, QuasarShapes.Control)
            .hoverable(interactionSource)
            .handCursor()
            .onRightClick { if (!multiSelectMode) menuExpanded = true }
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (isCurrent) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(28.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(MaterialTheme.colorScheme.primary)
            )
        }

        if (multiSelectMode) {
            Checkbox(checked = isSelected, onCheckedChange = { onClick() })
        }

        DesktopTrackArt(pathOrUrl = track.artworkPath, size = 46.dp, cornerRadius = QuasarShapes.SmallRadius)

        Column(modifier = Modifier.weight(1f)) {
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

        if (isCurrent) {
            Icon(
                imageVector = if (isPlaying) Icons.Default.GraphicEq else Icons.Default.Pause,
                contentDescription = if (isPlaying) "Playing" else "Paused",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
        }

        if (track.durationMs > 0L) {
            Text(
                text = formatDurationMs(track.durationMs),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        trailingExtra?.invoke()

        if (!multiSelectMode) {
            Box {
                IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.MoreVert, contentDescription = "More", modifier = Modifier.size(20.dp))
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    DropdownMenuItem(
                        text = { Text("Play Next") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null) },
                        onClick = { menuExpanded = false; onQueuePlayNext() }
                    )
                    if (onMoveToTop != null) {
                        DropdownMenuItem(
                            text = { Text("Move to Top") },
                            leadingIcon = { Icon(Icons.Default.VerticalAlignTop, contentDescription = null) },
                            onClick = { menuExpanded = false; onMoveToTop() }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Share Song") },
                        leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                        onClick = { menuExpanded = false; onShareTrack() }
                    )
                    DropdownMenuItem(
                        text = { Text("Copy Name") },
                        leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                        onClick = { menuExpanded = false; onCopyTrackName() }
                    )
                    DropdownMenuItem(
                        text = { Text("Find in Playlists") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        onClick = { menuExpanded = false; onFindInPlaylists() }
                    )
                    DropdownMenuItem(
                        text = { Text("Rename") },
                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                        onClick = { menuExpanded = false; onRenameTrack() }
                    )
                    DropdownMenuItem(
                        text = { Text("Add to Playlist") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null) },
                        onClick = { menuExpanded = false; onAddToPlaylist() }
                    )
                    if (onRemoveFromPlaylist != null) {
                        DropdownMenuItem(
                            text = { Text("Remove from Playlist") },
                            leadingIcon = { Icon(Icons.Default.PlaylistRemove, contentDescription = null) },
                            onClick = { menuExpanded = false; onRemoveFromPlaylist() }
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Delete File", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { menuExpanded = false; onDeleteTrack() }
                    )
                }
            }
        }
    }
}
