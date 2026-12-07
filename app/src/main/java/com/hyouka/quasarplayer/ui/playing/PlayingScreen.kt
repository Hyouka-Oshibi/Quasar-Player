package com.hyouka.quasarplayer.ui.playing

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.playback.PlayerController
import com.hyouka.quasarplayer.ui.common.TrackArt
import com.hyouka.quasarplayer.ui.settings.SettingsRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

private enum class PeekDirection {
    PREVIOUS, NEXT
}

@Composable
fun PlayingScreen(
    playerController: PlayerController,
    settingsRepository: SettingsRepository? = null,
    onOpenPlaylist: ((String) -> Unit)? = null
) {
    val state by playerController.state.collectAsState()
    val track = state.currentTrack

    var activePeek by remember { mutableStateOf<PeekDirection?>(null) }
    var lastPeekDirection by remember { mutableStateOf(PeekDirection.NEXT) }
    var lastPeekTrack by remember { mutableStateOf<Track?>(null) }
    var peekDragUpPx by remember { mutableFloatStateOf(0f) }
    var peekArmed by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Header (Displays playlist name on top if active)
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

            // Large Album Art Area
            TrackArt(
                track = track,
                modifier = Modifier
                    .fillMaxWidth(0.85f)
                    .aspectRatio(1f),
                iconSize = 96.dp
            )

            // Track Info with Marquee Scrolling Title
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = track?.title ?: "No Track Selected",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    modifier = Modifier.basicMarquee()
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = track?.artist ?: "Unknown Artist",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }

            // Seek Bar & Time Display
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
            }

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

                // Skip Previous (Tap = previous / restart, Hold = peek previous, Hold + Swipe Up = play previous)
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

                // Play / Pause Floating Action Button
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

                // Skip Next (Tap = next, Hold = peek next, Hold + Swipe Up = play next)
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
