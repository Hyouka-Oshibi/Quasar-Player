package com.hyouka.quasarplayer.iosui

import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.hyouka.quasarplayer.data.ExternalPlaylistParser
import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.hyouka.quasarplayer.data.SharedPlaylist
import com.hyouka.quasarplayer.data.SharedTrack
import com.hyouka.quasarplayer.source.SearchResult
import com.hyouka.quasarplayer.source.SourceType

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IosSearchScreen(
    state: IosUiSnapshot,
    actions: IosPlatformActions,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    var selectedSource by remember { mutableStateOf(SourceType.YOUTUBE) }
    var searchResults by remember { mutableStateOf<List<SearchResult>>(emptyList()) }
    var isSearching by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var detectedSharedPlaylist by remember { mutableStateOf<SharedPlaylist?>(null) }
    var detectedSharedTrack by remember { mutableStateOf<SharedTrack?>(null) }

    // Source keys (stored ids or the filename [id] bracket) of downloaded tracks,
    // for downloaded-state indicators on search results.
    val downloadedKeys = remember(state.tracks) {
        PlaylistShareCodec.downloadedSourceKeys(state.tracks)
    }

    fun performSearch(queryToSearch: String, sourceToSearch: SourceType) {
        val trimmed = queryToSearch.trim()
        if (trimmed.isBlank()) return
        isSearching = true
        errorMsg = null
        searchResults = emptyList()
        actions.searchOnline(trimmed, sourceToSearch) { found, err ->
            searchResults = found
            errorMsg = err
            isSearching = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        // Search Bar — 1:1 Android SearchScreen.kt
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
                    errorMsg = null
                    actions.importExternalPlaylistUrl(extLink.url) { shared, err ->
                        if (shared != null) detectedSharedPlaylist = shared
                        else if (!err.isNullOrBlank()) errorMsg = err
                    }
                    return@OutlinedTextField
                }

                onSearchQueryChange(newQuery)
                if (newQuery.isBlank()) {
                    searchResults = emptyList()
                    errorMsg = null
                }
            },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Search, link or code") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = {
                        onSearchQueryChange("")
                        searchResults = emptyList()
                        errorMsg = null
                    }) {
                        Icon(Icons.Default.Clear, contentDescription = "Clear")
                    }
                }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = {
                    keyboardController?.hide()
                    if (searchQuery.isNotBlank() && !isSearching) {
                        performSearch(searchQuery, selectedSource)
                    }
                }
            )
        )

        Spacer(modifier = Modifier.height(8.dp))

        // Source Chips + Search FilterChip — 1:1 Android SearchScreen.kt
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = selectedSource == SourceType.YOUTUBE,
                    onClick = {
                        if (selectedSource != SourceType.YOUTUBE) {
                            selectedSource = SourceType.YOUTUBE
                            if (searchQuery.isNotBlank()) {
                                performSearch(searchQuery, SourceType.YOUTUBE)
                            }
                        }
                    },
                    label = { Text("YouTube") }
                )
                FilterChip(
                    selected = selectedSource == SourceType.SOUNDCLOUD,
                    onClick = {
                        if (selectedSource != SourceType.SOUNDCLOUD) {
                            selectedSource = SourceType.SOUNDCLOUD
                            if (searchQuery.isNotBlank()) {
                                performSearch(searchQuery, SourceType.SOUNDCLOUD)
                            }
                        }
                    },
                    label = { Text("SoundCloud") }
                )
            }

            FilterChip(
                selected = isSearching,
                onClick = {
                    keyboardController?.hide()
                    if (searchQuery.isNotBlank() && !isSearching) {
                        performSearch(searchQuery, selectedSource)
                    }
                },
                enabled = searchQuery.isNotBlank(),
                label = {
                    if (isSearching) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("Search")
                    }
                },
                leadingIcon = {
                    if (!isSearching) {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            )
        }

        // Active Downloads Card — 1:1 Android SearchScreen.kt
        if (state.activeDownloads.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = "Active Downloads (${state.activeDownloads.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    state.activeDownloads.forEach { task ->
                        Column(modifier = Modifier.padding(vertical = 4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = task.title,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .weight(1f)
                                        .basicMarquee()
                                )
                                val isComplete = !task.isFailed && (task.progress >= 1f || task.status.equals("Done", ignoreCase = true))
                                Text(
                                    text = if (task.isFailed) "Failed"
                                    else if (isComplete) "Done"
                                    else if (task.status.isNotBlank()) task.status
                                    else if (task.progress < 0f) "Resolving..."
                                    else "${(task.progress * 100).toInt()}%",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (task.isFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                )
                                IconButton(
                                    onClick = { actions.cancelDownload(task.id) },
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Cancel", modifier = Modifier.size(14.dp))
                                }
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            if (!task.isFailed && task.progress < 1f) {
                                if (task.progress < 0f) {
                                    LinearProgressIndicator(
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                } else {
                                    LinearProgressIndicator(
                                        progress = { task.progress.coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (!errorMsg.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    errorMsg!!,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (searchResults.isNotEmpty()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 8.dp)
            ) {
                items(searchResults, key = { it.id }) { result ->
                    val isDownloaded = PlaylistShareCodec.isAlreadyDownloaded(result, downloadedKeys)
                    ListItem(
                        headlineContent = {
                            Text(
                                text = result.title,
                                maxLines = 1,
                                modifier = Modifier.basicMarquee()
                            )
                        },
                        supportingContent = {
                            Text(
                                "${result.uploader ?: "Unknown"} • ${formatMs(result.durationMs)}",
                                maxLines = 1
                            )
                        },
                        leadingContent = {
                            IosTrackArt(
                                pathOrUrl = result.thumbnailUrl,
                                isForeground = state.isForeground,
                                size = 48.dp,
                                cornerRadius = 8.dp
                            )
                        },
                        trailingContent = {
                            if (isDownloaded) {
                                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Default.Check,
                                        contentDescription = "Downloaded",
                                        modifier = Modifier.size(24.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            } else {
                                IconButton(onClick = { actions.downloadResult(result) }) {
                                    Icon(Icons.Default.Download, contentDescription = "Download Immediately")
                                }
                            }
                        },
                        modifier = Modifier.clickable(enabled = !isDownloaded) {
                            actions.downloadResult(result)
                        }
                    )
                    HorizontalDivider()
                }
            }
        }
    }

    val pendingPl = detectedSharedPlaylist
    if (pendingPl != null) {
        AlertDialog(
            onDismissRequest = { detectedSharedPlaylist = null },
            title = { Text("Import Playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Import '${pendingPl.name}' (${pendingPl.items.size} tracks)?")
                    if (!pendingPl.note.isNullOrBlank()) {
                        Text(
                            pendingPl.note!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    actions.importSharedPlaylist(pendingPl)
                    detectedSharedPlaylist = null
                }) { Text("Import") }
            },
            dismissButton = {
                TextButton(onClick = { detectedSharedPlaylist = null }) { Text("Cancel") }
            }
        )
    }

    val pendingTr = detectedSharedTrack
    if (pendingTr != null) {
        AlertDialog(
            onDismissRequest = { detectedSharedTrack = null },
            title = { Text("Shared Song Detected") },
            text = {
                Text("Download '${pendingTr.title}'?")
            },
            confirmButton = {
                Button(onClick = {
                    actions.importSingleSharedTrack(pendingTr)
                    detectedSharedTrack = null
                }) { Text("Download") }
            },
            dismissButton = {
                TextButton(onClick = { detectedSharedTrack = null }) { Text("Cancel") }
            }
        )
    }
}
