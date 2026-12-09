package com.hyouka.quasarplayer.iosui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.ui.settings.ArtworkAspectMode

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun IosPlayingScreen(
    state: IosUiSnapshot,
    actions: IosPlatformActions,
    onJumpToLibrary: () -> Unit,
    onOpenPlaylist: (String) -> Unit
) {
    val track = state.currentTrack
    val glowPrimary = MaterialTheme.colorScheme.primary
    val isDarkSurface = MaterialTheme.colorScheme.background.luminance() < 0.5f

    var isSeeking by remember { mutableStateOf(false) }
    var sliderPos by remember { mutableFloatStateOf(0f) }
    var showTrackSheet by remember { mutableStateOf(false) }
    var showAddToPlaylistDialog by remember { mutableStateOf(false) }

    val totalDuration = state.durationMs.coerceAtLeast(track?.durationMs ?: 1L).coerceAtLeast(1L).toFloat()
    val displayPos = if (isSeeking) sliderPos else state.currentPositionMs.toFloat()

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                val center = Offset(size.width * 0.5f, size.height * 0.36f)
                val radius = maxOf(size.width, size.height) * 0.65f
                val peak = when {
                    track == null -> if (isDarkSurface) 0.10f else 0.05f
                    state.isPlaying -> if (isDarkSurface) 0.22f else 0.12f
                    else -> if (isDarkSurface) 0.14f else 0.07f
                }
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            glowPrimary.copy(alpha = peak),
                            glowPrimary.copy(alpha = peak * 0.3f),
                            Color.Transparent
                        ),
                        center = center,
                        radius = radius
                    )
                )
            }
    ) {
        val isShortLandscape = maxWidth >= 540.dp && maxHeight < 520.dp
        val contentPadding = if (isShortLandscape) 16.dp else 24.dp

        val headerContent: @Composable () -> Unit = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Now Playing",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val plName = state.activePlaylistName
                if (!plName.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "($plName)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onOpenPlaylist(plName) }
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                            .basicMarquee()
                    )
                }
            }
        }

        val trackInfoContent: @Composable () -> Unit = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = track?.title ?: "No Track Selected",
                    style = if (isShortLandscape) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .combinedClickable(
                            onClick = {},
                            onLongClick = { if (track != null) showTrackSheet = true }
                        )
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                        .basicMarquee()
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = track?.artist ?: "Unknown Artist",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.basicMarquee()
                )
            }
        }

        val seekAndTransportContent: @Composable () -> Unit = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Slider(
                    value = displayPos.coerceIn(0f, totalDuration),
                    onValueChange = { pos ->
                        isSeeking = true
                        sliderPos = pos
                    },
                    onValueChangeFinished = {
                        actions.seekTo(sliderPos.toLong())
                        isSeeking = false
                    },
                    valueRange = 0f..totalDuration,
                    enabled = track != null,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = formatMs(displayPos.toLong()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = formatMs(state.durationMs.coerceAtLeast(track?.durationMs ?: 0L)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(Modifier.height(if (isShortLandscape) 8.dp else 16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { actions.toggleShuffle() }) {
                        Icon(
                            imageVector = Icons.Default.Shuffle,
                            contentDescription = "Shuffle",
                            tint = if (state.shuffleEnabled) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    IconButton(
                        onClick = { actions.skipToPrevious() },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipPrevious,
                            contentDescription = "Previous",
                            modifier = Modifier.size(34.dp)
                        )
                    }

                    // Play / Pause FAB — exact 1:1 Android PlayingScreen.kt (rounded square)
                    FloatingActionButton(
                        onClick = { actions.togglePlayPause() },
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    ) {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (state.isPlaying) "Pause" else "Play",
                            modifier = Modifier.size(36.dp)
                        )
                    }

                    IconButton(
                        onClick = { actions.skipToNext() },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipNext,
                            contentDescription = "Next",
                            modifier = Modifier.size(34.dp)
                        )
                    }

                    IconButton(onClick = { actions.cycleRepeatMode() }) {
                        val repIcon = if (state.repeatMode == 1) Icons.Default.RepeatOne else Icons.Default.Repeat
                        Icon(
                            imageVector = repIcon,
                            contentDescription = "Repeat",
                            tint = if (state.repeatMode > 0) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        if (isShortLandscape) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                BoxWithConstraints(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxHeight()
                        .weight(0.42f)
                ) {
                    val slotH = (maxHeight * 0.88f).coerceIn(140.dp, 280.dp)
                    val slotW = if (state.artworkAspectMode == ArtworkAspectMode.ADAPTIVE) {
                        (maxWidth - 4.dp).coerceIn(140.dp, 340.dp)
                    } else {
                        minOf(maxWidth - 4.dp, slotH).coerceIn(140.dp, 280.dp)
                    }
                    IosHeroTrackArt(
                        artworkPath = track?.artworkPath,
                        aspectMode = state.artworkAspectMode,
                        isForeground = state.isForeground,
                        maxWidth = slotW,
                        maxHeight = slotH,
                        cornerRadius = 16.dp,
                        onLongClick = { if (track != null) showTrackSheet = true }
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(0.58f)
                        .fillMaxHeight(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceEvenly
                ) {
                    headerContent()
                    trackInfoContent()
                    seekAndTransportContent()
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                headerContent()

                BoxWithConstraints(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(vertical = 12.dp)
                ) {
                    val slotH = maxHeight.coerceIn(160.dp, 350.dp)
                    val slotW = if (state.artworkAspectMode == ArtworkAspectMode.ADAPTIVE) {
                        (maxWidth * 0.94f).coerceIn(160.dp, 460.dp)
                    } else {
                        minOf(maxWidth * 0.85f, slotH).coerceIn(160.dp, 340.dp)
                    }
                    IosHeroTrackArt(
                        artworkPath = track?.artworkPath,
                        aspectMode = state.artworkAspectMode,
                        isForeground = state.isForeground,
                        maxWidth = slotW,
                        maxHeight = slotH,
                        cornerRadius = 16.dp,
                        onLongClick = { if (track != null) showTrackSheet = true }
                    )
                }

                trackInfoContent()
                Spacer(Modifier.height(12.dp))
                seekAndTransportContent()
            }
        }
    }

    if (showTrackSheet && track != null) {
        IosTrackActionBottomSheet(
            track = track,
            isForeground = state.isForeground,
            onDismiss = { showTrackSheet = false },
            onShowInLibrary = {
                showTrackSheet = false
                onJumpToLibrary()
            },
            onShare = {
                showTrackSheet = false
                val encoded = PlaylistShareCodec.encodeTrack(track) { it.sourceUrl }
                actions.shareText(PlaylistShareCodec.formatTrackShareMessage(track, encoded.code))
            },
            onCopyName = {
                showTrackSheet = false
                actions.copyToClipboard(track.title)
            },
            onAddToPlaylist = {
                showTrackSheet = false
                showAddToPlaylistDialog = true
            },
            onDelete = {
                showTrackSheet = false
                actions.deleteTrack(track)
                actions.skipToNext()
            }
        )
    }

    if (showAddToPlaylistDialog && track != null) {
        IosAddToPlaylistDialog(
            track = track,
            playlists = state.playlists,
            onDismiss = { showAddToPlaylistDialog = false },
            onCreateAndAdd = { name ->
                actions.createPlaylist(name, listOf(track.id))
                showAddToPlaylistDialog = false
            },
            onAddToExisting = { plName ->
                actions.addTrackToPlaylist(track, plName)
                showAddToPlaylistDialog = false
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IosTrackActionBottomSheet(
    track: Track,
    isForeground: Boolean,
    onDismiss: () -> Unit,
    onShowInLibrary: (() -> Unit)? = null,
    onShare: () -> Unit,
    onCopyName: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onDelete: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
            ) {
                IosTrackArt(pathOrUrl = track.artworkPath, isForeground = isForeground, size = 44.dp)
                Column(Modifier.weight(1f)) {
                    Text(track.title, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Text(
                        track.artist ?: "Unknown Artist",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
            if (onShowInLibrary != null) {
                SheetActionRow("Show in Library", Icons.Default.Folder, MaterialTheme.colorScheme.primary, onShowInLibrary)
            }
            SheetActionRow("Share Song", Icons.Default.Share, MaterialTheme.colorScheme.onSurface, onShare)
            SheetActionRow("Copy Name", Icons.Default.ContentCopy, MaterialTheme.colorScheme.onSurface, onCopyName)
            SheetActionRow("Add to Playlist", Icons.AutoMirrored.Filled.PlaylistAdd, MaterialTheme.colorScheme.onSurface, onAddToPlaylist)
            SheetActionRow("Delete Track", Icons.Default.Delete, MaterialTheme.colorScheme.error, onDelete)
        }
    }
}

@Composable
private fun SheetActionRow(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(icon, contentDescription = null, tint = tint)
        Text(title, style = MaterialTheme.typography.bodyLarge, color = tint, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun IosAddToPlaylistDialog(
    track: Track,
    playlists: List<com.hyouka.quasarplayer.data.Playlist>,
    onDismiss: () -> Unit,
    onCreateAndAdd: (String) -> Unit,
    onAddToExisting: (String) -> Unit
) {
    var newName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to Playlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("New playlist name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (newName.isNotBlank()) {
                    Button(
                        onClick = { onCreateAndAdd(newName.trim()) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Create '${newName.trim()}'")
                    }
                }
                if (playlists.isNotEmpty()) {
                    HorizontalDivider()
                    playlists.forEach { pl ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onAddToExisting(pl.name) }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(pl.name, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${pl.trackIds.size} songs",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}
