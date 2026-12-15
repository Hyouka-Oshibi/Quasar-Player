package com.hyouka.quasarplayer.ui.library

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ManageSearch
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.ui.unit.dp
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.zIndex
import org.burnoutcrew.reorderable.*
import com.hyouka.quasarplayer.LibraryJumpRequest
import com.hyouka.quasarplayer.data.DeleteResult
import com.hyouka.quasarplayer.data.ExternalPlaylistLink
import com.hyouka.quasarplayer.data.ExternalPlaylistParser
import com.hyouka.quasarplayer.data.LibraryRepository
import com.hyouka.quasarplayer.data.Playlist
import com.hyouka.quasarplayer.data.PlaylistImportPlan
import com.hyouka.quasarplayer.data.PlaylistImporter
import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.hyouka.quasarplayer.data.SharedTrack
import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.playback.PlayerController
import com.hyouka.quasarplayer.source.Downloader
import com.hyouka.quasarplayer.source.SourceExtractor
import com.hyouka.quasarplayer.ui.common.CompactSheetActionRow
import com.hyouka.quasarplayer.ui.common.ImportPlaylistPreviewDialog
import com.hyouka.quasarplayer.ui.common.SharedSongDetectedDialog
import com.hyouka.quasarplayer.ui.common.TrackArt
import com.hyouka.quasarplayer.ui.common.launchMessagingShareSheet
import com.hyouka.quasarplayer.ui.common.rememberSmoothReorderState
import com.hyouka.quasarplayer.ui.common.shareTrackViaSystemSheet
import com.hyouka.quasarplayer.ui.common.smoothDragHandle
import com.hyouka.quasarplayer.ui.common.smoothReorderList
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    sourceExtractor: SourceExtractor,
    downloader: Downloader,
    pendingJumpRequest: LibraryJumpRequest? = null,
    onPendingJumpHandled: () -> Unit = {},
    onNavigateToOnlineSearch: (String) -> Unit = {},
    onNavigateToPlaying: () -> Unit = {},
    isSplitPane: Boolean = false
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
    var detectedSharedTrack by remember { mutableStateOf<SharedTrack?>(null) }
    var playlistForDetailSheet by remember { mutableStateOf<Playlist?>(null) }
    var playlistDetailVersion by remember { mutableLongStateOf(0L) }
    var playlistForActionSheet by remember { mutableStateOf<Playlist?>(null) }
    var playlistToEdit by remember { mutableStateOf<Playlist?>(null) }
    var playlistToShare by remember { mutableStateOf<Playlist?>(null) }
    var playlistToDelete by remember { mutableStateOf<Playlist?>(null) }
    var showRenameDialog by remember { mutableStateOf<Track?>(null) }
    var showAddToPlaylistDialog by remember { mutableStateOf<Track?>(null) }
    var trackForFindInPlaylists by remember { mutableStateOf<Track?>(null) }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var pendingImportPlan by remember { mutableStateOf<PlaylistImportPlan?>(null) }
    var pendingImportName by remember { mutableStateOf("") }
    var isFetchingExternalPlaylist by remember { mutableStateOf(false) }
    var showImportReportDialog by remember { mutableStateOf(false) }
    var showActiveQueueDialog by remember { mutableStateOf(false) }
    val activeDownloads by downloader.activeDownloads.collectAsState()
    val queuedImports by playlistImporter.queuedImports.collectAsState()
    val completedImportReports by playlistImporter.completedReports.collectAsState()

    val openSharedPlaylistPreview: (com.hyouka.quasarplayer.data.SharedPlaylist, String?) -> Unit = { decoded, overrideName ->
        scope.launch(Dispatchers.IO) {
            val currentTracks = libraryRepository.loadCachedIndex().ifEmpty { tracks }
            val plan = PlaylistShareCodec.buildImportPlan(
                shared = decoded,
                libraryTracks = currentTracks,
                readPurl = { libraryRepository.readOpusPurl(it) }
            )
            val typed = overrideName?.trim()?.removeSuffix(".m3u")?.trim().orEmpty()
            val suggestedName = if (typed.isNotEmpty()) {
                typed
            } else {
                libraryRepository.generateUniquePlaylistName(decoded.name, playlists)
            }
            withContext(Dispatchers.Main) {
                pendingImportName = suggestedName
                pendingImportPlan = plan
            }
        }
    }

    val fetchExternalPlaylistLink: (ExternalPlaylistLink, String?) -> Unit = { link, overrideName ->
        if (!com.hyouka.quasarplayer.EditionConfig.HAS_DOWNLOADER) {
            Toast.makeText(
                context,
                "Missing yt-dlp: playlist links require the Full edition (Settings → Online Downloader)",
                Toast.LENGTH_LONG
            ).show()
        } else if (!isFetchingExternalPlaylist) {
            isFetchingExternalPlaylist = true
            Toast.makeText(context, "Loading playlist...", Toast.LENGTH_SHORT).show()
            scope.launch(Dispatchers.IO) {
                val res = sourceExtractor.extractExternalPlaylist(link)
                withContext(Dispatchers.Main) {
                    isFetchingExternalPlaylist = false
                    res.onSuccess { shared ->
                        openSharedPlaylistPreview(shared, overrideName)
                    }.onFailure { err ->
                        Toast.makeText(context, err.message ?: "Could not load playlist", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    val csvFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch(Dispatchers.IO) {
                try {
                    val parsedPlaylists = mutableListOf<com.hyouka.quasarplayer.data.SharedPlaylist>()
                    for (uri in uris) {
                        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        var displayName = "Imported Playlist"
                        try {
                            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                                if (c.moveToFirst()) {
                                    val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                                    if (idx >= 0) displayName = c.getString(idx) ?: displayName
                                }
                            }
                        } catch (_: Exception) {}
                        text?.let { ExternalPlaylistParser.parseCsvPlaylist(it, displayName) }?.let { parsedPlaylists.add(it) }
                    }

                    if (parsedPlaylists.isEmpty()) {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(context, "Could not parse tracks from selected CSV file(s)", Toast.LENGTH_LONG).show()
                        }
                    } else if (parsedPlaylists.size == 1) {
                        withContext(Dispatchers.Main) {
                            openSharedPlaylistPreview(parsedPlaylists.first(), null)
                        }
                    } else {
                        val currentTracks = libraryRepository.loadCachedIndex().ifEmpty { tracks }
                        val planned = parsedPlaylists.map { shared ->
                            val plan = PlaylistShareCodec.buildImportPlan(
                                shared = shared,
                                libraryTracks = currentTracks,
                                readPurl = { libraryRepository.readOpusPurl(it) }
                            )
                            val uniqueName = libraryRepository.generateUniquePlaylistName(shared.name, playlists)
                            uniqueName to plan
                        }
                        if (!com.hyouka.quasarplayer.EditionConfig.HAS_DOWNLOADER) {
                            val totalMissing = planned.sumOf { it.second.missingDownloadableCount }
                            planned.forEach { (name, plan) ->
                                if (plan.matchedCount > 0) {
                                    playlistImporter.importExistingOnly(name, plan) {}
                                }
                            }
                            withContext(Dispatchers.Main) {
                                val msg = if (totalMissing > 0) {
                                    "Imported local matches from ${planned.size} CSVs ($totalMissing missing tracks require Full edition with yt-dlp)"
                                } else {
                                    "Imported ${planned.size} playlists from CSV"
                                }
                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            }
                        } else {
                            playlistImporter.enqueueImports(
                                planned.map { (name, plan) -> Triple(name, plan, null) }
                            )
                            withContext(Dispatchers.Main) {
                                selectedTab = LibraryTab.PLAYLISTS
                                Toast.makeText(context, "Queued ${planned.size} CSV playlists for import", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "CSV import failed: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }
    var pendingConsentTracks by remember { mutableStateOf<List<Track>?>(null) }

    val tracksListState = rememberLazyListState()
    var pendingTracksScrollId by remember { mutableStateOf<String?>(null) }
    var pendingPlaylistScrollId by remember { mutableStateOf<String?>(null) }
    var flashedTrackId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(flashedTrackId) {
        if (flashedTrackId != null) {
            delay(1500L)
            flashedTrackId = null
        }
    }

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

    val executePlaylistShare: (Playlist, String, String?, String?) -> Unit =
        { targetPlaylist, shareName, authorInput, noteInput ->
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
                    val shareText = PlaylistShareCodec.formatShareMessage(
                        playlistName = cleanName,
                        author = cleanAuthor,
                        note = cleanNote,
                        code = encoded.code
                    )
                    withContext(Dispatchers.Main) {
                        launchMessagingShareSheet(
                            context = context,
                            previewTitle = cleanName,
                            shareText = shareText
                        )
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

    LaunchedEffect(pendingJumpRequest?.id) {
        val request = pendingJumpRequest ?: return@LaunchedEffect
        val (loadedTracks, loadedPlaylists) = withContext(Dispatchers.IO) {
            val t = libraryRepository.loadCachedIndex().ifEmpty { libraryRepository.scanLibrary() }
            val p = libraryRepository.listPlaylists()
            t to p
        }
        tracks = loadedTracks
        playlists = loadedPlaylists

        if (!request.playlistName.isNullOrBlank()) {
            selectedTab = LibraryTab.PLAYLISTS
            val matched = loadedPlaylists.firstOrNull {
                it.name.equals(request.playlistName, ignoreCase = true)
            }
            if (matched != null) {
                playlistForDetailSheet = matched
                pendingPlaylistScrollId = request.scrollToTrackId
            } else if (!request.scrollToTrackId.isNullOrBlank()) {
                playlistForDetailSheet = null
                selectedTab = LibraryTab.TRACKS
                searchQuery = ""
                libraryRepository.savedSearchQuery = ""
                pendingTracksScrollId = request.scrollToTrackId
            }
        } else if (!request.scrollToTrackId.isNullOrBlank()) {
            playlistForDetailSheet = null
            selectedTab = LibraryTab.TRACKS
            val visibleUnderFilter = loadedTracks.any {
                it.id == request.scrollToTrackId && (
                    searchQuery.isBlank() ||
                        it.title.contains(searchQuery, ignoreCase = true) ||
                        it.artist?.contains(searchQuery, ignoreCase = true) == true
                    )
            }
            if (!visibleUnderFilter) {
                searchQuery = ""
                libraryRepository.savedSearchQuery = ""
            }
            pendingTracksScrollId = request.scrollToTrackId
        } else if (request.openPlaylistsTab) {
            playlistForDetailSheet = null
            selectedTab = LibraryTab.PLAYLISTS
        }
        onPendingJumpHandled()
    }

    val filteredAndSortedTracks = remember(tracks, searchQuery, sortMode, sortAscending) {
        val filtered = PlaylistShareCodec.filterLibraryTracks(tracks, searchQuery)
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

    LaunchedEffect(pendingTracksScrollId, filteredAndSortedTracks, selectedTab) {
        val targetId = pendingTracksScrollId ?: return@LaunchedEffect
        if (selectedTab != LibraryTab.TRACKS) return@LaunchedEffect
        val idx = filteredAndSortedTracks.indexOfFirst { it.id == targetId }
        if (idx != -1) {
            tracksListState.animateScrollToItem((idx - 1).coerceAtLeast(0))
            flashedTrackId = targetId
            pendingTracksScrollId = null
        } else if (tracks.isNotEmpty() && searchQuery.isBlank()) {
            pendingTracksScrollId = null
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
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

        // Search Bar (Persistent search term across tabs; also detects QTR1/QPL1/QPL2 share codes)
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { newQuery ->
                val decodedSong = PlaylistShareCodec.decodeTrack(newQuery)
                if (decodedSong != null) {
                    searchQuery = ""
                    libraryRepository.savedSearchQuery = ""
                    keyboardController?.hide()
                    detectedSharedTrack = decodedSong
                    return@OutlinedTextField
                }

                val decodedPlaylist = PlaylistShareCodec.decode(newQuery)
                if (decodedPlaylist != null) {
                    searchQuery = ""
                    libraryRepository.savedSearchQuery = ""
                    keyboardController?.hide()
                    openSharedPlaylistPreview(decodedPlaylist, null)
                    return@OutlinedTextField
                }

                val externalPlaylist = ExternalPlaylistParser.detectPlaylistUrl(newQuery)
                if (externalPlaylist != null) {
                    searchQuery = ""
                    libraryRepository.savedSearchQuery = ""
                    keyboardController?.hide()
                    fetchExternalPlaylistLink(externalPlaylist, null)
                    return@OutlinedTextField
                }

                searchQuery = newQuery
                libraryRepository.savedSearchQuery = newQuery
            },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Search, link or code") },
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

        // Unified Clickable Live Download & Playlist Queue Card (visible across Tracks & Playlists)
        val standaloneDownloads = remember(activeDownloads) {
            activeDownloads.filter { !it.fromPlaylistImport && it.status == com.hyouka.quasarplayer.source.DownloadStatus.DOWNLOADING }
        }
        val activeImportProgress = importProgress?.takeIf { !it.isFinished }
        val showActiveCard = activeImportProgress != null || queuedImports.isNotEmpty() || standaloneDownloads.isNotEmpty()
        if (showActiveCard) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .clickable { showActiveQueueDialog = true }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (standaloneDownloads.isNotEmpty()) {
                        val first = standaloneDownloads.first()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (standaloneDownloads.size == 1) "Downloading '${first.title}'"
                                else "Downloading ${standaloneDownloads.size} songs",
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                modifier = Modifier.weight(1f).basicMarquee()
                            )
                            if (first.statusText.isNotBlank()) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = first.statusText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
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

                    if (standaloneDownloads.isNotEmpty() && (activeImportProgress != null || queuedImports.isNotEmpty())) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.16f))
                    }

                    if (activeImportProgress != null) {
                        Text(
                            text = "Importing '${activeImportProgress.playlistName}' (${activeImportProgress.downloadedCount + activeImportProgress.failedCount}/${activeImportProgress.totalToDownload})",
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            modifier = Modifier.basicMarquee()
                        )
                        Text(
                            text = activeImportProgress.currentLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            modifier = Modifier.basicMarquee()
                        )
                        if (activeImportProgress.totalToDownload > 0) {
                            val fraction = ((activeImportProgress.downloadedCount + activeImportProgress.failedCount).toFloat() / activeImportProgress.totalToDownload.toFloat()).coerceIn(0f, 1f)
                            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                        }
                    }

                    if (queuedImports.isNotEmpty()) {
                        val previewNames = queuedImports.take(2).joinToString(", ") { it.playlistName }
                        val extra = if (queuedImports.size > 2) " +${queuedImports.size - 2} more" else ""
                        Text(
                            text = "Queued (${queuedImports.size}): $previewNames$extra",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                            maxLines = 1,
                            modifier = Modifier.basicMarquee()
                        )
                    }

                    Text(
                        text = "Tap to expand download queue",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // Preserved Completed / Error Summary Card (stays visible while new imports run)
        if (completedImportReports.isNotEmpty()) {
            val totalFailed = completedImportReports.sumOf { it.failedEntries.size }
            val hasErrors = totalFailed > 0
            val headline = if (completedImportReports.size == 1) {
                "Imported '${completedImportReports.first().playlistName}'"
            } else {
                "${completedImportReports.size} playlists finished"
            }
            val subline = if (completedImportReports.size == 1) {
                completedImportReports.first().currentLabel
            } else {
                val totalReady = completedImportReports.sumOf { it.importedEntries.size }
                buildString {
                    append("$totalReady ready")
                    if (totalFailed > 0) append(", $totalFailed failed")
                    append(" • Tap for details")
                }
            }
            Surface(
                color = if (hasErrors) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f) else MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .clickable { showImportReportDialog = true }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = headline,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (hasErrors) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            modifier = Modifier.basicMarquee()
                        )
                        Text(
                            text = subline,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (hasErrors) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            modifier = Modifier.basicMarquee()
                        )
                    }
                    IconButton(onClick = { playlistImporter.dismissProgress() }) {
                        Icon(Icons.Default.Close, contentDescription = "Dismiss")
                    }
                }
            }
        }

        if (showActiveQueueDialog) {
            com.hyouka.quasarplayer.ui.common.ActiveDownloadQueueDialog(
                activeProgress = activeImportProgress,
                queuedImports = queuedImports,
                activeDownloads = activeDownloads,
                onRemoveQueuedImport = { queueId -> playlistImporter.removeQueuedImport(queueId) },
                onCancelAll = {
                    playlistImporter.cancelImport()
                    Toast.makeText(context, "Import queue stopped", Toast.LENGTH_SHORT).show()
                },
                onDismiss = { showActiveQueueDialog = false }
            )
        }

        if (showImportReportDialog && completedImportReports.isNotEmpty()) {
            com.hyouka.quasarplayer.ui.common.ImportReportDialog(
                progress = completedImportReports.last(),
                reports = completedImportReports,
                onRetryAllFailed = { reportId -> playlistImporter.retryAllFailed(reportId) },
                onRetrySingle = { reportId, entry -> playlistImporter.retrySingleFailed(entry, reportId) },
                onDismissReport = { reportId -> playlistImporter.dismissCompletedReport(reportId) },
                onOpenPlaylist = { plName ->
                    playlists.firstOrNull { it.name.equals(plName, ignoreCase = true) }?.let { target ->
                        selectedTab = LibraryTab.PLAYLISTS
                        playlistForDetailSheet = target
                    }
                },
                onDismiss = { showImportReportDialog = false }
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
                    LazyColumn(
                        state = tracksListState,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        itemsIndexed(filteredAndSortedTracks) { index, track ->
                            val isSelected = selectedTrackIds.contains(track.id)
                            val isCurrentTrack = playerState.currentTrack?.id == track.id
                            val isFlashed = flashedTrackId == track.id

                            ListItem(
                                headlineContent = {
                                    Text(
                                        text = track.title,
                                        maxLines = 1,
                                        color = if (isCurrentTrack || isFlashed) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Unspecified,
                                        fontWeight = if (isCurrentTrack || isFlashed) FontWeight.SemiBold else FontWeight.Normal,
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
                                trailingContent = if (isCurrentTrack) {
                                    {
                                        Icon(
                                            imageVector = if (playerState.isPlaying) Icons.Default.GraphicEq else Icons.Default.Pause,
                                            contentDescription = if (playerState.isPlaying) "Playing" else "Paused",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                } else null,
                                colors = ListItemDefaults.colors(
                                    containerColor = when {
                                        isFlashed -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                        isCurrentTrack -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                                        else -> androidx.compose.ui.graphics.Color.Transparent
                                    }
                                ),
                                modifier = Modifier.combinedClickable(
                                    onClick = {
                                        if (isSelectionMode) {
                                            selectedTrackIds = if (isSelected) {
                                                selectedTrackIds - track.id
                                            } else {
                                                selectedTrackIds + track.id
                                            }
                                        } else if (isCurrentTrack) {
                                            onNavigateToPlaying()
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

                    if (playlists.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("No playlists created yet")
                        }
                    } else {
                        val tracksById = remember(tracks) { tracks.associateBy { it.id } }
                        LazyColumn(
                            state = playlistReorderState.listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .reorderable(playlistReorderState)
                        ) {
                            itemsIndexed(playlists, key = { _, item -> "${item.name.lowercase()}_${item.uri.orEmpty()}" }) { index, playlist ->
                                ReorderableItem(playlistReorderState, key = "${playlist.name.lowercase()}_${playlist.uri.orEmpty()}") { isDragging ->
                                    val elevation by animateDpAsState(if (isDragging) 8.dp else 0.dp)
                                    val orderedPlaylistTracks = playlist.trackIds.mapNotNull { tracksById[it] }
                                    val firstTrack = orderedPlaylistTracks.firstOrNull()
                                    val totalDurationMs = orderedPlaylistTracks.sumOf { it.durationMs }
                                    val durationText = formatPlaylistDuration(totalDurationMs)
                                    val countAndDuration = if (orderedPlaylistTracks.isEmpty()) "0 tracks" else "${orderedPlaylistTracks.size} tracks • $durationText"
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
                                            if (firstTrack != null) {
                                                TrackArt(
                                                    track = firstTrack,
                                                    modifier = Modifier.size(48.dp),
                                                    iconSize = 24.dp
                                                )
                                            } else {
                                                Surface(
                                                    shape = RoundedCornerShape(8.dp),
                                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                                    modifier = Modifier.size(48.dp)
                                                ) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        Icon(
                                                            Icons.AutoMirrored.Filled.QueueMusic,
                                                            contentDescription = null,
                                                            tint = if (playlist.isPinned) MaterialTheme.colorScheme.primary
                                                            else MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                }
                                            }
                                        },
                                        trailingContent = {
                                            if (playlist.isPinned) {
                                                Box(
                                                    contentAlignment = Alignment.Center,
                                                    modifier = Modifier
                                                        .padding(end = 10.dp)
                                                        .size(44.dp)
                                                        .detectReorder(playlistReorderState)
                                                ) {
                                                    Icon(
                                                        Icons.Default.DragHandle,
                                                        contentDescription = "Reorder Pinned Playlist"
                                                    )
                                                }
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
        key(activePlaylist.name, activePlaylist.uri, playlistDetailVersion) {
        var playlistTracks by remember {
            mutableStateOf(activePlaylist.trackIds.distinct().mapNotNull { id -> tracks.find { it.id == id } })
        }
        var playlistSearchQuery by remember {
            mutableStateOf("")
        }
        var hasModifiedTracks by remember {
            mutableStateOf(false)
        }
        val displayedPlaylistTracks = remember(playlistTracks, playlistSearchQuery) {
            PlaylistShareCodec.filterLibraryTracks(playlistTracks, playlistSearchQuery)
        }

        val totalDurationMs = playlistTracks.sumOf { it.durationMs }
        val durationText = formatPlaylistDuration(totalDurationMs)
        val countAndDuration = if (playlistTracks.isEmpty()) "0 tracks" else "${playlistTracks.size} tracks • $durationText"
        val subtitleText = if (!activePlaylist.author.isNullOrBlank()) {
            "by ${activePlaylist.author} • $countAndDuration"
        } else {
            countAndDuration
        }

        val playlistListState = rememberLazyListState()
        val smoothReorderState = rememberSmoothReorderState(
            listState = playlistListState,
            onMove = { from, to ->
                if (playlistSearchQuery.isBlank() &&
                    from in playlistTracks.indices &&
                    to in playlistTracks.indices
                ) {
                    val updated = playlistTracks.toMutableList().apply {
                        add(to, removeAt(from))
                    }
                    playlistTracks = updated
                    activePlaylist.trackIds.clear()
                    activePlaylist.trackIds.addAll(updated.map { it.id }.distinct())
                    hasModifiedTracks = true
                }
            },
            onDragEnd = {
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
            }
        )

        LaunchedEffect(activePlaylist.name, activePlaylist.uri, pendingPlaylistScrollId, playlistTracks) {
            val targetId = pendingPlaylistScrollId ?: return@LaunchedEffect
            if (playlistSearchQuery.isNotBlank()) {
                playlistSearchQuery = ""
            }
            val idx = playlistTracks.indexOfFirst { it.id == targetId }
            if (idx != -1) {
                playlistListState.animateScrollToItem((idx - 1).coerceAtLeast(0))
                flashedTrackId = targetId
            }
            pendingPlaylistScrollId = null
        }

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

        val playlistDetailBody: @Composable (showBackButton: Boolean) -> Unit = { showBackButton ->
            Column(
                modifier = Modifier.fillMaxSize()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = if (showBackButton) 8.dp else 24.dp,
                            end = 16.dp,
                            top = if (showBackButton) 12.dp else 8.dp,
                            bottom = 8.dp
                        ),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (showBackButton) {
                        IconButton(onClick = { saveAndDismiss() }) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to Playlists"
                            )
                        }
                    }
                    val firstDetailTrack = playlistTracks.firstOrNull()
                    if (firstDetailTrack != null) {
                        TrackArt(
                            track = firstDetailTrack,
                            modifier = Modifier.size(56.dp),
                            iconSize = 26.dp
                        )
                    } else {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.size(56.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.AutoMirrored.Filled.QueueMusic,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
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
                                    if (!isSplitPane) {
                                        saveAndDismiss()
                                        onNavigateToPlaying()
                                    }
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

                Spacer(modifier = Modifier.height(8.dp))

                // In-Playlist Search Bar
                if (playlistTracks.isNotEmpty()) {
                    OutlinedTextField(
                        value = playlistSearchQuery,
                        onValueChange = { playlistSearchQuery = it },
                        placeholder = { Text("Search songs in playlist") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = {
                            if (playlistSearchQuery.isNotEmpty()) {
                                IconButton(onClick = { playlistSearchQuery = "" }) {
                                    Icon(Icons.Default.Clear, contentDescription = "Clear")
                                }
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = { keyboardController?.hide() }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                    )
                    if (playlistSearchQuery.isNotBlank()) {
                        Text(
                            text = "Showing ${displayedPlaylistTracks.size} of ${playlistTracks.size} tracks",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                        )
                    } else {
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                }

                if (playlistTracks.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("No tracks in this playlist")
                    }
                } else if (displayedPlaylistTracks.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("No matching songs in this playlist")
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) {
                        LazyColumn(
                            state = playlistListState,
                            contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .smoothReorderList(smoothReorderState)
                        ) {
                            items(displayedPlaylistTracks, key = { it.id }) { pTrack ->
                                val isDragging = smoothReorderState.draggingKey == pTrack.id
                                val elevation by animateDpAsState(if (isDragging) 10.dp else 0.dp, label = "trackDragElev")
                                val dragScale by animateFloatAsState(if (isDragging) 1.02f else 1f, label = "trackDragScale")
                                val dragTranslationY = smoothReorderState.getDragTranslationY(pTrack.id)
                                val isCurrentTrack = playerState.currentTrack?.id == pTrack.id
                                val isFlashed = flashedTrackId == pTrack.id
                                val rowBgColor = when {
                                    isDragging -> MaterialTheme.colorScheme.surfaceContainerHigh
                                    isFlashed -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                    isCurrentTrack -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                                    else -> MaterialTheme.colorScheme.surface
                                }

                                Column(
                                    modifier = (if (!isDragging) {
                                        Modifier.animateItem(
                                            placementSpec = spring(
                                                dampingRatio = Spring.DampingRatioNoBouncy,
                                                stiffness = Spring.StiffnessMediumLow,
                                                visibilityThreshold = IntOffset.VisibilityThreshold
                                            )
                                        )
                                    } else {
                                        Modifier
                                    })
                                        .zIndex(if (isDragging) 1f else 0f)
                                        .graphicsLayer {
                                            translationY = dragTranslationY
                                            scaleX = dragScale
                                            scaleY = dragScale
                                        }
                                ) {
                                    ListItem(
                                        headlineContent = {
                                            Text(
                                                text = pTrack.title,
                                                maxLines = 1,
                                                color = if (isCurrentTrack || isFlashed) MaterialTheme.colorScheme.primary else Color.Unspecified,
                                                fontWeight = if (isCurrentTrack || isFlashed) FontWeight.SemiBold else FontWeight.Normal,
                                                modifier = Modifier.basicMarquee()
                                            )
                                        },
                                        supportingContent = {
                                            Text(
                                                text = "${pTrack.artist ?: "Unknown Artist"} • ${formatMs(pTrack.durationMs)}",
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
                                                if (isCurrentTrack) {
                                                    Icon(
                                                        imageVector = if (playerState.isPlaying) Icons.Default.GraphicEq else Icons.Default.Pause,
                                                        contentDescription = if (playerState.isPlaying) "Playing" else "Paused",
                                                        tint = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier
                                                            .padding(end = 4.dp)
                                                            .size(20.dp)
                                                    )
                                                }
                                                // Place DragHandle inset from the screen edge (to the left of Remove)
                                                // so edge back gestures & floating overlays never interfere.
                                                if (playlistSearchQuery.isBlank()) {
                                                    Box(
                                                        contentAlignment = Alignment.Center,
                                                        modifier = Modifier
                                                            .size(42.dp)
                                                            .smoothDragHandle(smoothReorderState, pTrack.id)
                                                    ) {
                                                        Icon(
                                                            Icons.Default.DragHandle,
                                                            contentDescription = "Reorder",
                                                            tint = if (isDragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                }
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
                                            }
                                        },
                                        colors = ListItemDefaults.colors(containerColor = rowBgColor),
                                        modifier = Modifier
                                            .shadow(elevation)
                                            .background(rowBgColor)
                                            .combinedClickable(
                                                onClick = {
                                                    if (isCurrentTrack && !isSplitPane) {
                                                        saveAndDismiss()
                                                        onNavigateToPlaying()
                                                    } else if (!isCurrentTrack) {
                                                        val pIndex = playlistTracks.indexOf(pTrack).coerceAtLeast(0)
                                                        playerController.playTrackList(playlistTracks, pIndex, playlistName = activePlaylist.name)
                                                    }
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

                        // Rich mauve edge fades while dragging to indicate auto-scroll zones;
                        // brightens and expands smoothly when actively scrolling up/down.
                        val mauveTint = Color(0xFFC084C6)
                        val mauveArrowTint = Color(0xFFF3DCF5)
                        val topActive = smoothReorderState.topAutoScrollIntensity > 0f && playlistListState.canScrollBackward
                        val bottomActive = smoothReorderState.bottomAutoScrollIntensity > 0f && playlistListState.canScrollForward

                        val topAlpha by animateFloatAsState(
                            targetValue = when {
                                !playlistListState.canScrollBackward -> 0.10f
                                topActive -> 0.50f + 0.35f * smoothReorderState.topAutoScrollIntensity
                                else -> 0.38f
                            },
                            label = "topMauveAlpha"
                        )
                        val topHeight by animateDpAsState(
                            targetValue = if (topActive) 88.dp else 64.dp,
                            label = "topMauveHeight"
                        )
                        val bottomAlpha by animateFloatAsState(
                            targetValue = when {
                                !playlistListState.canScrollForward -> 0.10f
                                bottomActive -> 0.50f + 0.35f * smoothReorderState.bottomAutoScrollIntensity
                                else -> 0.38f
                            },
                            label = "bottomMauveAlpha"
                        )
                        val bottomHeight by animateDpAsState(
                            targetValue = if (bottomActive) 88.dp else 64.dp,
                            label = "bottomMauveHeight"
                        )

                        androidx.compose.animation.AnimatedVisibility(
                            visible = smoothReorderState.isDragging,
                            enter = fadeIn(),
                            exit = fadeOut(),
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                        ) {
                            Box(
                                contentAlignment = Alignment.TopCenter,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(topHeight)
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(
                                                mauveTint.copy(alpha = topAlpha),
                                                mauveTint.copy(alpha = topAlpha * 0.45f),
                                                Color.Transparent
                                            )
                                        )
                                    )
                            ) {
                                if (playlistListState.canScrollBackward) {
                                    val iconScale by animateFloatAsState(if (topActive) 1.25f else 1f, label = "topArrowScale")
                                    Icon(
                                        imageVector = Icons.Default.KeyboardArrowUp,
                                        contentDescription = null,
                                        tint = mauveArrowTint.copy(alpha = if (topActive) 1f else 0.85f),
                                        modifier = Modifier
                                            .padding(top = 6.dp)
                                            .size(30.dp)
                                            .graphicsLayer {
                                                scaleX = iconScale
                                                scaleY = iconScale
                                            }
                                    )
                                }
                            }
                        }

                        androidx.compose.animation.AnimatedVisibility(
                            visible = smoothReorderState.isDragging,
                            enter = fadeIn(),
                            exit = fadeOut(),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                        ) {
                            Box(
                                contentAlignment = Alignment.BottomCenter,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(bottomHeight)
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(
                                                Color.Transparent,
                                                mauveTint.copy(alpha = bottomAlpha * 0.45f),
                                                mauveTint.copy(alpha = bottomAlpha)
                                            )
                                        )
                                    )
                            ) {
                                if (playlistListState.canScrollForward) {
                                    val iconScale by animateFloatAsState(if (bottomActive) 1.25f else 1f, label = "bottomArrowScale")
                                    Icon(
                                        imageVector = Icons.Default.KeyboardArrowDown,
                                        contentDescription = null,
                                        tint = mauveArrowTint.copy(alpha = if (bottomActive) 1f else 0.85f),
                                        modifier = Modifier
                                            .padding(bottom = 8.dp)
                                            .size(30.dp)
                                            .graphicsLayer {
                                                scaleX = iconScale
                                                scaleY = iconScale
                                            }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (isSplitPane) {
            BackHandler { saveAndDismiss() }
            Surface(
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier.fillMaxSize()
            ) {
                playlistDetailBody(true)
            }
        } else {
            ModalBottomSheet(
                onDismissRequest = { saveAndDismiss() },
                sheetState = rememberModalBottomSheetState(
                    skipPartiallyExpanded = true,
                    confirmValueChange = { !smoothReorderState.isDragging }
                ),
                modifier = Modifier.fillMaxHeight()
            ) {
                playlistDetailBody(false)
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

        ModalBottomSheet(
            onDismissRequest = { playlistForActionSheet = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 16.dp)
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
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val nameVal = shareName
                        val authorVal = shareAuthor
                        val noteVal = shareNote
                        playlistToShare = null
                        executePlaylistShare(targetPlaylist, nameVal, authorVal, noteVal)
                    }
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share")
                }
            },
            dismissButton = {
                TextButton(onClick = { playlistToShare = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Single Track Long-Press Action Sheet (compact rows so every option fits immediately)
    trackForActionSheet?.let { targetTrack ->
        ModalBottomSheet(
            onDismissRequest = { trackForActionSheet = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TrackArt(
                        track = targetTrack,
                        modifier = Modifier.size(44.dp),
                        iconSize = 20.dp
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = targetTrack.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            modifier = Modifier.basicMarquee()
                        )
                        Text(
                            text = targetTrack.artist ?: "Unknown Artist",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))

                // Play Next (shown on top while a track is active in the player)
                if (playerState.currentTrack != null && playerState.currentTrack?.id != targetTrack.id) {
                    CompactSheetActionRow(
                        title = "Play Next",
                        subtitle = "Queue right after the current song",
                        icon = Icons.Default.QueuePlayNext,
                        tint = MaterialTheme.colorScheme.primary,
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
                }

                // Move to Top (handy shortcut when viewing a playlist)
                val openPl = playlistForDetailSheet
                if (openPl != null && openPl.trackIds.indexOf(targetTrack.id) > 0) {
                    CompactSheetActionRow(
                        title = "Move to Top of Playlist",
                        icon = Icons.Default.VerticalAlignTop,
                        onClick = {
                            trackForActionSheet = null
                            val updatedIds = openPl.trackIds.distinct().toMutableList().apply {
                                remove(targetTrack.id)
                                add(0, targetTrack.id)
                            }
                            val updatedPl = openPl.copy(trackIds = updatedIds)
                            playlistForDetailSheet = updatedPl
                            playlistDetailVersion++
                            pendingPlaylistScrollId = targetTrack.id
                            scope.launch(Dispatchers.IO) {
                                libraryRepository.savePlaylist(updatedPl)
                                val loadedPlaylists = libraryRepository.listPlaylists()
                                withContext(Dispatchers.Main) {
                                    playlists = loadedPlaylists
                                    Toast.makeText(context, "Moved '${targetTrack.title}' to top", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    )
                }

                // Share Song (opens Android's native Share Sheet directly)
                CompactSheetActionRow(
                    title = "Share Song",
                    icon = Icons.Default.Share,
                    onClick = {
                        trackForActionSheet = null
                        scope.launch {
                            shareTrackViaSystemSheet(context, targetTrack, libraryRepository)
                        }
                    }
                )

                // Copy Track Name
                CompactSheetActionRow(
                    title = "Copy Name",
                    icon = Icons.Default.ContentCopy,
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("Track Name", targetTrack.title))
                        Toast.makeText(context, "Copied '${targetTrack.title}'", Toast.LENGTH_SHORT).show()
                        trackForActionSheet = null
                    }
                )

                // Find in Playlists
                CompactSheetActionRow(
                    title = "Find in Playlists",
                    icon = Icons.AutoMirrored.Filled.ManageSearch,
                    onClick = {
                        trackForFindInPlaylists = targetTrack
                        trackForActionSheet = null
                    }
                )

                // Enter Multi-Select Mode (only on Tracks tab)
                if (playlistForDetailSheet == null) {
                    CompactSheetActionRow(
                        title = "Select / Multi-Select",
                        icon = Icons.Default.CheckBox,
                        onClick = {
                            isSelectionMode = true
                            selectedTrackIds = setOf(targetTrack.id)
                            trackForActionSheet = null
                        }
                    )
                }

                // Rename Track
                CompactSheetActionRow(
                    title = "Rename Track",
                    icon = Icons.Default.Edit,
                    onClick = {
                        showRenameDialog = targetTrack
                        trackForActionSheet = null
                    }
                )

                // Add to Playlist
                CompactSheetActionRow(
                    title = "Add to Playlist",
                    icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                    onClick = {
                        showAddToPlaylistDialog = targetTrack
                        trackForActionSheet = null
                    }
                )

                // Delete Track
                CompactSheetActionRow(
                    title = "Delete Track",
                    icon = Icons.Default.Delete,
                    tint = MaterialTheme.colorScheme.error,
                    titleColor = MaterialTheme.colorScheme.error,
                    onClick = {
                        trackToDelete = targetTrack
                        trackForActionSheet = null
                    }
                )
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }

    // Detected Shared Song Code Prompt (pasted into Library search bar)
    detectedSharedTrack?.let { sharedTrack ->
        SharedSongDetectedDialog(
            sharedTrack = sharedTrack,
            libraryRepository = libraryRepository,
            sourceExtractor = sourceExtractor,
            downloader = downloader,
            playerController = playerController,
            onShowInLibrary = { trackId ->
                playlistForDetailSheet = null
                selectedTab = LibraryTab.TRACKS
                searchQuery = ""
                libraryRepository.savedSearchQuery = ""
                pendingTracksScrollId = trackId
            },
            onSearchOnline = { query ->
                onNavigateToOnlineSearch(query)
            },
            onLibraryUpdated = { refreshLibrary() },
            onDismiss = { detectedSharedTrack = null }
        )
    }

    // Find Track in Playlists Dialog
    trackForFindInPlaylists?.let { targetTrack ->
        val matchingEntries = remember(playlists, tracks, targetTrack.id) {
            playlists.mapNotNull { pl ->
                val resolvedIds = pl.trackIds.distinct().filter { id -> tracks.any { it.id == id } }
                val pos = resolvedIds.indexOf(targetTrack.id)
                if (pos != -1) Triple(pl, pos + 1, resolvedIds.size) else null
            }
        }

        AlertDialog(
            onDismissRequest = { trackForFindInPlaylists = null },
            title = {
                Column {
                    Text("Find in Playlists")
                    Text(
                        text = targetTrack.title,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.basicMarquee()
                    )
                }
            },
            text = {
                if (matchingEntries.isEmpty()) {
                    Text("This song isn't in any playlists yet.")
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        matchingEntries.forEach { (playlist, position, total) ->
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
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    }
                                },
                                supportingContent = {
                                    Text("Track #$position of $total")
                                },
                                leadingContent = {
                                    val firstTrack = playlist.trackIds.firstNotNullOfOrNull { tid ->
                                        tracks.firstOrNull { it.id == tid }
                                    }
                                    if (firstTrack != null) {
                                        TrackArt(
                                            track = firstTrack,
                                            modifier = Modifier.size(40.dp),
                                            iconSize = 20.dp
                                        )
                                    } else {
                                        Icon(
                                            Icons.AutoMirrored.Filled.QueueMusic,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                },
                                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                                modifier = Modifier.clickable {
                                    trackForFindInPlaylists = null
                                    selectedTab = LibraryTab.PLAYLISTS
                                    playlistForDetailSheet = playlist
                                    pendingPlaylistScrollId = targetTrack.id
                                }
                            )
                            HorizontalDivider()
                        }
                    }
                }
            },
            confirmButton = {
                if (matchingEntries.isEmpty()) {
                    TextButton(
                        onClick = {
                            val track = targetTrack
                            trackForFindInPlaylists = null
                            showAddToPlaylistDialog = track
                        }
                    ) {
                        Text("Add to Playlist")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { trackForFindInPlaylists = null }) {
                    Text("Close")
                }
            }
        )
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
                            val extLink = if (decoded == null) ExternalPlaylistParser.detectPlaylistUrl(clipText) else null
                            val typedName = playlistName.trim().removeSuffix(".m3u").trim()
                            when {
                                decoded != null -> {
                                    showCreatePlaylistDialog = false
                                    openSharedPlaylistPreview(decoded, typedName.ifEmpty { null })
                                }
                                extLink != null -> {
                                    showCreatePlaylistDialog = false
                                    fetchExternalPlaylistLink(extLink, typedName.ifEmpty { null })
                                }
                                else -> {
                                    clipboardError = "No valid Quasar share code or playlist link in clipboard"
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Import from Clipboard")
                    }

                    OutlinedButton(
                        onClick = {
                            showCreatePlaylistDialog = false
                            csvFileLauncher.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "application/vnd.ms-excel", "*/*"))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Import from CSV")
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

    // Import Playlist Preview Dialog (first song thumbnail, count, duration, author, note)
    pendingImportPlan?.let { plan ->
        ImportPlaylistPreviewDialog(
            plan = plan,
            initialName = pendingImportName,
            existingPlaylists = playlists,
            libraryRepository = libraryRepository,
            sourceExtractor = sourceExtractor,
            playlistImporter = playlistImporter,
            onDismiss = { pendingImportPlan = null },
            onImportStarted = { selectedTab = LibraryTab.PLAYLISTS }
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
                            withContext(Dispatchers.Main) {
                                playerController.updateTrackTitle(targetTrack.id, newTitle)
                            }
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
