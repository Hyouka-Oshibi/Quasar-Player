package com.hyouka.quasarplayer.ui.library

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.ui.draw.shadow
import org.burnoutcrew.reorderable.*
import com.hyouka.quasarplayer.data.DeleteResult
import com.hyouka.quasarplayer.data.LibraryRepository
import com.hyouka.quasarplayer.data.Playlist
import com.hyouka.quasarplayer.data.PlaylistImportPlan
import com.hyouka.quasarplayer.data.PlaylistImporter
import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.playback.PlayerController
import com.hyouka.quasarplayer.ui.common.TrackArt
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class LibraryTab {
    TRACKS, PLAYLISTS
}

enum class SortMode {
    NAME, DATE_ADDED
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(
    libraryRepository: LibraryRepository,
    playerController: PlayerController,
    playlistImporter: PlaylistImporter,
    pendingOpenPlaylistName: String? = null,
    onPendingOpenPlaylistHandled: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboardController = LocalSoftwareKeyboardController.current
    var isRefreshing by remember { mutableStateOf(false) }

    var searchQuery by remember { mutableStateOf(libraryRepository.savedSearchQuery) }
    var sortMode by remember { 
        mutableStateOf(
            try { 
                SortMode.valueOf(libraryRepository.savedSortMode) 
            } catch (_: Exception) {
                SortMode.DATE_ADDED 
            }
        ) 
    }
    var sortAscending by remember {
        mutableStateOf(libraryRepository.savedSortAscending)
    }

    var selectedTab by remember { mutableStateOf(LibraryTab.TRACKS) }
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var playlists by remember { mutableStateOf<List<Playlist>>(emptyList()) }

    // Sync search query changes from other screens
    LaunchedEffect(libraryRepository.savedSearchQuery) {
        if (searchQuery != libraryRepository.savedSearchQuery) {
            searchQuery = libraryRepository.savedSearchQuery
        }
    }

    // Multi-Selection State
    var isSelectionMode by remember { mutableStateOf(false) }
    var selectedTrackIds by remember { mutableStateOf(setOf<String>()) }
    var showBatchDeleteConfirmation by remember { mutableStateOf(false) }
    var showBatchAddToPlaylistDialog by remember { mutableStateOf(false) }

    // Dialog & Sheet States
    var trackForActionSheet by remember { mutableStateOf<Track?>(null) }
    var trackToDelete by remember { mutableStateOf<Track?>(null) }
    var playlistForDetailSheet by remember { mutableStateOf<Playlist?>(null) }
    var playlistForActionSheet by remember { mutableStateOf<Playlist?>(null) }
    var playlistToEdit by remember { mutableStateOf<Playlist?>(null) }
    var playlistToShare by remember { mutableStateOf<Playlist?>(null) }
    var playlistToDelete by remember { mutableStateOf<Playlist?>(null) }
    var showRenameDialog by remember { mutableStateOf<Track?>(null) }
    var showAddToPlaylistDialog by remember { mutableStateOf<Track?>(null) }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var pendingImportPlan by remember { mutableStateOf<PlaylistImportPlan?>(null) }
    var pendingImportName by remember { mutableStateOf("") }
    var pendingConsentTracks by remember { mutableStateOf<List<Track>?>(null) }

    val importProgress by playlistImporter.progress.collectAsState()
    val importerLibraryVersion by playlistImporter.libraryVersion.collectAsState()
    val playerState by playerController.state.collectAsState()

    val refreshLibrary: () -> Unit = {
        scope.launch(Dispatchers.IO) {
            val loadedTracks = libraryRepository.loadCachedIndex().ifEmpty {
                libraryRepository.scanLibrary()
            }
            val loadedPlaylists = libraryRepository.listPlaylists()
            withContext(Dispatchers.Main) {
                tracks = loadedTracks
                playlists = loadedPlaylists
            }
        }
    }

    val openSharePlaylistDialog: (Playlist) -> Unit = { targetPlaylist ->
        val orderedCount = targetPlaylist.trackIds.distinct().count { id -> tracks.any { it.id == id } }
        if (orderedCount == 0) {
            Toast.makeText(context, "Cannot share an empty playlist", Toast.LENGTH_SHORT).show()
        } else {
            playlistToShare = targetPlaylist
        }
    }

    val executePlaylistShare: (Playlist, String, String?, String?, Boolean) -> Unit =
        { targetPlaylist, shareName, authorInput, noteInput, useShareSheet ->
            scope.launch(Dispatchers.IO) {
                val orderedTracks = targetPlaylist.trackIds
                    .distinct()
                    .mapNotNull { id -> tracks.find { it.id == id } }
                if (orderedTracks.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Cannot share an empty playlist", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    val cleanName = shareName.trim().ifEmpty { targetPlaylist.name }
                    val cleanAuthor = authorInput?.trim()?.ifEmpty { null }
                    val cleanNote = noteInput?.trim()?.ifEmpty { null }
                    if (cleanAuthor != null) {
                        libraryRepository.savedLastAuthor = cleanAuthor
                    }
                    val encoded = PlaylistShareCodec.encode(
                        playlistName = cleanName,
                        tracks = orderedTracks,
                        author = cleanAuthor,
                        note = cleanNote,
                        readPurl = { libraryRepository.readOpusPurl(it) }
                    )
                    withContext(Dispatchers.Main) {
                        if (useShareSheet) {
                            val shareText = PlaylistShareCodec.formatShareMessage(
                                playlistName = cleanName,
                                author = cleanAuthor,
                                note = cleanNote,
                                code = encoded.code
                            )
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, cleanName)
                                putExtra(Intent.EXTRA_TEXT, shareText)
                            }
                            context.startActivity(Intent.createChooser(sendIntent, "Share Playlist"))
                        } else {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("Quasar Playlist", encoded.code))
                            val msg = if (encoded.localOnlyCount > 0) {
                                "Copied share code (${encoded.downloadableCount} online, ${encoded.localOnlyCount} local-only)"
                            } else {
                                "Copied share code (${encoded.totalCount} tracks, ${encoded.code.length} chars)"
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }

    LaunchedEffect(importerLibraryVersion) {
        if (importerLibraryVersion > 0L) {
            refreshLibrary()
        }
    }

    val deleteIntentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val tracksToFinalize = pendingConsentTracks
        pendingConsentTracks = null
        if (result.resultCode == Activity.RESULT_OK && !tracksToFinalize.isNullOrEmpty()) {
            scope.launch(Dispatchers.IO) {
                libraryRepository.finalizeTracksDeletion(tracksToFinalize)
                val deletedIds = tracksToFinalize.map { it.id }.toSet()
                if (playerController.state.value.currentTrack?.id in deletedIds) {
                    playerController.skipToNext()
                }
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Deleted ${tracksToFinalize.size} track(s)", Toast.LENGTH_SHORT).show()
                    refreshLibrary()
                }
            }
        } else {
            Toast.makeText(context, "Deletion cancelled", Toast.LENGTH_SHORT).show()
        }
    }

    val performDeleteTracks: (List<Track>) -> Unit = { targetTracks ->
        if (targetTracks.isNotEmpty()) {
            scope.launch(Dispatchers.IO) {
                val result = libraryRepository.deleteTracks(targetTracks)
                withContext(Dispatchers.Main) {
                    when (result) {
                        is DeleteResult.Success -> {
                            val deletedIds = targetTracks.map { it.id }.toSet()
                            if (playerController.state.value.currentTrack?.id in deletedIds) {
                                playerController.skipToNext()
                            }
                            Toast.makeText(context, "Deleted ${result.deletedCount} track(s)", Toast.LENGTH_SHORT).show()
                            refreshLibrary()
                        }
                        is DeleteResult.RequiresConsent -> {
                            pendingConsentTracks = result.pendingTracks
                            val request = IntentSenderRequest.Builder(result.intentSender).build()
                            deleteIntentLauncher.launch(request)
                        }
                        is DeleteResult.Failed -> {
                            Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                            refreshLibrary()
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshLibrary()
    }

    LaunchedEffect(pendingOpenPlaylistName) {
        val targetName = pendingOpenPlaylistName ?: return@LaunchedEffect
        selectedTab = LibraryTab.PLAYLISTS
        val (loadedTracks, loadedPlaylists) = withContext(Dispatchers.IO) {
            val t = libraryRepository.loadCachedIndex().ifEmpty { libraryRepository.scanLibrary() }
            val p = libraryRepository.listPlaylists()
            t to p
        }
        tracks = loadedTracks
        playlists = loadedPlaylists
        val matched = loadedPlaylists.firstOrNull {
            it.name.equals(targetName, ignoreCase = true)
        }
        if (matched != null) {
            playlistForDetailSheet = matched
        }
        onPendingOpenPlaylistHandled()
    }

    val filteredAndSortedTracks = remember(tracks, searchQuery, sortMode, sortAscending) {
        val filtered = if (searchQuery.isBlank()) tracks else tracks.filter {
            it.title.contains(searchQuery, ignoreCase = true) ||
            (it.artist?.contains(searchQuery, ignoreCase = true) == true)
        }
        when (sortMode) {
            SortMode.DATE_ADDED -> {
                if (sortAscending) filtered.sortedBy { it.lastModified }
                else filtered.sortedByDescending { it.lastModified }
            }
            SortMode.NAME -> {
                if (sortAscending) filtered.sortedBy { it.title.lowercase() }
                else filtered.sortedByDescending { it.title.lowercase() }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        // Multi-Select Action Bar (shown when tracks are selected)
        if (isSelectionMode) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = {
                            isSelectionMode = false
                            selectedTrackIds = emptySet()
                        }) {
                            Icon(Icons.Default.Close, contentDescription = "Exit Selection")
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "${selectedTrackIds.size} Selected",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // Select All / Deselect All
                        IconButton(onClick = {
                            if (selectedTrackIds.size == filteredAndSortedTracks.size) {
                                selectedTrackIds = emptySet()
                            } else {
                                selectedTrackIds = filteredAndSortedTracks.map { it.id }.toSet()
                            }
                        }) {
                            Icon(
                                if (selectedTrackIds.size == filteredAndSortedTracks.size) Icons.Default.SelectAll else Icons.Default.DoneAll,
                                contentDescription = "Select All"
                            )
                        }

                        // Add Selected to Playlist
                        IconButton(
                            onClick = { showBatchAddToPlaylistDialog = true },
                            enabled = selectedTrackIds.isNotEmpty()
                        ) {
                            Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = "Add Selected to Playlist")
                        }

                        // Delete Selected
                        IconButton(
                            onClick = { showBatchDeleteConfirmation = true },
                            enabled = selectedTrackIds.isNotEmpty()
                        ) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "Delete Selected",
                                tint = if (selectedTrackIds.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                            )
                        }
                    }
                }
            }
        }

        // Search Bar (Persistent search term across tabs)
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { newQuery ->
                searchQuery = newQuery
                libraryRepository.savedSearchQuery = newQuery
            },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Search") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = {
                        searchQuery = ""
                        libraryRepository.savedSearchQuery = ""
                    }) {
                        Icon(Icons.Default.Clear, contentDescription = "Clear")
                    }
                }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = { keyboardController?.hide() }
            )
        )

        Spacer(modifier = Modifier.height(16.dp))

        // Segmented Control Tabs
        PrimaryTabRow(selectedTabIndex = selectedTab.ordinal) {
            Tab(
                selected = selectedTab == LibraryTab.TRACKS,
                onClick = { selectedTab = LibraryTab.TRACKS },
                text = { Text("Tracks (${filteredAndSortedTracks.size})") }
            )
            Tab(
                selected = selectedTab == LibraryTab.PLAYLISTS,
                onClick = { selectedTab = LibraryTab.PLAYLISTS },
                text = { Text("Playlists (${playlists.size})") }
            )
        }

        // Tab Content
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = {
                scope.launch {
                    isRefreshing = true
                    libraryRepository.scanLibrary()
                    refreshLibrary()
                    isRefreshing = false
                }
            },
            modifier = Modifier.weight(1f).fillMaxWidth()
        ) {
            when (selectedTab) {
            LibraryTab.TRACKS -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = {
                                sortMode = if (sortMode == SortMode.DATE_ADDED) SortMode.NAME else SortMode.DATE_ADDED
                                libraryRepository.savedSortMode = sortMode.name
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.Sort,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (sortMode == SortMode.DATE_ADDED) "Date Added" else "Name", maxLines = 1)
                        }

                        OutlinedButton(
                            onClick = {
                                sortAscending = !sortAscending
                                libraryRepository.savedSortAscending = sortAscending
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                if (sortAscending) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (sortAscending) "Ascending" else "Descending", maxLines = 1)
                        }
                    }

                    if (filteredAndSortedTracks.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(if (searchQuery.isBlank()) "No tracks found in Music/QuasarPlayer" else "No matching tracks")
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(filteredAndSortedTracks) { index, track ->
                            val isSelected = selectedTrackIds.contains(track.id)

                            ListItem(
                                headlineContent = {
                                    Text(
                                        text = track.title,
                                        maxLines = 1,
                                        modifier = Modifier.basicMarquee()
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        "${track.artist ?: "Unknown Artist"} • ${formatMs(track.durationMs)}",
                                        maxLines = 1
                                    )
                                },
                                leadingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (isSelectionMode) {
                                            Checkbox(
                                                checked = isSelected,
                                                onCheckedChange = { checked ->
                                                    selectedTrackIds = if (checked) {
                                                        selectedTrackIds + track.id
                                                    } else {
                                                        selectedTrackIds - track.id
                                                    }
                                                }
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                        }
                                        TrackArt(
                                            track = track,
                                            modifier = Modifier.size(48.dp),
                                            iconSize = 24.dp
                                        )
                                    }
                                },
                                modifier = Modifier.combinedClickable(
                                    onClick = {
                                        if (isSelectionMode) {
                                            selectedTrackIds = if (isSelected) {
                                                selectedTrackIds - track.id
                                            } else {
                                                selectedTrackIds + track.id
                                            }
                                        } else {
                                            playerController.playTrackList(filteredAndSortedTracks, index)
                                        }
                                    },
                                    onLongClick = {
                                        if (!isSelectionMode) {
                                            trackForActionSheet = track
                                        }
                                    }
                                )
                            )
                            HorizontalDivider()
                        }
                    }
                }
                }
            }

            LibraryTab.PLAYLISTS -> {
                val pinnedCount = playlists.count { it.isPinned }
                val playlistReorderState = rememberReorderableLazyListState(
                    onMove = { from, to ->
                        val currentPinnedCount = playlists.count { it.isPinned }
                        if (from.index < currentPinnedCount && to.index < currentPinnedCount) {
                            val updated = playlists.toMutableList().apply {
                                add(to.index, removeAt(from.index))
                            }
                            playlists = updated
                        }
                    },
                    canDragOver = { draggedOver, dragging ->
                        val currentPinnedCount = playlists.count { it.isPinned }
                        draggedOver.index < currentPinnedCount && dragging.index < currentPinnedCount
                    },
                    onDragEnd = { _, _ ->
                        val orderedPinned = playlists.filter { it.isPinned }
                        scope.launch(Dispatchers.IO) {
                            libraryRepository.setPinnedPlaylistOrder(orderedPinned)
                        }
                    }
                )

                Column(modifier = Modifier.fillMaxSize()) {
                    OutlinedButton(
                        onClick = { showCreatePlaylistDialog = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Create Playlist")
                    }

                    importProgress?.let { progress ->
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (progress.isFinished) "Imported '${progress.playlistName}'" else "Importing '${progress.playlistName}'",
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            modifier = Modifier.basicMarquee()
                                        )
                                        Text(
                                            text = progress.currentLabel,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            modifier = Modifier.basicMarquee()
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            if (progress.isFinished) {
                                                playlistImporter.dismissProgress()
                                            } else {
                                                playlistImporter.cancelImport()
                                                Toast.makeText(context, "Import cancelled", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    ) {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = if (progress.isFinished) "Dismiss" else "Cancel Import"
                                        )
                                    }
                                }
                                if (!progress.isFinished && progress.totalToDownload > 0) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    val fraction = ((progress.downloadedCount + progress.failedCount).toFloat() / progress.totalToDownload.toFloat()).coerceIn(0f, 1f)
                                    LinearProgressIndicator(
                                        progress = { fraction },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }

                    if (playlists.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("No playlists created yet")
                        }
                    } else {
                        LazyColumn(
                            state = playlistReorderState.listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .reorderable(playlistReorderState)
                        ) {
                            itemsIndexed(playlists, key = { _, item -> "${item.name.lowercase()}_${item.uri.orEmpty()}" }) { index, playlist ->
                                ReorderableItem(playlistReorderState, key = "${playlist.name.lowercase()}_${playlist.uri.orEmpty()}") { isDragging ->
                                    val elevation by animateDpAsState(if (isDragging) 8.dp else 0.dp)
                                    val playlistTracks = tracks.filter { playlist.trackIds.contains(it.id) }
                                    val totalDurationMs = playlistTracks.sumOf { it.durationMs }
                                    val durationText = formatPlaylistDuration(totalDurationMs)
                                    val countAndDuration = if (playlistTracks.isEmpty()) "0 tracks" else "${playlistTracks.size} tracks • $durationText"
                                    val subtitleText = if (!playlist.author.isNullOrBlank()) {
                                        "by ${playlist.author} • $countAndDuration"
                                    } else {
                                        countAndDuration
                                    }

                                    ListItem(
                                        headlineContent = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(
                                                    text = playlist.name,
                                                    maxLines = 1,
                                                    modifier = Modifier
                                                        .weight(1f, fill = false)
                                                        .basicMarquee()
                                                )
                                                if (playlist.isPinned) {
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Icon(
                                                        imageVector = Icons.Default.PushPin,
                                                        contentDescription = "Pinned",
                                                        tint = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                        },
                                        supportingContent = { Text(subtitleText) },
                                        leadingContent = {
                                            Icon(
                                                Icons.AutoMirrored.Filled.QueueMusic,
                                                contentDescription = null,
                                                tint = if (playlist.isPinned) MaterialTheme.colorScheme.primary else LocalContentColor.current
                                            )
                                        },
                                        trailingContent = {
                                            if (playlist.isPinned) {
                                                Icon(
                                                    Icons.Default.DragHandle,
                                                    contentDescription = "Reorder Pinned Playlist",
                                                    modifier = Modifier
                                                        .detectReorder(playlistReorderState)
                                                        .padding(8.dp)
                                                )
                                            }
                                        },
                                        modifier = Modifier
                                            .shadow(elevation)
                                            .background(MaterialTheme.colorScheme.surface)
                                            .combinedClickable(
                                                onClick = {
                                                    playlistForDetailSheet = playlist
                                                },
                                                onLongClick = {
                                                    playlistForActionSheet = playlist
                                                }
                                            )
                                    )
                                    if (playlist.isPinned && index == pinnedCount - 1 && pinnedCount < playlists.size) {
                                        HorizontalDivider(
                                            thickness = 2.dp,
                                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                                        )
                                    } else {
                                        HorizontalDivider()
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

    // Playlist Detail & Editing Bottom Sheet
    playlistForDetailSheet?.let { activePlaylist ->
        var playlistTracks by remember(activePlaylist.name, activePlaylist.uri) {
            mutableStateOf(activePlaylist.trackIds.distinct().mapNotNull { id -> tracks.find { it.id == id } })
        }
        var hasModifiedTracks by remember(activePlaylist.name, activePlaylist.uri) {
            mutableStateOf(false)
        }
        val totalDurationMs = playlistTracks.sumOf { it.durationMs }
        val durationText = formatPlaylistDuration(totalDurationMs)
        val countAndDuration = if (playlistTracks.isEmpty()) "0 tracks" else "${playlistTracks.size} tracks • $durationText"
        val subtitleText = if (!activePlaylist.author.isNullOrBlank()) {
            "by ${activePlaylist.author} • $countAndDuration"
        } else {
            countAndDuration
        }

        val reorderState = rememberReorderableLazyListState(onMove = { from, to ->
            val updated = playlistTracks.toMutableList().apply {
                add(to.index, removeAt(from.index))
            }
            playlistTracks = updated
            activePlaylist.trackIds.clear()
            activePlaylist.trackIds.addAll(updated.map { it.id }.distinct())
            hasModifiedTracks = true
        })

        val saveAndDismiss = {
            if (hasModifiedTracks) {
                scope.launch(Dispatchers.IO) {
                    activePlaylist.trackIds.clear()
                    activePlaylist.trackIds.addAll(playlistTracks.map { it.id }.distinct())
                    libraryRepository.savePlaylist(activePlaylist)
                    val loadedPlaylists = libraryRepository.listPlaylists()
                    withContext(Dispatchers.Main) {
                        playlists = loadedPlaylists
                    }
                }
            }
            playlistForDetailSheet = null
        }

        ModalBottomSheet(
            onDismissRequest = { saveAndDismiss() },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            modifier = Modifier.fillMaxHeight()
        ) {
            Column(
                modifier = Modifier.fillMaxSize()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = activePlaylist.name,
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.basicMarquee()
                        )
                        Text(
                            text = subtitleText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (!activePlaylist.note.isNullOrBlank()) {
                            Text(
                                text = "\"${activePlaylist.note}\"",
                                style = MaterialTheme.typography.bodySmall,
                                fontStyle = FontStyle.Italic,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { openSharePlaylistDialog(activePlaylist) },
                            enabled = playlistTracks.isNotEmpty()
                        ) {
                            Icon(Icons.Default.Share, contentDescription = "Share Playlist")
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Button(
                            onClick = {
                                if (playlistTracks.isNotEmpty()) {
                                    playerController.playTrackList(playlistTracks, 0, playlistName = activePlaylist.name)
                                    saveAndDismiss()
                                } else {
                                    Toast.makeText(context, "Playlist is empty", Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = playlistTracks.isNotEmpty()
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Play All")
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                if (playlistTracks.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("No tracks in this playlist")
                    }
                } else {
                    LazyColumn(
                        state = reorderState.listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .reorderable(reorderState)
                    ) {
                        items(playlistTracks, key = { it.id }) { pTrack ->
                            ReorderableItem(reorderState, key = pTrack.id) { isDragging ->
                                val elevation by animateDpAsState(if (isDragging) 8.dp else 0.dp)
                                
                                ListItem(
                                    headlineContent = {
                                        Text(
                                            text = pTrack.title,
                                            maxLines = 1,
                                            modifier = Modifier.basicMarquee()
                                        )
                                    },
                                    supportingContent = {
                                        Text(
                                            text = pTrack.artist ?: "Unknown Artist",
                                            maxLines = 1
                                        )
                                    },
                                    leadingContent = {
                                        TrackArt(
                                            track = pTrack,
                                            modifier = Modifier.size(40.dp),
                                            iconSize = 20.dp
                                        )
                                    },
                                    trailingContent = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            IconButton(
                                                onClick = {
                                                    val updated = playlistTracks.toMutableList()
                                                    updated.remove(pTrack)
                                                    playlistTracks = updated
                                                    activePlaylist.trackIds.clear()
                                                    activePlaylist.trackIds.addAll(updated.map { it.id }.distinct())
                                                    hasModifiedTracks = true
                                                    scope.launch(Dispatchers.IO) {
                                                        libraryRepository.savePlaylist(activePlaylist)
                                                        val loadedPlaylists = libraryRepository.listPlaylists()
                                                        withContext(Dispatchers.Main) {
                                                            playlists = loadedPlaylists
                                                        }
                                                    }
                                                }
                                            ) {
                                                Icon(
                                                    Icons.Default.Close,
                                                    contentDescription = "Remove from Playlist",
                                                    tint = MaterialTheme.colorScheme.error
                                                )
                                            }
                                            Icon(
                                                Icons.Default.DragHandle,
                                                contentDescription = "Reorder",
                                                modifier = Modifier.detectReorder(reorderState)
                                            )
                                        }
                                    },
                                    modifier = Modifier
                                        .shadow(elevation)
                                        .background(MaterialTheme.colorScheme.surface)
                                        .combinedClickable(
                                            onClick = {
                                                val pIndex = playlistTracks.indexOf(pTrack)
                                                playerController.playTrackList(playlistTracks, pIndex, playlistName = activePlaylist.name)
                                                saveAndDismiss()
                                            },
                                            onLongClick = {
                                                trackForActionSheet = pTrack
                                            }
                                        )
                                )
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        }
    }

    // Playlist Long-Press Action Sheet
    playlistForActionSheet?.let { targetPlaylist ->
        val pTracks = tracks.filter { targetPlaylist.trackIds.contains(it.id) }
        val pCountAndDur = if (pTracks.isEmpty()) "0 tracks" else "${pTracks.size} tracks • ${formatPlaylistDuration(pTracks.sumOf { it.durationMs })}"
        val pSubtitle = if (!targetPlaylist.author.isNullOrBlank()) {
            "by ${targetPlaylist.author} • $pCountAndDur"
        } else {
            pCountAndDur
        }

        ModalBottomSheet(onDismissRequest = { playlistForActionSheet = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp)
            ) {
                Text(
                    text = targetPlaylist.name,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.basicMarquee()
                )
                Text(
                    text = pSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(16.dp))

                // Pin / Unpin Playlist
                ListItem(
                    headlineContent = { Text(if (targetPlaylist.isPinned) "Unpin Playlist" else "Pin to Top") },
                    leadingContent = { Icon(Icons.Default.PushPin, contentDescription = null) },
                    colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    modifier = Modifier.combinedClickable(
                        onClick = {
                            val nextPinned = !targetPlaylist.isPinned
                            playlistForActionSheet = null
                            scope.launch(Dispatchers.IO) {
                                libraryRepository.setPlaylistPinned(targetPlaylist, nextPinned)
                                val loadedPlaylists = libraryRepository.listPlaylists()
                                withContext(Dispatchers.Main) {
                                    playlists = loadedPlaylists
                                    Toast.makeText(
                                        context,
                                        if (nextPinned) "Pinned '${targetPlaylist.name}' to top" else "Unpinned '${targetPlaylist.name}'",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    )
                )

                // Edit Playlist (Name, Author, Note)
                ListItem(
                    headlineContent = { Text("Edit Playlist") },
                    leadingContent = { Icon(Icons.Default.Edit, contentDescription = null) },
                    colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    modifier = Modifier.combinedClickable(
                        onClick = {
                            playlistToEdit = targetPlaylist
                            playlistForActionSheet = null
                        }
                    )
                )

                // Share Playlist (opens Share popup with name, author, note)
                ListItem(
                    headlineContent = { Text("Share Playlist") },
                    leadingContent = { Icon(Icons.Default.Share, contentDescription = null) },
                    colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    modifier = Modifier.combinedClickable(
                        onClick = {
                            playlistForActionSheet = null
                            openSharePlaylistDialog(targetPlaylist)
                        }
                    )
                )

                // Delete Playlist
                ListItem(
                    headlineContent = {
                        Text("Delete Playlist", color = MaterialTheme.colorScheme.error)
                    },
                    leadingContent = {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                    },
                    colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    modifier = Modifier.combinedClickable(
                        onClick = {
                            playlistToDelete = targetPlaylist
                            playlistForActionSheet = null
                        }
                    )
                )
            }
        }
    }

    // Edit Playlist Dialog (Name, Author, Note)
    playlistToEdit?.let { targetPlaylist ->
        var newPlaylistName by remember(targetPlaylist.name, targetPlaylist.uri) { mutableStateOf(targetPlaylist.name) }
        var newAuthor by remember(targetPlaylist.name, targetPlaylist.uri) { mutableStateOf(targetPlaylist.author.orEmpty()) }
        var newNote by remember(targetPlaylist.name, targetPlaylist.uri) { mutableStateOf(targetPlaylist.note.orEmpty()) }

        AlertDialog(
            onDismissRequest = { playlistToEdit = null },
            title = { Text("Edit Playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = newPlaylistName,
                        onValueChange = { newPlaylistName = it },
                        label = { Text("Playlist Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newAuthor,
                        onValueChange = { newAuthor = it },
                        label = { Text("Author (optional)") },
                        placeholder = { Text("Leave blank to skip") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newNote,
                        onValueChange = { newNote = it },
                        label = { Text("Note (optional)") },
                        placeholder = { Text("Short description...") },
                        maxLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val cleanName = newPlaylistName.trim().removeSuffix(".m3u").trim()
                        if (cleanName.isNotBlank()) {
                            val authorVal = newAuthor.trim().ifEmpty { null }
                            val noteVal = newNote.trim().ifEmpty { null }
                            playlistToEdit = null
                            scope.launch(Dispatchers.IO) {
                                val updated = libraryRepository.updatePlaylistDetails(
                                    playlist = targetPlaylist,
                                    newName = cleanName,
                                    newAuthor = authorVal,
                                    newNote = noteVal
                                )
                                val loadedPlaylists = libraryRepository.listPlaylists()
                                withContext(Dispatchers.Main) {
                                    playlists = loadedPlaylists
                                    if (updated) {
                                        Toast.makeText(context, "Saved '$cleanName'", Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast.makeText(context, "A playlist named '$cleanName' already exists", Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                        }
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { playlistToEdit = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Share Playlist Dialog (Name, optional Author, optional Note, Copy or Share Sheet)
    playlistToShare?.let { targetPlaylist ->
        var shareName by remember(targetPlaylist.name, targetPlaylist.uri) { mutableStateOf(targetPlaylist.name) }
        var shareAuthor by remember(targetPlaylist.name, targetPlaylist.uri) {
            mutableStateOf(
                targetPlaylist.author?.takeIf { it.isNotBlank() }
                    ?: libraryRepository.savedLastAuthor
            )
        }
        var shareNote by remember(targetPlaylist.name, targetPlaylist.uri) { mutableStateOf(targetPlaylist.note.orEmpty()) }
        val trackCount = targetPlaylist.trackIds.distinct().count { id -> tracks.any { it.id == id } }

        AlertDialog(
            onDismissRequest = { playlistToShare = null },
            title = { Text("Share Playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = shareName,
                        onValueChange = { shareName = it },
                        label = { Text("Playlist Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = shareAuthor,
                        onValueChange = { shareAuthor = it },
                        label = { Text("Author (optional)") },
                        placeholder = { Text("Leave blank to skip") },
                        trailingIcon = {
                            if (shareAuthor.isNotEmpty()) {
                                IconButton(onClick = { shareAuthor = "" }) {
                                    Icon(Icons.Default.Clear, contentDescription = "Clear Author")
                                }
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = shareNote,
                        onValueChange = { shareNote = it },
                        label = { Text("Note (optional)") },
                        placeholder = { Text("e.g. Late night drive vibes") },
                        maxLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "$trackCount track(s) • Changes here only affect the shared code",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = {
                            val nameVal = shareName
                            val authorVal = shareAuthor
                            val noteVal = shareNote
                            playlistToShare = null
                            executePlaylistShare(targetPlaylist, nameVal, authorVal, noteVal, true)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Share via Apps...")
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val nameVal = shareName
                        val authorVal = shareAuthor
                        val noteVal = shareNote
                        playlistToShare = null
                        executePlaylistShare(targetPlaylist, nameVal, authorVal, noteVal, false)
                    }
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copy Code")
                }
            },
            dismissButton = {
                TextButton(onClick = { playlistToShare = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Single Track Long-Press Action Sheet
    trackForActionSheet?.let { targetTrack ->
        ModalBottomSheet(onDismissRequest = { trackForActionSheet = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp)
            ) {
                Text(
                    text = targetTrack.title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.basicMarquee()
                )
                Spacer(modifier = Modifier.height(16.dp))

                // Play Next (shown on top while a track is active in the player)
                if (playerState.currentTrack != null && playerState.currentTrack?.id != targetTrack.id) {
                    ListItem(
                        headlineContent = { Text("Play Next") },
                        supportingContent = { Text("Queue right after the current song") },
                        leadingContent = {
                            Icon(
                                Icons.Default.QueuePlayNext,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                        modifier = Modifier.combinedClickable(
                            onClick = {
                                trackForActionSheet = null
                                playerController.queueTrackNext(targetTrack) { handled, moved, alreadyPlaying ->
                                    val msg = when {
                                        !handled -> "Could not add to queue"
                                        alreadyPlaying -> "Already playing '${targetTrack.title}'"
                                        moved -> "Moved '${targetTrack.title}' to play next"
                                        else -> "Added '${targetTrack.title}' to play next"
                                    }
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                    )
                }

                // Enter Multi-Select Mode
                ListItem(
                    headlineContent = { Text("Select / Multi-Select") },
                    leadingContent = { Icon(Icons.Default.CheckBox, contentDescription = null) },
                    colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    modifier = Modifier.combinedClickable(
                        onClick = {
                            isSelectionMode = true
                            selectedTrackIds = setOf(targetTrack.id)
                            trackForActionSheet = null
                        }
                    )
                )

                // Rename Track
                ListItem(
                    headlineContent = { Text("Rename Track") },
                    leadingContent = { Icon(Icons.Default.Edit, contentDescription = null) },
                    colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    modifier = Modifier.combinedClickable(
                        onClick = {
                            showRenameDialog = targetTrack
                            trackForActionSheet = null
                        }
                    )
                )

                // Add to Playlist
                ListItem(
                    headlineContent = { Text("Add to Playlist") },
                    leadingContent = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null) },
                    colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    modifier = Modifier.combinedClickable(
                        onClick = {
                            showAddToPlaylistDialog = targetTrack
                            trackForActionSheet = null
                        }
                    )
                )

                // Delete Track
                ListItem(
                    headlineContent = {
                        Text("Delete Track", color = MaterialTheme.colorScheme.error)
                    },
                    leadingContent = {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                    },
                    colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    modifier = Modifier.combinedClickable(
                        onClick = {
                            trackToDelete = targetTrack
                            trackForActionSheet = null
                        }
                    )
                )
            }
        }
    }

    // Single Track Deletion Confirmation Dialog
    trackToDelete?.let { targetTrack ->
        AlertDialog(
            onDismissRequest = { trackToDelete = null },
            title = { Text("Delete Track?") },
            text = { Text("Are you sure you want to permanently delete '${targetTrack.title}' from storage?") },
            confirmButton = {
                Button(
                    onClick = {
                        val track = targetTrack
                        trackToDelete = null
                        performDeleteTracks(listOf(track))
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { trackToDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Playlist Deletion Confirmation Dialog
    playlistToDelete?.let { targetPlaylist ->
        val pCount = tracks.count { targetPlaylist.trackIds.contains(it.id) }
        AlertDialog(
            onDismissRequest = { playlistToDelete = null },
            title = { Text("Delete Playlist '${targetPlaylist.name}'?") },
            text = { Text("Are you sure you want to delete this playlist with $pCount tracks? (Your audio files will not be deleted)") },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            libraryRepository.deletePlaylist(targetPlaylist)
                            refreshLibrary()
                        }
                        playlistToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { playlistToDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Batch Track Deletion Confirmation Dialog
    if (showBatchDeleteConfirmation) {
        AlertDialog(
            onDismissRequest = { showBatchDeleteConfirmation = false },
            title = { Text("Delete ${selectedTrackIds.size} Tracks?") },
            text = { Text("Are you sure you want to permanently delete ${selectedTrackIds.size} tracks from storage?") },
            confirmButton = {
                Button(
                    onClick = {
                        val tracksToDelete = tracks.filter { selectedTrackIds.contains(it.id) }
                        showBatchDeleteConfirmation = false
                        isSelectionMode = false
                        selectedTrackIds = emptySet()
                        performDeleteTracks(tracksToDelete)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteConfirmation = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Batch Add to Playlist Dialog
    if (showBatchAddToPlaylistDialog) {
        AlertDialog(
            onDismissRequest = { showBatchAddToPlaylistDialog = false },
            title = { Text("Add ${selectedTrackIds.size} Tracks to Playlist") },
            text = {
                if (playlists.isEmpty()) {
                    Text("No playlists created yet. Create one first.")
                } else {
                    Column {
                        playlists.forEach { playlist ->
                            TextButton(
                                onClick = {
                                    val targets = selectedTrackIds.toList()
                                    val countToAdd = targets.count { !playlist.trackIds.contains(it) }
                                    if (countToAdd == 0) {
                                        Toast.makeText(context, "Selected track(s) already in ${playlist.name}", Toast.LENGTH_SHORT).show()
                                    } else {
                                        scope.launch(Dispatchers.IO) {
                                            val added = libraryRepository.addTracksToPlaylist(playlist, targets)
                                            withContext(Dispatchers.Main) {
                                                Toast.makeText(context, "Added $added track(s) to ${playlist.name}", Toast.LENGTH_SHORT).show()
                                                refreshLibrary()
                                            }
                                        }
                                    }
                                    showBatchAddToPlaylistDialog = false
                                    isSelectionMode = false
                                    selectedTrackIds = emptySet()
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(playlist.name)
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showBatchAddToPlaylistDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Create Playlist Dialog
    if (showCreatePlaylistDialog) {
        var playlistName by remember { mutableStateOf("") }
        var clipboardError by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showCreatePlaylistDialog = false },
            title = { Text("Create Playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = playlistName,
                        onValueChange = {
                            playlistName = it
                            clipboardError = null
                        },
                        label = { Text("Playlist Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        HorizontalDivider(modifier = Modifier.weight(1f))
                        Text(
                            text = "or",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                        HorizontalDivider(modifier = Modifier.weight(1f))
                    }

                    OutlinedButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clipText = clipboard.primaryClip
                                ?.takeIf { it.itemCount > 0 }
                                ?.getItemAt(0)
                                ?.coerceToText(context)
                                ?.toString()
                            val decoded = PlaylistShareCodec.decode(clipText)
                            if (decoded == null) {
                                clipboardError = "No valid Quasar playlist code found in clipboard"
                            } else {
                                val typedName = playlistName.trim().removeSuffix(".m3u").trim()
                                showCreatePlaylistDialog = false
                                scope.launch(Dispatchers.IO) {
                                    val currentTracks = libraryRepository.loadCachedIndex().ifEmpty { tracks }
                                    val plan = PlaylistShareCodec.buildImportPlan(
                                        shared = decoded,
                                        libraryTracks = currentTracks,
                                        readPurl = { libraryRepository.readOpusPurl(it) }
                                    )
                                    val preferredBase = typedName.ifEmpty { decoded.name }
                                    val suggestedName = if (typedName.isNotEmpty()) {
                                        typedName
                                    } else {
                                        libraryRepository.generateUniquePlaylistName(preferredBase, playlists)
                                    }
                                    withContext(Dispatchers.Main) {
                                        pendingImportName = suggestedName
                                        pendingImportPlan = plan
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Import from Clipboard")
                    }

                    clipboardError?.let { err ->
                        Text(
                            text = err,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val cleanName = playlistName.trim().removeSuffix(".m3u").trim()
                        if (cleanName.isNotBlank()) {
                            scope.launch(Dispatchers.IO) {
                                libraryRepository.savePlaylist(
                                    Playlist(name = cleanName, created = System.currentTimeMillis())
                                )
                                refreshLibrary()
                            }
                            showCreatePlaylistDialog = false
                        }
                    }
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreatePlaylistDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Import Playlist Preview Dialog
    pendingImportPlan?.let { plan ->
        var editableImportName by remember(plan) { mutableStateOf(pendingImportName) }
        val normalizedTarget = libraryRepository.sanitizePlaylistName(editableImportName.ifBlank { plan.playlistName }).lowercase()
        val willOverwriteExisting = playlists.any {
            libraryRepository.sanitizePlaylistName(it.name).lowercase() == normalizedTarget
        }

        AlertDialog(
            onDismissRequest = { pendingImportPlan = null },
            title = { Text("Import Playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = editableImportName,
                        onValueChange = { editableImportName = it },
                        label = { Text("Playlist Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (willOverwriteExisting) {
                        Text(
                            text = "Note: A playlist with this name already exists and will be updated.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (!plan.author.isNullOrBlank()) {
                                Text(
                                    text = "Author: ${plan.author}",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                            if (!plan.note.isNullOrBlank()) {
                                Text(
                                    text = "\"${plan.note}\"",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontStyle = FontStyle.Italic,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (!plan.author.isNullOrBlank() || !plan.note.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(2.dp))
                            }
                            Text(
                                text = "${plan.slots.size} track(s) in share code",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "• ${plan.matchedCount} already in your library (will skip download)",
                                style = MaterialTheme.typography.bodySmall
                            )
                            if (plan.missingDownloadableCount > 0) {
                                Text(
                                    text = "• ${plan.missingDownloadableCount} missing (will download automatically)",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            if (plan.localOnlyCount > 0) {
                                Text(
                                    text = "• ${plan.localOnlyCount} local-only (unavailable without audio files)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (plan.missingDownloadableCount > 0 && plan.matchedCount > 0) {
                        OutlinedButton(
                            onClick = {
                                val targetName = editableImportName.trim().ifEmpty { plan.playlistName }
                                pendingImportPlan = null
                                playlistImporter.importExistingOnly(targetName, plan) { count ->
                                    scope.launch(Dispatchers.Main) {
                                        Toast.makeText(context, "Imported '$targetName' ($count existing tracks)", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Import Existing Only (${plan.matchedCount})")
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val targetName = editableImportName.trim().ifEmpty { plan.playlistName }
                        pendingImportPlan = null
                        playlistImporter.startImport(targetName, plan) { result ->
                            scope.launch(Dispatchers.Main) {
                                Toast.makeText(
                                    context,
                                    "Imported '${result.playlistName}' (${result.matchedCount + result.downloadedCount} tracks)",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                        if (plan.missingDownloadableCount > 0) {
                            Toast.makeText(
                                context,
                                "Importing '$targetName' (${plan.missingDownloadableCount} downloading)...",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    enabled = plan.matchedCount > 0 || plan.missingDownloadableCount > 0
                ) {
                    Text(
                        if (plan.missingDownloadableCount > 0) "Import & Download (${plan.missingDownloadableCount})"
                        else "Import"
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingImportPlan = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Add Single Track to Playlist Dialog
    showAddToPlaylistDialog?.let { targetTrack ->
        val trackId = targetTrack.id
        AlertDialog(
            onDismissRequest = { showAddToPlaylistDialog = null },
            title = { Text("Select Playlist") },
            text = {
                if (playlists.isEmpty()) {
                    Text("No playlists created yet. Create one first.")
                } else {
                    Column {
                        playlists.forEach { playlist ->
                            TextButton(
                                onClick = {
                                    if (playlist.trackIds.contains(trackId)) {
                                        Toast.makeText(context, "Track already in ${playlist.name}", Toast.LENGTH_SHORT).show()
                                    } else {
                                        scope.launch(Dispatchers.IO) {
                                            val added = libraryRepository.addTrackToPlaylist(playlist, trackId)
                                            withContext(Dispatchers.Main) {
                                                if (added) {
                                                    Toast.makeText(context, "Added to ${playlist.name}", Toast.LENGTH_SHORT).show()
                                                    refreshLibrary()
                                                } else {
                                                    Toast.makeText(context, "Track already in ${playlist.name}", Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        }
                                    }
                                    showAddToPlaylistDialog = null
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(playlist.name)
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showAddToPlaylistDialog = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Rename Dialog
    showRenameDialog?.let { targetTrack ->
        var newTitle by remember { mutableStateOf(targetTrack.title) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = null },
            title = { Text("Rename Track") },
            text = {
                OutlinedTextField(
                    value = newTitle,
                    onValueChange = { newTitle = it },
                    label = { Text("Title") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val updated = tracks.map {
                            if (it.id == targetTrack.id) it.copy(title = newTitle) else it
                        }
                        scope.launch(Dispatchers.IO) {
                            val adapter = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build().adapter<List<Track>>(
                                Types.newParameterizedType(List::class.java, Track::class.java)
                            )
                            val indexFile = File(context.filesDir, "library_index.json")
                            indexFile.writeText(adapter.toJson(updated))
                            refreshLibrary()
                        }
                        showRenameDialog = null
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

private fun formatMs(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(minutes, seconds)
}

private fun formatPlaylistDuration(totalMs: Long): String {
    if (totalMs <= 0) return "0:00"
    val totalSeconds = totalMs / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60

    return when {
        hours > 0 -> "%d hr %d min".format(hours, minutes)
        minutes > 0 -> "%d:%02d".format(minutes, seconds)
        else -> "%d sec".format(seconds)
    }
}
