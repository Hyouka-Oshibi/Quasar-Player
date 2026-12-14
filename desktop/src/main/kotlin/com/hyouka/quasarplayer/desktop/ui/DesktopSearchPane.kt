package com.hyouka.quasarplayer.desktop.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.hyouka.quasarplayer.desktop.DesktopAudioPlayer
import com.hyouka.quasarplayer.desktop.DesktopDownloader
import com.hyouka.quasarplayer.desktop.DesktopLibraryRepository
import com.hyouka.quasarplayer.desktop.DesktopSourceExtractor
import com.hyouka.quasarplayer.desktop.DesktopToolManager
import com.hyouka.quasarplayer.source.SearchResult
import com.hyouka.quasarplayer.source.SourceType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DesktopSearchPane(
    sourceExtractor: DesktopSourceExtractor,
    downloader: DesktopDownloader,
    libraryRepository: DesktopLibraryRepository,
    audioPlayer: DesktopAudioPlayer,
    toolManager: DesktopToolManager,
    onTrackDownloaded: () -> Unit,
    onOpenImportPlaylist: (String) -> Unit,
    onOpenSharedTrack: (String) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val activeDownloads by downloader.activeDownloads.collectAsState()
    val toolStatus by toolManager.status.collectAsState()
    val playerState by audioPlayer.state.collectAsState()

    var query by remember { mutableStateOf(libraryRepository.savedSearchQuery) }
    var selectedSource by remember { mutableStateOf(libraryRepository.savedSelectedSource) }
    var results by remember {
        mutableStateOf(
            libraryRepository.getCachedResults(selectedSource, query) ?: emptyList()
        )
    }
    var isSearching by remember { mutableStateOf(false) }
    var previewLoadingId by remember { mutableStateOf<String?>(null) }
    var activePreviewId by remember { mutableStateOf<String?>(null) }

    // Source keys (stored ids or the filename [id] bracket) of downloaded tracks,
    // for downloaded-state indicators on search results.
    var downloadedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var downloadedRefreshTick by remember { mutableStateOf(0) }

    LaunchedEffect(results, downloadedRefreshTick) {
        downloadedKeys = withContext(Dispatchers.IO) {
            PlaylistShareCodec.downloadedSourceKeys(libraryRepository.loadCachedIndex())
        }
    }

    LaunchedEffect(playerState.previewPlayingUrl) {
        if (playerState.previewPlayingUrl == null) {
            activePreviewId = null
        }
    }

    fun executeSearch() {
        val trimmed = query.trim()
        libraryRepository.savedSearchQuery = trimmed
        libraryRepository.savedSelectedSource = selectedSource
        if (trimmed.isEmpty()) {
            results = emptyList()
            return
        }

        // Check if user pasted a Quasar share code
        if (PlaylistShareCodec.decode(trimmed) != null ||
            com.hyouka.quasarplayer.data.ExternalPlaylistParser.detectPlaylistUrl(trimmed) != null
        ) {
            onOpenImportPlaylist(trimmed)
            return
        }
        if (PlaylistShareCodec.decodeTrack(trimmed) != null) {
            onOpenSharedTrack(trimmed)
            return
        }

        scope.launch {
            isSearching = true
            try {
                val direct = sourceExtractor.parseDirectUrl(trimmed)
                val found = if (direct != null) {
                    listOf(direct)
                } else {
                    sourceExtractor.search(trimmed, selectedSource)
                }
                results = found
                libraryRepository.setCachedResults(selectedSource, trimmed, found)
                if (found.isEmpty()) {
                    onShowMessage("No results found")
                }
            } catch (e: Exception) {
                onShowMessage("Search failed: ${e.message}")
            } finally {
                isSearching = false
            }
        }
    }

    Column(modifier = modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        // Missing audio engine banner (only if ffmpeg is missing while Search is open)
        if (!toolStatus.hasFfmpeg) {
            Card(
                shape = QuasarShapes.Control,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Default.Build, contentDescription = null)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Install ffmpeg for audio conversion & playback",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                toolStatus.installMessage ?: "Click Install to download the official ffmpeg binary.",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Button(
                            shape = QuasarShapes.Control,
                            onClick = {
                                scope.launch {
                                    val res = toolManager.installFfmpeg()
                                    if (res.isSuccess) {
                                        onShowMessage("ffmpeg installed!")
                                    } else {
                                        onShowMessage("ffmpeg setup failed: ${res.exceptionOrNull()?.message}")
                                    }
                                }
                            },
                            enabled = !toolStatus.isInstalling
                        ) {
                            Text(if (toolStatus.isInstalling) "Installing..." else "Install ffmpeg")
                        }
                    }
                    if (toolStatus.isInstalling) {
                        val p = toolStatus.installProgress
                        if (p != null) {
                            LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }

        // Search box (platform-neutral; direct links & playlists auto-detected in backend)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = {
                    query = it
                    libraryRepository.savedSearchQuery = it
                },
                placeholder = { Text("Search, link or code") },
                singleLine = true,
                shape = QuasarShapes.Control,
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = {
                            query = ""
                            libraryRepository.savedSearchQuery = ""
                            results = emptyList()
                        }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear")
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { executeSearch() }),
                modifier = Modifier.weight(1f)
            )

            Button(
                onClick = { executeSearch() },
                enabled = query.isNotBlank() && !isSearching,
                shape = QuasarShapes.Control,
                modifier = Modifier.height(52.dp)
            ) {
                if (isSearching) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Text("Search")
                }
            }
        }

        // Instant share-code & external playlist URL detection card
        val detectedPlaylist = remember(query) { PlaylistShareCodec.decode(query) }
        val detectedTrack = remember(query) { PlaylistShareCodec.decodeTrack(query) }
        val detectedExternalPlaylist = remember(query, detectedPlaylist) {
            if (detectedPlaylist == null) com.hyouka.quasarplayer.data.ExternalPlaylistParser.detectPlaylistUrl(query) else null
        }
        if (detectedPlaylist != null) {
            Spacer(Modifier.height(8.dp))
            Card(shape = QuasarShapes.Control, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null)
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Shared Playlist: ${detectedPlaylist.name}", fontWeight = FontWeight.SemiBold)
                        Text("${detectedPlaylist.items.size} tracks", style = MaterialTheme.typography.bodySmall)
                    }
                    Button(shape = QuasarShapes.Control, onClick = { onOpenImportPlaylist(query) }) { Text("Import") }
                }
            }
        } else if (detectedExternalPlaylist != null) {
            Spacer(Modifier.height(8.dp))
            Card(shape = QuasarShapes.Control, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null)
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Playlist Detected", fontWeight = FontWeight.SemiBold)
                        Text("Import & download missing tracks", style = MaterialTheme.typography.bodySmall)
                    }
                    Button(shape = QuasarShapes.Control, onClick = { onOpenImportPlaylist(detectedExternalPlaylist.url) }) { Text("Import") }
                }
            }
        } else if (detectedTrack != null) {
            Spacer(Modifier.height(8.dp))
            Card(shape = QuasarShapes.Control, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.MusicNote, contentDescription = null)
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Shared Song: ${detectedTrack.title}", fontWeight = FontWeight.SemiBold)
                        Text("Play if local or download", style = MaterialTheme.typography.bodySmall)
                    }
                    Button(shape = QuasarShapes.Control, onClick = { onOpenSharedTrack(query) }) { Text("Open") }
                }
            }
        }

        // Active Downloads card
        if (activeDownloads.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Card(
                shape = QuasarShapes.Control,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Downloading (${activeDownloads.size})",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    activeDownloads.forEach { task ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    task.title,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(task.status, style = MaterialTheme.typography.labelSmall)
                            }
                            if (task.progress < 0f) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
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

        Spacer(Modifier.height(10.dp))

        // Results list
        if (results.isEmpty() && !isSearching) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "Search music, or paste a direct media link or share code.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                items(results, key = { "${it.source.name}:${it.id}" }) { item ->
                    val isDownloaded = PlaylistShareCodec.isAlreadyDownloaded(item, downloadedKeys)
                    val isPreviewing = activePreviewId == item.id && playerState.previewPlayingUrl != null
                    val isLoadingPreview = previewLoadingId == item.id
                    val interactionSource = remember { MutableInteractionSource() }
                    val isHovered by interactionSource.collectIsHoveredAsState()
                    val cardBg by animateColorAsState(
                        targetValue = if (isHovered) MaterialTheme.colorScheme.surfaceContainerHigh
                        else MaterialTheme.colorScheme.surfaceContainer,
                        animationSpec = tween(150)
                    )
                    val borderColor by animateColorAsState(
                        targetValue = when {
                            isPreviewing -> MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                            isHovered -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                            else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
                        },
                        animationSpec = tween(150)
                    )

                    Surface(
                        shape = QuasarShapes.Control,
                        color = cardBg,
                        border = BorderStroke(1.dp, borderColor),
                        modifier = Modifier
                            .fillMaxWidth()
                            .hoverable(interactionSource)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            DesktopTrackArt(pathOrUrl = item.thumbnailUrl, size = 56.dp, cornerRadius = QuasarShapes.SmallRadius)

                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    text = item.title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val sub = buildString {
                                    append(item.uploader ?: "Unknown")
                                    if (item.durationMs > 0L) append(" • ${formatDurationMs(item.durationMs)}")
                                }
                                Text(
                                    text = sub,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            // Stream Preview Button
                            FilledTonalIconButton(
                                shape = QuasarShapes.Control,
                                modifier = Modifier.size(42.dp).handCursor(),
                                onClick = {
                                    if (isPreviewing) {
                                        audioPlayer.stopPreview()
                                        activePreviewId = null
                                    } else {
                                        scope.launch {
                                            previewLoadingId = item.id
                                            val infoRes = sourceExtractor.getStreamInfo(item.webpageUrl)
                                            previewLoadingId = null
                                            if (infoRes.isSuccess) {
                                                activePreviewId = item.id
                                                audioPlayer.playPreviewUrl(infoRes.getOrThrow().audioStreamUrl)
                                            } else {
                                                onShowMessage("Preview failed: ${infoRes.exceptionOrNull()?.message}")
                                            }
                                        }
                                    }
                                },
                                enabled = !isLoadingPreview
                            ) {
                                when {
                                    isLoadingPreview -> CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    isPreviewing -> Icon(Icons.Default.Stop, contentDescription = "Stop Preview")
                                    else -> Icon(Icons.Default.PlayArrow, contentDescription = "Preview")
                                }
                            }

                            // Download Button / downloaded state
                            if (isDownloaded) {
                                Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Default.Check,
                                        contentDescription = "Downloaded",
                                        modifier = Modifier.size(24.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            } else {
                                FilledIconButton(
                                    shape = QuasarShapes.Control,
                                    modifier = Modifier.size(42.dp).handCursor(),
                                    onClick = {
                                        scope.launch {
                                            val res = downloader.downloadAudio(item)
                                            if (res.isSuccess) {
                                                downloadedRefreshTick++
                                                onTrackDownloaded()
                                                onShowMessage("Downloaded \"${res.getOrThrow().title}\"")
                                            } else {
                                                onShowMessage("Download failed: ${res.exceptionOrNull()?.message}")
                                            }
                                        }
                                    }
                                ) {
                                    Icon(Icons.Default.Download, contentDescription = "Download Opus")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
