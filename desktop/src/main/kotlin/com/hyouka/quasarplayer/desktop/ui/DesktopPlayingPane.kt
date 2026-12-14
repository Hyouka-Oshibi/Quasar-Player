package com.hyouka.quasarplayer.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.desktop.DesktopAudioPlayer
import com.hyouka.quasarplayer.desktop.DesktopRepeatMode
import com.hyouka.quasarplayer.desktop.DesktopSettingsData
import com.hyouka.quasarplayer.ui.artwork.ArtworkAspectHelper
import com.hyouka.quasarplayer.ui.settings.ArtworkAspectMode
import kotlinx.coroutines.delay

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DesktopPlayingPane(
    audioPlayer: DesktopAudioPlayer,
    settingsData: DesktopSettingsData,
    onJumpToPlaylist: (String) -> Unit,
    onShowInLibrary: (Track) -> Unit,
    onShowInPlaylist: (Track, String) -> Unit,
    onShareTrack: (Track) -> Unit,
    onCopyTrackName: (Track) -> Unit,
    onFindInPlaylists: (Track) -> Unit,
    onRenameTrack: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onDeleteTrack: (Track) -> Unit,
    onInstallToolsClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by audioPlayer.state.collectAsState()
    val track = state.currentTrack
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val isForeground = LocalDesktopForeground.current
    val artworkAspectMode = remember(settingsData.artworkAspectMode) {
        ArtworkAspectMode.fromString(settingsData.artworkAspectMode)
    }
    val trimHeroLetterbox = artworkAspectMode == ArtworkAspectMode.ADAPTIVE

    var isSeeking by remember { mutableStateOf(false) }
    var seekFraction by remember { mutableStateOf(0f) }
    var showTrackMenu by remember { mutableStateOf(false) }
    var preMuteVolume by remember { mutableStateOf(0.85f) }

    // Freeze artwork rendering targets while window is backgrounded/minimized so zero decode/crop/animation runs
    var activeArtworkPath by remember { mutableStateOf(track?.artworkPath) }
    LaunchedEffect(track?.artworkPath, isForeground) {
        if (isForeground) {
            activeArtworkPath = track?.artworkPath
        }
    }

    // Foreground-only hero artwork decode + letterbox trimming
    var heroBitmap by remember(activeArtworkPath, trimHeroLetterbox) {
        mutableStateOf(
            activeArtworkPath?.let { DesktopImageCache.get(it, 512, trimLetterbox = trimHeroLetterbox) }
        )
    }
    LaunchedEffect(activeArtworkPath, trimHeroLetterbox, isForeground) {
        if (!isForeground) return@LaunchedEffect
        val path = activeArtworkPath
        if (path.isNullOrBlank()) {
            heroBitmap = null
        } else if (heroBitmap == null) {
            heroBitmap = DesktopImageCache.load(path, 512, trimLetterbox = trimHeroLetterbox)
        }
    }

    val targetAspectRatio = remember(heroBitmap, artworkAspectMode, activeArtworkPath) {
        val bmp = heroBitmap
        if (bmp == null || activeArtworkPath.isNullOrBlank()) 1f
        else ArtworkAspectHelper.computeDisplayAspectRatio(bmp.width, bmp.height, artworkAspectMode)
    }
    val animatedAspectRatio by animateFloatAsState(
        targetValue = targetAspectRatio,
        animationSpec = tween(durationMillis = 300)
    )

    // Dynamic ambient glow derived from the currently playing track's artwork (foreground only)
    val fallbackAccent = MaterialTheme.colorScheme.primary
    var extractedAccent by remember(activeArtworkPath) {
        mutableStateOf(DesktopArtworkGlowCache.get(activeArtworkPath))
    }
    LaunchedEffect(activeArtworkPath, isForeground) {
        if (!isForeground) return@LaunchedEffect
        val path = activeArtworkPath
        if (!path.isNullOrBlank()) {
            extractedAccent = DesktopArtworkGlowCache.extractAccent(path)
        } else {
            extractedAccent = null
        }
    }
    val glowColor by animateColorAsState(
        targetValue = extractedAccent ?: fallbackAccent,
        animationSpec = tween(durationMillis = 650)
    )

    val duration = state.durationMs.coerceAtLeast(track?.durationMs ?: 0L)
    val liveFraction = if (duration > 0L) {
        (state.currentPositionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val displayedFraction = if (isSeeking) seekFraction else liveFraction
    val displayedPositionMs = if (isSeeking) (seekFraction * duration).toLong() else state.currentPositionMs

    // Sleep timer countdown ticker (paused while minimized/backgrounded)
    var sleepRemainingMin by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(settingsData.sleepModeEnabled, settingsData.sleepModeEndTimestamp, isForeground) {
        if (!isForeground) return@LaunchedEffect
        while (settingsData.sleepModeEnabled && settingsData.sleepModeEndTimestamp > 0L) {
            val leftMs = settingsData.sleepModeEndTimestamp - System.currentTimeMillis()
            sleepRemainingMin = if (leftMs > 0L) (leftMs / 60000L) + 1L else 0L
            delay(5000L)
        }
        sleepRemainingMin = null
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    // Subtle atmospheric radial spotlight centered behind the album cover
                    val center = Offset(size.width * 0.5f, size.height * 0.40f)
                    val radius = maxOf(size.width, size.height) * 0.68f
                    val peakAlpha = when {
                        track == null -> if (isDark) 0.10f else 0.06f
                        state.isPlaying -> if (isDark) 0.24f else 0.14f
                        else -> if (isDark) 0.16f else 0.09f
                    }
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                glowColor.copy(alpha = peakAlpha),
                                glowColor.copy(alpha = peakAlpha * 0.35f),
                                Color.Transparent
                            ),
                            center = center,
                            radius = radius
                        )
                    )
                }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Top bar: compact centered Now Playing + Playlist pill, with menu anchored on the right
                Box(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp)
                ) {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (state.isPlaying) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                    )
                            )
                            Text(
                                text = if (state.isPlaying) "NOW PLAYING" else "PAUSED",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        val plName = state.activePlaylistName
                        if (!plName.isNullOrBlank()) {
                            Spacer(Modifier.height(4.dp))
                            FilledTonalButton(
                                onClick = { onJumpToPlaylist(plName) },
                                shape = QuasarShapes.Control,
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                                ),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 0.dp),
                                modifier = Modifier
                                    .height(46.dp)
                                    .widthIn(min = 140.dp, max = 300.dp)
                                    .handCursor()
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.PlaylistPlay,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = plName,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.align(Alignment.CenterEnd),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val sleepMin = sleepRemainingMin
                        if (sleepMin != null) {
                            val sleepText = when {
                                sleepMin == 0L -> "Pausing"
                                sleepMin >= 60L && sleepMin % 60L == 0L -> "${sleepMin / 60L}h"
                                sleepMin >= 60L -> "${sleepMin / 60L}h ${sleepMin % 60L}m"
                                else -> "${sleepMin}m"
                            }
                            AssistChip(
                                onClick = {},
                                shape = QuasarShapes.Control,
                                label = {
                                    Text(sleepText, style = MaterialTheme.typography.labelSmall)
                                },
                                leadingIcon = {
                                    Icon(Icons.Default.Bedtime, contentDescription = null, modifier = Modifier.size(14.dp))
                                }
                            )
                        }

                        if (track != null) {
                            Box {
                                IconButton(
                                    onClick = { showTrackMenu = true },
                                    modifier = Modifier.handCursor()
                                ) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "Track Options")
                                }
                                PlayingTrackDropdownMenu(
                                    expanded = showTrackMenu,
                                    onDismiss = { showTrackMenu = false },
                                    track = track,
                                    activePlaylistName = state.activePlaylistName,
                                    onShowInPlaylist = onShowInPlaylist,
                                    onShowInLibrary = onShowInLibrary,
                                    onShareTrack = onShareTrack,
                                    onCopyTrackName = onCopyTrackName,
                                    onFindInPlaylists = onFindInPlaylists,
                                    onRenameTrack = onRenameTrack,
                                    onAddToPlaylist = onAddToPlaylist,
                                    onDeleteTrack = onDeleteTrack
                                )
                            }
                        }
                    }
                }

                // Error banner (e.g., if ffmpeg not installed yet)
                val err = state.lastError
                if (!err.isNullOrBlank()) {
                    Surface(
                        shape = QuasarShapes.Control,
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            if (err.contains("ffmpeg", ignoreCase = true)) {
                                TextButton(onClick = onInstallToolsClick, modifier = Modifier.handCursor()) {
                                    Text("Install ffmpeg", color = MaterialTheme.colorScheme.onErrorContainer)
                                }
                            }
                            IconButton(
                                onClick = { audioPlayer.clearError() },
                                modifier = Modifier.size(28.dp).handCursor()
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Dismiss",
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                }

                // Centerpiece: Crossfading Adaptive Album Art + Track Title & Artist
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    val maxArtHeight = (maxHeight - 104.dp).coerceIn(160.dp, 420.dp)
                    val maxArtWidth = if (artworkAspectMode == ArtworkAspectMode.ADAPTIVE) {
                        (maxWidth - 20.dp).coerceIn(160.dp, 540.dp)
                    } else {
                        minOf(maxWidth - 20.dp, maxArtHeight).coerceIn(160.dp, 420.dp)
                    }
                    val (fittedW, fittedH) = ArtworkAspectHelper.fitBoxSize(
                        maxWidth = maxArtWidth.value,
                        maxHeight = maxArtHeight.value,
                        aspectRatio = animatedAspectRatio
                    )
                    val artW = fittedW.dp
                    val artH = fittedH.dp

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val artBorderColor = if (isDark) Color.White.copy(alpha = 0.11f)
                        else MaterialTheme.colorScheme.outlineVariant

                        // Fixed-height bounding slot keeps Title/Artist/Controls completely stationary across aspect changes
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(maxArtHeight),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(width = artW, height = artH)
                                    .shadow(
                                        elevation = 22.dp,
                                        shape = QuasarShapes.Container,
                                        ambientColor = glowColor.copy(alpha = 0.55f),
                                        spotColor = glowColor.copy(alpha = 0.45f)
                                    )
                                    .clip(QuasarShapes.Container)
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .border(1.dp, artBorderColor, QuasarShapes.Container)
                                    .then(if (track != null) Modifier.handCursor() else Modifier)
                                    .onRightClick { if (track != null) showTrackMenu = true }
                                    .combinedClickable(
                                        onClick = { if (track != null) onShowInLibrary(track) },
                                        onLongClick = { if (track != null) showTrackMenu = true }
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Crossfade(
                                    targetState = activeArtworkPath to heroBitmap,
                                    animationSpec = tween(durationMillis = 320)
                                ) { (_, bmp) ->
                                    if (bmp != null) {
                                        Image(
                                            bitmap = bmp,
                                            contentDescription = track?.title,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier.fillMaxSize(),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.MusicNote,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                                modifier = Modifier.size((minOf(artW.value, artH.value) * 0.42f).dp.coerceIn(28.dp, 68.dp))
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(Modifier.height(22.dp))

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(QuasarShapes.Control)
                                .then(if (track != null) Modifier.handCursor() else Modifier)
                                .onRightClick { if (track != null) showTrackMenu = true }
                                .combinedClickable(
                                    onClick = { if (track != null) onShowInLibrary(track) },
                                    onLongClick = { if (track != null) showTrackMenu = true }
                                )
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = track?.title ?: "Nothing Playing",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = track?.artist ?: "Pick a song from Library or Search",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                // Bottom deck: Scrubber + Transport Controls + Volume Slider
                Surface(
                    shape = QuasarShapes.Container,
                    color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = if (isDark) 0.72f else 0.90f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Slider(
                            value = displayedFraction,
                            onValueChange = {
                                if (track != null) {
                                    isSeeking = true
                                    seekFraction = it
                                }
                            },
                            onValueChangeFinished = {
                                if (track != null && duration > 0L) {
                                    audioPlayer.seekTo((seekFraction * duration).toLong())
                                }
                                isSeeking = false
                            },
                            enabled = track != null && duration > 0L,
                            modifier = Modifier.fillMaxWidth().then(if (track != null) Modifier.handCursor() else Modifier)
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                formatDurationMs(displayedPositionMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                formatDurationMs(duration),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Spacer(Modifier.height(8.dp))

                        // Main transport row with Hold-to-Peek + Swipe-up-to-play on Previous & Next
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = { audioPlayer.toggleShuffle() },
                                modifier = Modifier.handCursor()
                            ) {
                                Icon(
                                    Icons.Default.Shuffle,
                                    contentDescription = "Shuffle",
                                    tint = if (state.shuffleModeEnabled) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            HoldPeekSkipButton(
                                icon = Icons.Default.SkipPrevious,
                                contentDescription = "Previous",
                                peekLabel = "Previous",
                                peekTrack = state.previousTrack,
                                enabled = track != null,
                                onTap = { audioPlayer.skipToPrevious() },
                                onSwipeUpPlay = { audioPlayer.skipToPreviousDirect() }
                            )

                            FilledIconButton(
                                onClick = { audioPlayer.togglePlayPause() },
                                enabled = track != null,
                                modifier = Modifier
                                    .size(62.dp)
                                    .shadow(
                                        elevation = if (track != null) 10.dp else 0.dp,
                                        shape = QuasarShapes.Container,
                                        ambientColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                                        spotColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                                    )
                                    .then(if (track != null) Modifier.handCursor() else Modifier),
                                shape = QuasarShapes.Container
                            ) {
                                Icon(
                                    imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = if (state.isPlaying) "Pause" else "Play",
                                    modifier = Modifier.size(30.dp)
                                )
                            }

                            HoldPeekSkipButton(
                                icon = Icons.Default.SkipNext,
                                contentDescription = "Next",
                                peekLabel = "Up Next",
                                peekTrack = state.nextTrack,
                                enabled = track != null,
                                onTap = { audioPlayer.skipToNext() },
                                onSwipeUpPlay = { audioPlayer.skipToNext() }
                            )

                            IconButton(
                                onClick = { audioPlayer.cycleRepeatMode() },
                                modifier = Modifier.handCursor()
                            ) {
                                val (icon, tint) = when (state.repeatMode) {
                                    DesktopRepeatMode.ONE -> Icons.Default.RepeatOne to MaterialTheme.colorScheme.primary
                                    DesktopRepeatMode.ALL -> Icons.Default.Repeat to MaterialTheme.colorScheme.primary
                                    else -> Icons.Default.Repeat to MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Icon(icon, contentDescription = "Repeat", tint = tint)
                            }
                        }

                        Spacer(Modifier.height(8.dp))

                        // Desktop Volume Control
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            IconButton(
                                onClick = {
                                    if (state.volume > 0f) {
                                        preMuteVolume = state.volume
                                        audioPlayer.setVolume(0f)
                                    } else {
                                        audioPlayer.setVolume(preMuteVolume.coerceAtLeast(0.2f))
                                    }
                                },
                                modifier = Modifier.size(34.dp).handCursor()
                            ) {
                                Icon(
                                    imageVector = if (state.volume <= 0.001f) Icons.AutoMirrored.Filled.VolumeOff
                                    else Icons.AutoMirrored.Filled.VolumeUp,
                                    contentDescription = "Mute/Unmute",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            Slider(
                                value = state.volume,
                                onValueChange = { audioPlayer.setVolume(it) },
                                modifier = Modifier.weight(1f).handCursor()
                            )

                            Text(
                                "${(state.volume * 100).toInt()}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(34.dp),
                                textAlign = TextAlign.End
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HoldPeekSkipButton(
    icon: ImageVector,
    contentDescription: String,
    peekLabel: String,
    peekTrack: Track?,
    enabled: Boolean,
    onTap: () -> Unit,
    onSwipeUpPlay: () -> Unit
) {
    val buttonInteraction = remember { MutableInteractionSource() }
    val popupInteraction = remember { MutableInteractionSource() }
    val isButtonHovered by buttonInteraction.collectIsHoveredAsState()
    val isPopupHovered by popupInteraction.collectIsHoveredAsState()
    var showPeek by remember { mutableStateOf(false) }

    val density = LocalDensity.current
    val popupOffsetY = remember(density) { with(density) { -42.dp.roundToPx() } }

    // Smooth hover-intent open (130ms) + safe-triangle grace period on leave (220ms)
    LaunchedEffect(isButtonHovered, isPopupHovered, enabled) {
        if (!enabled) {
            showPeek = false
        } else if (isButtonHovered || isPopupHovered) {
            if (!showPeek) delay(130L)
            showPeek = true
        } else {
            delay(220L)
            showPeek = false
        }
    }

    val bgColor by animateColorAsState(
        targetValue = when {
            showPeek -> MaterialTheme.colorScheme.secondaryContainer
            isButtonHovered && enabled -> MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f)
            else -> Color.Transparent
        },
        animationSpec = tween(150)
    )

    Box(contentAlignment = Alignment.Center) {
        if (showPeek && enabled) {
            Popup(
                alignment = Alignment.BottomCenter,
                offset = IntOffset(0, popupOffsetY),
                properties = PopupProperties(focusable = false)
            ) {
                AnimatedVisibility(
                    visible = showPeek,
                    enter = fadeIn(tween(140)) + scaleIn(tween(140), transformOrigin = TransformOrigin(0.5f, 1f)),
                    exit = fadeOut(tween(120)) + scaleOut(tween(120), transformOrigin = TransformOrigin(0.5f, 1f))
                ) {
                    val cardBg = if (isPopupHovered && peekTrack != null) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    }
                    val cardBorder = if (isPopupHovered && peekTrack != null) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    }

                    // Column includes the card + a 14.dp transparent safe-triangle hover bridge down to the button
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.hoverable(popupInteraction)
                    ) {
                        Surface(
                            shape = QuasarShapes.Control,
                            tonalElevation = 8.dp,
                            shadowElevation = 12.dp,
                            border = BorderStroke(1.dp, cardBorder),
                            color = cardBg,
                            modifier = Modifier
                                .widthIn(min = 210.dp, max = 270.dp)
                                .clip(QuasarShapes.Control)
                                .then(
                                    if (peekTrack != null) {
                                        Modifier
                                            .handCursor()
                                            .clickable {
                                                onSwipeUpPlay()
                                                showPeek = false
                                            }
                                    } else Modifier
                                )
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (peekTrack != null) {
                                    DesktopTrackArt(
                                        pathOrUrl = peekTrack.artworkPath,
                                        size = 42.dp,
                                        cornerRadius = QuasarShapes.SmallRadius
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (isPopupHovered) "Click to play" else peekLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isPopupHovered) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = peekTrack.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = peekTrack.artist ?: "Unknown Artist",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                } else {
                                    Text(
                                        text = "No $peekLabel track",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        // Safe-triangle hover bridge + pointer caret connecting the popup cleanly down to the button
                        Box(
                            modifier = Modifier
                                .width(210.dp)
                                .height(14.dp),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            Canvas(modifier = Modifier.size(width = 18.dp, height = 9.dp)) {
                                val caret = Path().apply {
                                    moveTo(0f, 0f)
                                    lineTo(size.width, 0f)
                                    lineTo(size.width / 2f, size.height)
                                    close()
                                }
                                drawPath(caret, color = cardBg)
                                drawLine(
                                    color = cardBorder,
                                    start = Offset(0f, 0f),
                                    end = Offset(size.width / 2f, size.height),
                                    strokeWidth = 1.5f
                                )
                                drawLine(
                                    color = cardBorder,
                                    start = Offset(size.width, 0f),
                                    end = Offset(size.width / 2f, size.height),
                                    strokeWidth = 1.5f
                                )
                            }
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(bgColor)
                .hoverable(buttonInteraction)
                .then(
                    if (enabled) {
                        Modifier
                            .handCursor()
                            .clickable { onTap() }
                    } else Modifier
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                modifier = Modifier.size(28.dp)
            )
        }
    }
}

@Composable
private fun PlayingTrackDropdownMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    track: Track,
    activePlaylistName: String?,
    onShowInPlaylist: (Track, String) -> Unit,
    onShowInLibrary: (Track) -> Unit,
    onShareTrack: (Track) -> Unit,
    onCopyTrackName: (Track) -> Unit,
    onFindInPlaylists: (Track) -> Unit,
    onRenameTrack: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onDeleteTrack: (Track) -> Unit
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (!activePlaylistName.isNullOrBlank()) {
            DropdownMenuItem(
                text = { Text("Show in Playlist") },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null) },
                onClick = { onDismiss(); onShowInPlaylist(track, activePlaylistName) }
            )
        }
        DropdownMenuItem(
            text = { Text("Show in Library") },
            leadingIcon = { Icon(Icons.Default.LibraryMusic, contentDescription = null) },
            onClick = { onDismiss(); onShowInLibrary(track) }
        )
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text("Share Song") },
            leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
            onClick = { onDismiss(); onShareTrack(track) }
        )
        DropdownMenuItem(
            text = { Text("Copy Name") },
            leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
            onClick = { onDismiss(); onCopyTrackName(track) }
        )
        DropdownMenuItem(
            text = { Text("Find in Playlists") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            onClick = { onDismiss(); onFindInPlaylists(track) }
        )
        DropdownMenuItem(
            text = { Text("Rename") },
            leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
            onClick = { onDismiss(); onRenameTrack(track) }
        )
        DropdownMenuItem(
            text = { Text("Add to Playlist") },
            leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null) },
            onClick = { onDismiss(); onAddToPlaylist(track) }
        )
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
            leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            onClick = { onDismiss(); onDeleteTrack(track) }
        )
    }
}
