package com.hyouka.quasarplayer.ui.playing

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ManageSearch
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import com.hyouka.quasarplayer.data.DeleteResult
import com.hyouka.quasarplayer.data.LibraryRepository
import com.hyouka.quasarplayer.data.Playlist
import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.playback.PlayerController
import com.hyouka.quasarplayer.ui.common.CompactSheetActionRow
import com.hyouka.quasarplayer.ui.common.HeroTrackArt
import com.hyouka.quasarplayer.ui.common.TrackArt
import com.hyouka.quasarplayer.ui.common.rememberIsAppForeground
import com.hyouka.quasarplayer.ui.common.shareTrackViaSystemSheet
import com.hyouka.quasarplayer.ui.settings.ArtworkAspectMode
import com.hyouka.quasarplayer.ui.settings.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private enum class PeekDirection {
    PREVIOUS, NEXT
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun PlayingScreen(
    playerController: PlayerController,
    libraryRepository: LibraryRepository? = null,
    settingsRepository: SettingsRepository? = null,
    onOpenPlaylist: ((String) -> Unit)? = null,
    onShowTrackInPlaylist: ((playlistName: String, trackId: String) -> Unit)? = null,
    onShowTrackInLibrary: ((trackId: String) -> Unit)? = null,
    applyVerticalSystemBarPadding: Boolean = false
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val state by playerController.state.collectAsState()
    val track = state.currentTrack
    val isForeground = rememberIsAppForeground()
    val artworkAspectMode by (settingsRepository?.artworkAspectModeFlow
        ?: remember { kotlinx.coroutines.flow.flowOf(ArtworkAspectMode.ADAPTIVE) })
        .collectAsState(initial = ArtworkAspectMode.ADAPTIVE)

    var activePeek by remember { mutableStateOf<PeekDirection?>(null) }
    var lastPeekDirection by remember { mutableStateOf(PeekDirection.NEXT) }
    var lastPeekTrack by remember { mutableStateOf<Track?>(null) }
    var peekDragUpPx by remember { mutableFloatStateOf(0f) }
    var peekArmed by remember { mutableStateOf(false) }

    // Hold action sheet & dialogs for currently playing track (matches Library song menu)
    var showCurrentTrackSheet by remember { mutableStateOf(false) }
    var currentTrackInActivePlaylist by remember { mutableStateOf(false) }
    var cachedPlaylists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var cachedTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var trackForFindInPlaylists by remember { mutableStateOf<Track?>(null) }
    var trackToRename by remember { mutableStateOf<Track?>(null) }
    var trackForAddToPlaylist by remember { mutableStateOf<Track?>(null) }
    var trackToDelete by remember { mutableStateOf<Track?>(null) }
    var pendingDeleteConsentTrack by remember { mutableStateOf<Track?>(null) }

    val deleteConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val pending = pendingDeleteConsentTrack
        pendingDeleteConsentTrack = null
        if (result.resultCode == Activity.RESULT_OK && pending != null && libraryRepository != null) {
            scope.launch(Dispatchers.IO) {
                libraryRepository.finalizeTracksDeletion(listOf(pending))
                withContext(Dispatchers.Main) {
                    if (playerController.state.value.currentTrack?.id == pending.id) {
                        playerController.skipToNext()
                    }
                    Toast.makeText(context, "Deleted '${pending.title}'", Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            Toast.makeText(context, "Deletion cancelled", Toast.LENGTH_SHORT).show()
        }
    }

    val openCurrentTrackSheet: () -> Unit = {
        val current = track
        if (current != null) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            val activePlName = state.activePlaylistName
            if (libraryRepository != null) {
                scope.launch(Dispatchers.IO) {
                    val loadedPlaylists = libraryRepository.listPlaylists()
                    val loadedTracks = libraryRepository.loadCachedIndex()
                    val inPlaylist = !activePlName.isNullOrBlank() && loadedPlaylists
                        .firstOrNull { it.name.equals(activePlName, ignoreCase = true) }
                        ?.trackIds
                        ?.contains(current.id) == true
                    withContext(Dispatchers.Main) {
                        cachedPlaylists = loadedPlaylists
                        cachedTracks = loadedTracks
                        currentTrackInActivePlaylist = inPlaylist
                        showCurrentTrackSheet = true
                    }
                }
            } else {
                currentTrackInActivePlaylist = false
                showCurrentTrackSheet = true
            }
        }
    }

    val glowPrimary = MaterialTheme.colorScheme.primary
    val isDarkSurface = MaterialTheme.colorScheme.background.luminance() < 0.5f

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
                if (!state.activePlaylistName.isNullOrBlank()) {
                    val activeName = state.activePlaylistName!!
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "($activeName)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = onOpenPlaylist != null) {
                                onOpenPlaylist?.invoke(activeName)
                            }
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
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .combinedClickable(
                            onClick = {},
                            onLongClick = { openCurrentTrackSheet() }
                        )
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                        .basicMarquee()
                )
                Spacer(modifier = Modifier.height(4.dp))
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
                var sliderPosition by remember { mutableFloatStateOf(0f) }
                var isUserSeeking by remember { mutableStateOf(false) }

                var currentPosMs by remember(state.currentTrack) { mutableLongStateOf(playerController.getCurrentPosition()) }
                val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

                LaunchedEffect(lifecycleOwner, state.isPlaying, state.currentTrack) {
                    if (state.isPlaying) {
                        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                            while (isActive) {
                                currentPosMs = playerController.getCurrentPosition()
                                delay(500L)
                            }
                        }
                    } else {
                        currentPosMs = playerController.getCurrentPosition()
                    }
                }

                val currentPos = currentPosMs.toFloat()
                val totalDuration = state.durationMs.coerceAtLeast(1L).toFloat()
                val displayPos = if (isUserSeeking) sliderPosition else currentPos

                Slider(
                    value = displayPos.coerceIn(0f, totalDuration),
                    onValueChange = { pos ->
                        isUserSeeking = true
                        sliderPosition = pos
                    },
                    onValueChangeFinished = {
                        playerController.seekTo(sliderPosition.toLong())
                        isUserSeeking = false
                    },
                    valueRange = 0f..totalDuration,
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
                        text = formatMs(state.durationMs),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(if (isShortLandscape) 8.dp else 16.dp))

                // Transport Controls Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Shuffle Button
                    IconButton(onClick = { playerController.toggleShuffle() }) {
                        Icon(
                            imageVector = Icons.Default.Shuffle,
                            contentDescription = "Shuffle",
                            tint = if (state.shuffleModeEnabled) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // Skip Previous
                    HoldAndSwipeTransportButton(
                        icon = Icons.Default.SkipPrevious,
                        contentDescription = "Previous",
                        hasTrack = state.previousTrack != null,
                        onTap = { playerController.skipToPrevious() },
                        onHoldStart = {
                            lastPeekDirection = PeekDirection.PREVIOUS
                            lastPeekTrack = state.previousTrack
                            activePeek = PeekDirection.PREVIOUS
                            peekDragUpPx = 0f
                            peekArmed = false
                        },
                        onSwipeProgress = { dragUpPx, armed ->
                            peekDragUpPx = dragUpPx
                            peekArmed = armed
                        },
                        onHoldEnd = { triggeredPlay ->
                            activePeek = null
                            peekDragUpPx = 0f
                            peekArmed = false
                            if (triggeredPlay) {
                                playerController.skipToPreviousDirect()
                            }
                        }
                    )

                    // Play / Pause FAB
                    FloatingActionButton(
                        onClick = { playerController.togglePlayPause() },
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    ) {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (state.isPlaying) "Pause" else "Play",
                            modifier = Modifier.size(36.dp)
                        )
                    }

                    // Skip Next
                    HoldAndSwipeTransportButton(
                        icon = Icons.Default.SkipNext,
                        contentDescription = "Next",
                        hasTrack = state.nextTrack != null,
                        onTap = { playerController.skipToNext() },
                        onHoldStart = {
                            lastPeekDirection = PeekDirection.NEXT
                            lastPeekTrack = state.nextTrack
                            activePeek = PeekDirection.NEXT
                            peekDragUpPx = 0f
                            peekArmed = false
                        },
                        onSwipeProgress = { dragUpPx, armed ->
                            peekDragUpPx = dragUpPx
                            peekArmed = armed
                        },
                        onHoldEnd = { triggeredPlay ->
                            activePeek = null
                            peekDragUpPx = 0f
                            peekArmed = false
                            if (triggeredPlay) {
                                playerController.skipToNext()
                            }
                        }
                    )

                    // Repeat Button
                    IconButton(onClick = { playerController.toggleRepeatMode() }) {
                        val (icon, tint) = when (state.repeatMode) {
                            Player.REPEAT_MODE_ONE -> Pair(Icons.Default.RepeatOne, MaterialTheme.colorScheme.primary)
                            Player.REPEAT_MODE_ALL -> Pair(Icons.Default.Repeat, MaterialTheme.colorScheme.primary)
                            else -> Pair(Icons.Default.Repeat, MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(
                            imageVector = icon,
                            contentDescription = "Repeat",
                            tint = tint
                        )
                    }
                }
            }
        }

        val systemBarInsetsModifier = if (applyVerticalSystemBarPadding) {
            Modifier.windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Vertical + WindowInsetsSides.End))
        } else {
            Modifier
        }

        if (isShortLandscape) {
            // Landscape Phone / Short Wide Window: Art on left, controls on right
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .then(systemBarInsetsModifier)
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
                    val slotW = if (artworkAspectMode == ArtworkAspectMode.ADAPTIVE) {
                        (maxWidth - 4.dp).coerceIn(140.dp, 340.dp)
                    } else {
                        minOf(maxWidth - 4.dp, slotH).coerceIn(140.dp, 280.dp)
                    }
                    HeroTrackArt(
                        track = track,
                        aspectMode = artworkAspectMode,
                        isForeground = isForeground,
                        maxWidth = slotW,
                        maxHeight = slotH,
                        cornerRadius = 16.dp,
                        iconSize = 72.dp,
                        onLongClick = { openCurrentTrackSheet() }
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
            // Portrait Phone & Tablet Right Pane: Vertical layout with height-safe artwork
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(systemBarInsetsModifier)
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
                    val slotW = if (artworkAspectMode == ArtworkAspectMode.ADAPTIVE) {
                        (maxWidth * 0.94f).coerceIn(160.dp, 460.dp)
                    } else {
                        minOf(maxWidth * 0.85f, slotH).coerceIn(160.dp, 340.dp)
                    }
                    HeroTrackArt(
                        track = track,
                        aspectMode = artworkAspectMode,
                        isForeground = isForeground,
                        maxWidth = slotW,
                        maxHeight = slotH,
                        cornerRadius = 16.dp,
                        iconSize = 96.dp,
                        onLongClick = { openCurrentTrackSheet() }
                    )
                }

                trackInfoContent()
                Spacer(modifier = Modifier.height(12.dp))
                seekAndTransportContent()
            }
        }

        // Floating Track Peek Popup (anchored cleanly above the transport controls)
        val density = LocalDensity.current
        val targetLiftDp = with(density) { (peekDragUpPx * 0.28f).toDp() }.coerceIn(0.dp, 18.dp)
        val animatedLiftDp by animateDpAsState(targetValue = targetLiftDp, label = "peekLift")

        AnimatedVisibility(
            visible = activePeek != null,
            enter = fadeIn() + slideInVertically(initialOffsetY = { it / 3 }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { it / 3 }),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(start = 16.dp, end = 16.dp, bottom = 106.dp)
                .offset(y = -animatedLiftDp)
        ) {
            val direction = activePeek ?: lastPeekDirection
            val peekTrack = if (activePeek != null) {
                if (direction == PeekDirection.NEXT) state.nextTrack else state.previousTrack
            } else {
                lastPeekTrack
            }
            TrackPeekPopupCard(
                direction = direction,
                track = peekTrack,
                isArmed = peekArmed
            )
        }
    }

    // Hold Action Sheet for Currently Playing Track (Thumbnail / Title) — matches Library song menu
    if (showCurrentTrackSheet && track != null) {
        val activePlaylistName = state.activePlaylistName
        val showInPlaylist = currentTrackInActivePlaylist && !activePlaylistName.isNullOrBlank()

        ModalBottomSheet(
            onDismissRequest = { showCurrentTrackSheet = false },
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
                        track = track,
                        modifier = Modifier.size(44.dp),
                        iconSize = 20.dp
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            modifier = Modifier.basicMarquee()
                        )
                        Text(
                            text = track.artist ?: "Unknown Artist",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))

                // Show in Playlist (if in active playlist) or Show in Library
                if (showInPlaylist) {
                    val targetPlName = activePlaylistName!!
                    CompactSheetActionRow(
                        title = "Show in Playlist",
                        subtitle = "Locate in '$targetPlName'",
                        icon = Icons.AutoMirrored.Filled.QueueMusic,
                        tint = MaterialTheme.colorScheme.primary,
                        onClick = {
                            showCurrentTrackSheet = false
                            onShowTrackInPlaylist?.invoke(targetPlName, track.id)
                        }
                    )
                } else {
                    CompactSheetActionRow(
                        title = "Show in Library",
                        subtitle = "Locate in your tracks list",
                        icon = Icons.Default.Folder,
                        tint = MaterialTheme.colorScheme.primary,
                        onClick = {
                            showCurrentTrackSheet = false
                            onShowTrackInLibrary?.invoke(track.id)
                        }
                    )
                }

                // Share Song (opens Android's native Share Sheet directly)
                if (libraryRepository != null) {
                    CompactSheetActionRow(
                        title = "Share Song",
                        icon = Icons.Default.Share,
                        onClick = {
                            showCurrentTrackSheet = false
                            scope.launch {
                                shareTrackViaSystemSheet(context, track, libraryRepository)
                            }
                        }
                    )
                }

                // Copy Name
                CompactSheetActionRow(
                    title = "Copy Name",
                    icon = Icons.Default.ContentCopy,
                    onClick = {
                        showCurrentTrackSheet = false
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("Track Name", track.title))
                        Toast.makeText(context, "Copied '${track.title}'", Toast.LENGTH_SHORT).show()
                    }
                )

                if (libraryRepository != null) {
                    // Find in Playlists
                    CompactSheetActionRow(
                        title = "Find in Playlists",
                        icon = Icons.AutoMirrored.Filled.ManageSearch,
                        onClick = {
                            showCurrentTrackSheet = false
                            trackForFindInPlaylists = track
                        }
                    )

                    // Rename Track
                    CompactSheetActionRow(
                        title = "Rename Track",
                        icon = Icons.Default.Edit,
                        onClick = {
                            showCurrentTrackSheet = false
                            trackToRename = track
                        }
                    )

                    // Add to Playlist
                    CompactSheetActionRow(
                        title = "Add to Playlist",
                        icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                        onClick = {
                            showCurrentTrackSheet = false
                            trackForAddToPlaylist = track
                        }
                    )

                    // Delete Track
                    CompactSheetActionRow(
                        title = "Delete Track",
                        icon = Icons.Default.Delete,
                        tint = MaterialTheme.colorScheme.error,
                        titleColor = MaterialTheme.colorScheme.error,
                        onClick = {
                            showCurrentTrackSheet = false
                            trackToDelete = track
                        }
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }

    // Find in Playlists Dialog (Playing Tab)
    trackForFindInPlaylists?.let { targetTrack ->
        val matchingEntries = remember(cachedPlaylists, cachedTracks, targetTrack.id) {
            cachedPlaylists.mapNotNull { pl ->
                val resolvedIds = pl.trackIds.distinct().filter { id ->
                    cachedTracks.isEmpty() || cachedTracks.any { it.id == id }
                }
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
                                supportingContent = { Text("Track #$position of $total") },
                                leadingContent = {
                                    Icon(
                                        Icons.AutoMirrored.Filled.QueueMusic,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                },
                                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                                modifier = Modifier.clickable {
                                    trackForFindInPlaylists = null
                                    onShowTrackInPlaylist?.invoke(playlist.name, targetTrack.id)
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
                            val t = targetTrack
                            trackForFindInPlaylists = null
                            trackForAddToPlaylist = t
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

    // Rename Track Dialog (Playing Tab)
    trackToRename?.let { targetTrack ->
        var newTitle by remember(targetTrack.id) { mutableStateOf(targetTrack.title) }
        AlertDialog(
            onDismissRequest = { trackToRename = null },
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
                        val trimmed = newTitle.trim()
                        if (trimmed.isNotEmpty() && libraryRepository != null) {
                            trackToRename = null
                            scope.launch(Dispatchers.IO) {
                                val updated = libraryRepository.loadCachedIndex().map {
                                    if (it.id == targetTrack.id) it.copy(title = trimmed) else it
                                }
                                libraryRepository.saveIndex(updated)
                                withContext(Dispatchers.Main) {
                                    playerController.updateTrackTitle(targetTrack.id, trimmed)
                                    Toast.makeText(context, "Renamed to '$trimmed'", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { trackToRename = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Add to Playlist Dialog (Playing Tab)
    trackForAddToPlaylist?.let { targetTrack ->
        AlertDialog(
            onDismissRequest = { trackForAddToPlaylist = null },
            title = { Text("Select Playlist") },
            text = {
                if (cachedPlaylists.isEmpty()) {
                    Text("No playlists created yet. Create one first.")
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        cachedPlaylists.forEach { playlist ->
                            TextButton(
                                onClick = {
                                    trackForAddToPlaylist = null
                                    if (playlist.trackIds.contains(targetTrack.id)) {
                                        Toast.makeText(context, "Track already in ${playlist.name}", Toast.LENGTH_SHORT).show()
                                    } else if (libraryRepository != null) {
                                        scope.launch(Dispatchers.IO) {
                                            val added = libraryRepository.addTrackToPlaylist(playlist, targetTrack.id)
                                            val refreshed = libraryRepository.listPlaylists()
                                            withContext(Dispatchers.Main) {
                                                cachedPlaylists = refreshed
                                                Toast.makeText(
                                                    context,
                                                    if (added) "Added to ${playlist.name}" else "Track already in ${playlist.name}",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }
                                    }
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
                TextButton(onClick = { trackForAddToPlaylist = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Delete Track Confirmation Dialog (Playing Tab)
    trackToDelete?.let { targetTrack ->
        AlertDialog(
            onDismissRequest = { trackToDelete = null },
            title = { Text("Delete Track?") },
            text = { Text("Are you sure you want to permanently delete '${targetTrack.title}' from storage?") },
            confirmButton = {
                Button(
                    onClick = {
                        val target = targetTrack
                        trackToDelete = null
                        if (libraryRepository != null) {
                            scope.launch(Dispatchers.IO) {
                                val result = libraryRepository.deleteTracks(listOf(target))
                                withContext(Dispatchers.Main) {
                                    when (result) {
                                        is DeleteResult.Success -> {
                                            if (playerController.state.value.currentTrack?.id == target.id) {
                                                playerController.skipToNext()
                                            }
                                            Toast.makeText(context, "Deleted '${target.title}'", Toast.LENGTH_SHORT).show()
                                        }
                                        is DeleteResult.RequiresConsent -> {
                                            pendingDeleteConsentTrack = target
                                            deleteConsentLauncher.launch(
                                                IntentSenderRequest.Builder(result.intentSender).build()
                                            )
                                        }
                                        is DeleteResult.Failed -> {
                                            Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            }
                        }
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
}

@Composable
private fun HoldAndSwipeTransportButton(
    icon: ImageVector,
    contentDescription: String,
    hasTrack: Boolean,
    onTap: () -> Unit,
    onHoldStart: () -> Unit,
    onSwipeProgress: (dragUpPx: Float, armed: Boolean) -> Unit,
    onHoldEnd: (triggeredPlay: Boolean) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val swipeUpThresholdPx = remember(density) { with(density) { 48.dp.toPx() } }

    val currentHasTrack by rememberUpdatedState(hasTrack)
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnHoldStart by rememberUpdatedState(onHoldStart)
    val currentOnSwipeProgress by rememberUpdatedState(onSwipeProgress)
    val currentOnHoldEnd by rememberUpdatedState(onHoldEnd)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pressPos = down.position
                    var releasedEarly = false

                    withTimeoutOrNull(300L) {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null || !change.pressed) {
                                releasedEarly = true
                                break
                            }
                        }
                    }

                    if (releasedEarly) {
                        currentOnTap()
                        return@awaitEachGesture
                    }

                    // Held past threshold: show preview popup & track upward swipe
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    currentOnHoldStart()

                    var isArmed = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null || !change.pressed) {
                            break
                        }
                        change.consume()
                        val dragUpPx = (pressPos.y - change.position.y).coerceAtLeast(0f)
                        val nowArmed = currentHasTrack && dragUpPx >= swipeUpThresholdPx
                        if (nowArmed != isArmed) {
                            isArmed = nowArmed
                            if (nowArmed) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        }
                        currentOnSwipeProgress(dragUpPx, isArmed)
                    }

                    currentOnHoldEnd(isArmed)
                }
            }
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(36.dp)
        )
    }
}

@Composable
private fun TrackPeekPopupCard(
    direction: PeekDirection,
    track: Track?,
    isArmed: Boolean
) {
    val containerColor by animateColorAsState(
        targetValue = if (isArmed) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        label = "peekColor"
    )
    val cardScale by animateFloatAsState(
        targetValue = if (isArmed) 1.03f else 1f,
        label = "peekScale"
    )

    ElevatedCard(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.elevatedCardColors(containerColor = containerColor),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .scale(cardScale)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (direction == PeekDirection.NEXT) "UP NEXT" else "PREVIOUS",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                if (track != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (isArmed) Icons.Default.PlayArrow else Icons.Default.KeyboardArrowUp,
                            contentDescription = null,
                            tint = if (isArmed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                        Text(
                            text = if (isArmed) "Release to play" else "Swipe up to play",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (isArmed) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isArmed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (track != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    TrackArt(
                        track = track,
                        modifier = Modifier.size(52.dp),
                        iconSize = 24.dp
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            modifier = Modifier.basicMarquee()
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        val durText = if (track.durationMs > 0L) " • ${formatMs(track.durationMs)}" else ""
                        Text(
                            text = "${track.artist ?: "Unknown Artist"}$durText",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            modifier = Modifier.basicMarquee()
                        )
                    }
                }
            } else {
                Text(
                    text = if (direction == PeekDirection.NEXT) "End of queue" else "Start of queue",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
        }
    }
}

private fun formatMs(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(minutes, seconds)
}
