package com.hyouka.quasarplayer.iosui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyouka.quasarplayer.data.ExternalPlaylistParser
import com.hyouka.quasarplayer.data.ImportTrackSlot
import com.hyouka.quasarplayer.data.Playlist
import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.hyouka.quasarplayer.data.SharedPlaylist
import com.hyouka.quasarplayer.data.SharedTrack
import com.hyouka.quasarplayer.data.Track

private enum class IosSortMode {
    DATE_ADDED, NAME
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun IosLibraryScreen(
    state: IosUiSnapshot,
    actions: IosPlatformActions,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    initialPlaylistName: String? = null,
    onClearInitialPlaylist: () -> Unit = {},
    onJumpToPlaying: () -> Unit
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    var selectedSubTab by remember { mutableIntStateOf(0) } // 0 = Tracks, 1 = Playlists
    var sortMode by remember { mutableStateOf(IosSortMode.DATE_ADDED) }
    var sortAscending by remember { mutableStateOf(false) }
    var openPlaylistName by remember { mutableStateOf<String?>(null) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var detectedSharedPlaylist by remember { mutableStateOf<SharedPlaylist?>(null) }
    var detectedSharedTrack by remember { mutableStateOf<SharedTrack?>(null) }
    var externalFetchError by remember { mutableStateOf<String?>(null) }
    var showActiveQueueDialog by remember { mutableStateOf(false) }
    var showCompletedReportsDialog by remember { mutableStateOf(false) }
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

    val filteredAndSortedTracks = remember(state.tracks, searchQuery, sortMode, sortAscending) {
        val filtered = PlaylistShareCodec.filterLibraryTracks(state.tracks, searchQuery)
        when (sortMode) {
            IosSortMode.DATE_ADDED -> {
                if (sortAscending) filtered.sortedBy { it.lastModified }
                else filtered.sortedByDescending { it.lastModified }
            }
            IosSortMode.NAME -> {
                if (sortAscending) filtered.sortedBy { it.title.lowercase() }
                else filtered.sortedByDescending { it.title.lowercase() }
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
        ) {
            // Search Bar — 1:1 Android LibraryScreen.kt (no extra buttons beside it)
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { newQuery ->
                    val decodedSong = PlaylistShareCodec.decodeTrack(newQuery)
                    if (decodedSong != null) {
                        onSearchQueryChange("")
                        keyboardController?.hide()
                        detectedSharedTrack = decodedSong
                        return@OutlinedTextField
                    }

                    val decodedPlaylist = PlaylistShareCodec.decode(newQuery)
                    if (decodedPlaylist != null) {
                        onSearchQueryChange("")
                        keyboardController?.hide()
                        detectedSharedPlaylist = decodedPlaylist
                        return@OutlinedTextField
                    }

                    val extLink = ExternalPlaylistParser.detectPlaylistUrl(newQuery)
                    if (extLink != null) {
                        onSearchQueryChange("")
                        keyboardController?.hide()
                        if (!state.downloaderEnabled) {
                            externalFetchError = "Missing yt-dlp (Bare edition): playlist links require the Full IPA from Settings → Online Downloader."
                        } else {
                            externalFetchError = null
                            actions.importExternalPlaylistUrl(extLink.url) { shared, err ->
                                if (shared != null) detectedSharedPlaylist = shared
                                else if (!err.isNullOrBlank()) externalFetchError = err
                            }
                        }
                        return@OutlinedTextField
                    }

                    onSearchQueryChange(newQuery)
                },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Search, link or code") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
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

            // PrimaryTabRow — 1:1 Android LibraryScreen.kt (below search bar)
            PrimaryTabRow(selectedTabIndex = selectedSubTab) {
                Tab(
                    selected = selectedSubTab == 0,
                    onClick = { selectedSubTab = 0 },
                    text = { Text("Tracks (${filteredAndSortedTracks.size})") }
                )
                Tab(
                    selected = selectedSubTab == 1,
                    onClick = { selectedSubTab = 1 },
                    text = { Text("Playlists (${state.playlists.size})") }
                )
            }

            // Unified Clickable Live Download & Import Queue Card (visible on Tracks & Playlists)
            val imp = state.importBanner
            val standaloneDownloads = remember(state.activeDownloads) {
                state.activeDownloads.filter { !it.fromPlaylistImport && !it.isFailed }
            }
            val showActiveCard = imp.isImporting || imp.queuedPlaylists.isNotEmpty() || standaloneDownloads.isNotEmpty()
            if (showActiveCard) {
                Spacer(modifier = Modifier.height(8.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showActiveQueueDialog = true }
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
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
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (first.status.isNotBlank()) {
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = first.status,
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

                        if (standaloneDownloads.isNotEmpty() && (imp.isImporting || imp.queuedPlaylists.isNotEmpty())) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.16f))
                        }

                        if (imp.isImporting) {
                            Text(
                                text = "Importing '${imp.playlistName}' (${imp.completedCount}/${imp.totalCount})",
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (imp.currentTitle.isNotBlank()) {
                                Text(
                                    text = imp.currentTitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (imp.totalCount > 0) {
                                val fraction = (imp.completedCount.toFloat() / imp.totalCount.toFloat()).coerceIn(0f, 1f)
                                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                            }
                        }

                        if (imp.queuedPlaylists.isNotEmpty()) {
                            val previewNames = imp.queuedPlaylists.take(2).joinToString(", ") { it.playlistName }
                            val extra = if (imp.queuedPlaylists.size > 2) " +${imp.queuedPlaylists.size - 2} more" else ""
                            Text(
                                text = "Queued (${imp.queuedPlaylists.size}): $previewNames$extra",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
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
            val completedReports = imp.completedReports
            if (completedReports.isNotEmpty() || (!imp.isImporting && !imp.summaryMessage.isNullOrBlank())) {
                val totalFailed = completedReports.sumOf { it.failedCount }
                val hasErrors = totalFailed > 0
                val headline = when {
                    completedReports.size == 1 -> completedReports.first().summaryMessage
                    completedReports.size > 1 -> buildString {
                        append("${completedReports.size} playlists finished")
                        if (totalFailed > 0) append(" ($totalFailed failed/skipped)")
                    }
                    else -> imp.summaryMessage.orEmpty()
                }
                Spacer(modifier = Modifier.height(6.dp))
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (hasErrors) {
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (completedReports.isNotEmpty()) showCompletedReportsDialog = true
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = headline,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = if (hasErrors) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface
                            )
                            if (completedReports.size > 1) {
                                Text(
                                    text = "Tap to view all completed imports",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (hasErrors) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        IconButton(onClick = { actions.dismissImportSummary() }) {
                            Icon(Icons.Default.Close, contentDescription = "Dismiss")
                        }
                    }
                }
            }

            if (selectedSubTab == 0) {
                Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    // Sort buttons row — 1:1 Android LibraryScreen.kt
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = {
                                sortMode = if (sortMode == IosSortMode.DATE_ADDED) IosSortMode.NAME else IosSortMode.DATE_ADDED
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.Sort,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (sortMode == IosSortMode.DATE_ADDED) "Date Added" else "Name", maxLines = 1)
                        }

                        OutlinedButton(
                            onClick = { sortAscending = !sortAscending },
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
                            Text(
                                if (searchQuery.isBlank()) "No tracks found in Quasar Player"
                                else "No matching tracks"
                            )
                        }
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            itemsIndexed(filteredAndSortedTracks, key = { _, t -> t.id }) { idx, track ->
                                val isCurrent = state.currentTrack?.id == track.id
                                IosTrackListItem(
                                    track = track,
                                    isCurrent = isCurrent,
                                    isPlaying = state.isPlaying,
                                    isForeground = state.isForeground,
                                    onClick = {
                                        if (isCurrent) onJumpToPlaying()
                                        else actions.playTracks(filteredAndSortedTracks, idx, null)
                                    },
                                    onLongClick = { sheetTrack = track }
                                )
                                HorizontalDivider()
                            }
                        }
                    }
                }
            } else {
                val tracksById = remember(state.tracks) { state.tracks.associateBy { it.id } }
                val filteredPlaylists = remember(state.playlists, searchQuery) {
                    val q = searchQuery.trim()
                    if (q.isEmpty()) state.playlists
                    else state.playlists.filter { it.name.contains(q, ignoreCase = true) }
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (filteredPlaylists.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                if (searchQuery.isBlank()) "No playlists yet" else "No matching playlists"
                            )
                        }
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(top = 8.dp, bottom = 84.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            itemsIndexed(filteredPlaylists, key = { _, p -> p.name }) { _, playlist ->
                                val plTracks = playlist.trackIds.mapNotNull { tracksById[it] }
                                val totalMs = plTracks.sumOf { it.durationMs }
                                ListItem(
                                    headlineContent = {
                                        Text(
                                            playlist.name,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    supportingContent = {
                                        Text(
                                            buildString {
                                                append("${plTracks.size} songs • ${formatTotalDuration(totalMs)}")
                                                if (!playlist.author.isNullOrBlank()) append(" • by ${playlist.author}")
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    leadingContent = {
                                        IosTrackArt(
                                            pathOrUrl = plTracks.firstOrNull()?.artworkPath,
                                            isForeground = state.isForeground,
                                            size = 48.dp,
                                            cornerRadius = 8.dp
                                        )
                                    },
                                    modifier = Modifier.clickable { openPlaylistName = playlist.name }
                                )
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        }

        if (selectedSubTab == 1) {
            FloatingActionButton(
                onClick = { showCreatePlaylist = true },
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
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Playlist Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = {
                            showCreatePlaylist = false
                            actions.pickCsvPlaylist { shared, err ->
                                if (shared != null) detectedSharedPlaylist = shared
                                else if (!err.isNullOrBlank()) externalFetchError = err
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Import from CSV")
                    }
                }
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

    val pendingPl = detectedSharedPlaylist
    if (pendingPl != null) {
        val importPlan = remember(pendingPl, state.tracks) {
            PlaylistShareCodec.buildImportPlan(
                shared = pendingPl,
                libraryTracks = state.tracks,
                readPurl = { null }
            )
        }
        AlertDialog(
            onDismissRequest = { detectedSharedPlaylist = null },
            title = { Text("Import Playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Import '${pendingPl.name}' (${importPlan.slots.size} tracks)?")
                    Text(
                        text = buildString {
                            append("${importPlan.matchedCount} already in library")
                            if (importPlan.missingDownloadableCount > 0) {
                                append(" • ${importPlan.missingDownloadableCount} missing")
                            }
                            if (importPlan.localOnlyCount > 0) {
                                append(" • ${importPlan.localOnlyCount} local-only")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!pendingPl.note.isNullOrBlank()) {
                        Text(
                            pendingPl.note!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (!state.downloaderEnabled && importPlan.missingDownloadableCount > 0) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Missing yt-dlp (Bare edition): ${importPlan.missingDownloadableCount} missing track(s) cannot be downloaded. Sideload the Full IPA from Settings → Online Downloader to download missing tracks.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                if (!state.downloaderEnabled) {
                    Button(
                        enabled = importPlan.matchedCount > 0,
                        onClick = {
                            actions.importSharedPlaylist(pendingPl)
                            detectedSharedPlaylist = null
                        }
                    ) { Text("Import Local (${importPlan.matchedCount})") }
                } else {
                    Button(onClick = {
                        actions.importSharedPlaylist(pendingPl)
                        detectedSharedPlaylist = null
                    }) { Text("Import") }
                }
            },
            dismissButton = {
                TextButton(onClick = { detectedSharedPlaylist = null }) { Text("Cancel") }
            }
        )
    }

    if (showActiveQueueDialog) {
        val imp = state.importBanner
        val standalone = remember(state.activeDownloads) {
            state.activeDownloads.filter { !it.fromPlaylistImport && !it.isFailed }
        }
        val activePlaylistTask = remember(state.activeDownloads) {
            state.activeDownloads.firstOrNull { it.fromPlaylistImport && !it.isFailed }
        }
        AlertDialog(
            onDismissRequest = { showActiveQueueDialog = false },
            title = { Text("Download & Import Queue") },
            text = {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (standalone.isEmpty() && !imp.isImporting && imp.queuedPlaylists.isEmpty()) {
                        item(key = "ios_q_empty") {
                            Text(
                                "All downloads and playlist imports have finished.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (standalone.isNotEmpty()) {
                        item(key = "ios_q_single_hdr") {
                            Text(
                                "Single Song Downloads (${standalone.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        itemsIndexed(standalone, key = { _, t -> "ios_s_${t.id}" }) { _, task ->
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            task.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (task.status.isNotBlank()) {
                                            Text(
                                                task.status,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    if (task.progress >= 0f) {
                                        LinearProgressIndicator(
                                            progress = { task.progress.coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    } else {
                                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                    }
                                }
                            }
                        }
                    }

                    if (standalone.isNotEmpty() && (imp.isImporting || imp.queuedPlaylists.isNotEmpty())) {
                        item(key = "ios_q_sep1") { HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp)) }
                    }

                    if (imp.isImporting) {
                        item(key = "ios_q_pl_hdr") {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "Playlist: \"${imp.playlistName}\" (${imp.completedCount}/${imp.totalCount})",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (imp.totalCount > 0) {
                                    LinearProgressIndicator(
                                        progress = { (imp.completedCount.toFloat() / imp.totalCount.toFloat()).coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                        itemsIndexed(imp.activeQueueTracks, key = { idx, item -> "ios_aq_${idx}_${item.title}" }) { _, item ->
                            val bg = when (item.status) {
                                "DOWNLOADING" -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                "FAILED" -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                                "COMPLETED", "ALREADY_LOCAL" -> MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.45f)
                                else -> MaterialTheme.colorScheme.surfaceContainerLow
                            }
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = bg,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        when (item.status) {
                                            "DOWNLOADING" -> CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                            "COMPLETED", "ALREADY_LOCAL" -> Icon(
                                                Icons.Default.CheckCircle,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            "FAILED" -> Icon(
                                                Icons.Default.ErrorOutline,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            else -> Icon(
                                                Icons.Default.Schedule,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                item.title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = if (item.status == "DOWNLOADING") FontWeight.SemiBold else FontWeight.Normal,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val detail = if (item.status == "DOWNLOADING" && !activePlaylistTask?.status.isNullOrBlank()) {
                                                activePlaylistTask!!.status
                                            } else item.detail.ifBlank { item.status }
                                            Text(
                                                detail,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (item.status == "FAILED") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    if (item.status == "DOWNLOADING" && activePlaylistTask != null) {
                                        if (activePlaylistTask.progress >= 0f) {
                                            LinearProgressIndicator(
                                                progress = { activePlaylistTask.progress.coerceIn(0f, 1f) },
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        } else {
                                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (imp.isImporting && imp.queuedPlaylists.isNotEmpty()) {
                        item(key = "ios_q_sep2") { HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp)) }
                    }

                    if (imp.queuedPlaylists.isNotEmpty()) {
                        item(key = "ios_q_stack_hdr") {
                            Text(
                                "Queued Playlists Up Next (${imp.queuedPlaylists.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        itemsIndexed(imp.queuedPlaylists, key = { _, q -> "ios_qpl_${q.id}" }) { _, queued ->
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Filled.PlaylistPlay,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                queued.playlistName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                "${queued.trackCount} tracks",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        IconButton(
                                            onClick = { actions.removeQueuedPlaylist(queued.id) },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(Icons.Default.Close, contentDescription = "Remove", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    if (queued.previewTitles.isNotEmpty()) {
                                        Text(
                                            queued.previewTitles.joinToString(" • "),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (imp.isImporting || imp.queuedPlaylists.isNotEmpty()) {
                    OutlinedButton(
                        onClick = {
                            actions.cancelImportQueue()
                            showActiveQueueDialog = false
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) { Text("Stop Queue") }
                }
            },
            dismissButton = {
                TextButton(onClick = { showActiveQueueDialog = false }) { Text("Close") }
            }
        )
    }

    if (showCompletedReportsDialog && state.importBanner.completedReports.isNotEmpty()) {
        val reports = state.importBanner.completedReports
        AlertDialog(
            onDismissRequest = { showCompletedReportsDialog = false },
            title = { Text("Import Summary (${reports.size})") },
            text = {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(reports, key = { _, r -> "ios_rep_${r.id}" }) { _, rep ->
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (rep.failedCount > 0) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                            else MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(rep.playlistName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(rep.summaryMessage, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    actions.dismissImportSummary()
                    showCompletedReportsDialog = false
                }) { Text("Clear All") }
            },
            dismissButton = {
                TextButton(onClick = { showCompletedReportsDialog = false }) { Text("Close") }
            }
        )
    }

    externalFetchError?.let { err ->
        AlertDialog(
            onDismissRequest = { externalFetchError = null },
            title = { Text("Playlist Import Failed") },
            text = { Text(err) },
            confirmButton = {
                TextButton(onClick = { externalFetchError = null }) { Text("OK") }
            }
        )
    }

    val pendingTr = detectedSharedTrack
    if (pendingTr != null) {
        val trackSlot = remember(pendingTr, state.tracks) {
            PlaylistShareCodec.matchSingleTrack(
                shared = pendingTr,
                libraryTracks = state.tracks,
                readPurl = { null }
            )
        }
        AlertDialog(
            onDismissRequest = { detectedSharedTrack = null },
            title = { Text("Shared Song Detected") },
            text = {
                when (trackSlot) {
                    is ImportTrackSlot.Matched -> Text("'${pendingTr.title}' is already in your library.")
                    is ImportTrackSlot.MissingLocalOnly -> Text("'${pendingTr.title}' is local-only and has no online download link.")
                    is ImportTrackSlot.MissingDownloadable -> {
                        if (state.downloaderEnabled) {
                            Text("Download '${pendingTr.title}'?")
                        } else {
                            Text("Missing yt-dlp (Bare edition): '${pendingTr.title}' is not in your library. Sideload the Full IPA from Settings → Online Downloader to download it.")
                        }
                    }
                }
            },
            confirmButton = {
                when {
                    trackSlot is ImportTrackSlot.Matched -> {
                        Button(onClick = {
                            actions.importSingleSharedTrack(pendingTr)
                            detectedSharedTrack = null
                        }) { Text("Play") }
                    }
                    trackSlot is ImportTrackSlot.MissingDownloadable && state.downloaderEnabled -> {
                        Button(onClick = {
                            actions.importSingleSharedTrack(pendingTr)
                            detectedSharedTrack = null
                        }) { Text("Download") }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { detectedSharedTrack = null }) {
                    Text(if (trackSlot is ImportTrackSlot.MissingDownloadable && !state.downloaderEnabled) "Close" else "Cancel")
                }
            }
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun IosTrackListItem(
    track: Track,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isForeground: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    ListItem(
        headlineContent = {
            Text(
                text = track.title,
                maxLines = 1,
                color = if (isCurrent) MaterialTheme.colorScheme.primary else Color.Unspecified,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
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
            IosTrackArt(
                pathOrUrl = track.artworkPath,
                isForeground = isForeground,
                size = 48.dp,
                cornerRadius = 8.dp
            )
        },
        trailingContent = if (isCurrent) {
            {
                Icon(
                    imageVector = if (isPlaying) Icons.Default.GraphicEq else Icons.Default.Pause,
                    contentDescription = if (isPlaying) "Playing" else "Paused",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        } else null,
        colors = ListItemDefaults.colors(
            containerColor = if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
            else Color.Transparent
        ),
        modifier = Modifier.combinedClickable(
            onClick = onClick,
            onLongClick = onLongClick
        )
    )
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

        Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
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

        LazyColumn(modifier = Modifier.fillMaxSize()) {
            itemsIndexed(plTracks, key = { idx, t -> "${t.id}_$idx" }) { idx, track ->
                val isCurrent = state.currentTrack?.id == track.id
                IosTrackListItem(
                    track = track,
                    isCurrent = isCurrent,
                    isPlaying = state.isPlaying,
                    isForeground = state.isForeground,
                    onClick = {
                        if (isCurrent) onJumpToPlaying()
                        else actions.playTracks(plTracks, idx, playlist.name)
                    },
                    onLongClick = {
                        val updated = plTracks.filterIndexed { i, _ -> i != idx }.map { it.id }
                        actions.updatePlaylistTrackOrder(playlist.name, updated)
                    }
                )
                HorizontalDivider()
            }
        }
    }
}
