package com.hyouka.quasarplayer.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import androidx.core.os.bundleOf
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.ui.settings.SettingsRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

data class PlayerState(
    val currentTrack: Track? = null,
    val nextTrack: Track? = null,
    val previousTrack: Track? = null,
    val isPlaying: Boolean = false,
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleModeEnabled: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val queue: List<Track> = emptyList(),
    val activePlaylistName: String? = null
)

class PlayerController(
    private val context: Context,
    private val libraryRepository: com.hyouka.quasarplayer.data.LibraryRepository
) {
    
    private val settingsRepository = SettingsRepository(context)
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null
    private var pendingAction: ((MediaController) -> Unit)? = null
    private var activeQueueTracks: List<Track> = emptyList()
    private var activePlaylistName: String? = null

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update { it.copy(isPlaying = isPlaying) }
            updateStateFromController()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            updateStateFromController()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            updateStateFromController()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            _state.update { it.copy(repeatMode = repeatMode) }
            updateStateFromController()
            scope.launch { settingsRepository.setLoopDefault(repeatMode) }
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            _state.update { it.copy(shuffleModeEnabled = shuffleModeEnabled) }
            updateStateFromController()
            scope.launch { settingsRepository.setShuffleDefault(shuffleModeEnabled) }
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            updateStateFromController()
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e("PlayerController", "Playback Error: ${error.message}", error)
        }
    }

    init {
        connect()
    }

    private fun connect() {
        val sessionToken = SessionToken(
            context,
            ComponentName(context, PlaybackService::class.java)
        )
        controllerFuture = MediaController.Builder(context, sessionToken).buildAsync()
        controllerFuture?.addListener({
            try {
                val controller = controllerFuture?.get()
                if (controller != null) {
                    mediaController = controller
                    controller.addListener(playerListener)
                    updateStateFromController()
                    pendingAction?.let { action ->
                        pendingAction = null
                        action(controller)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }, MoreExecutors.directExecutor())
    }

    private fun resolveTrackForMediaItem(mediaItem: MediaItem?, fallbackDurationMs: Long = 0L): Track? {
        if (mediaItem == null) return null
        val id = mediaItem.mediaId
        activeQueueTracks.find { it.id == id }?.let { return it }
        libraryRepository.loadCachedIndex().find { it.id == id }?.let { return it }
        return Track(
            id = id,
            uri = mediaItem.requestMetadata.mediaUri?.toString() ?: "",
            title = mediaItem.mediaMetadata.title?.toString() ?: "Unknown Title",
            artist = mediaItem.mediaMetadata.artist?.toString(),
            durationMs = fallbackDurationMs
        )
    }

    private fun updateStateFromController() {
        val controller = mediaController ?: return
        val currentMediaItem = controller.currentMediaItem
        val currentMediaId = currentMediaItem?.mediaId

        if (activeQueueTracks.isEmpty() && currentMediaId != null) {
            val cached = libraryRepository.loadCachedIndex()
            if (cached.isNotEmpty()) {
                activeQueueTracks = cached
            }
        }

        val currentTrack = resolveTrackForMediaItem(currentMediaItem, controller.duration.coerceAtLeast(0L))

        val count = controller.mediaItemCount
        val nextIdx = controller.nextMediaItemIndex
        val prevIdx = controller.previousMediaItemIndex

        val nextTrack = if (nextIdx != C.INDEX_UNSET && nextIdx in 0 until count) {
            resolveTrackForMediaItem(controller.getMediaItemAt(nextIdx))
        } else {
            null
        }
        val previousTrack = if (prevIdx != C.INDEX_UNSET && prevIdx in 0 until count) {
            resolveTrackForMediaItem(controller.getMediaItemAt(prevIdx))
        } else {
            null
        }

        _state.update {
            it.copy(
                currentTrack = currentTrack,
                nextTrack = nextTrack,
                previousTrack = previousTrack,
                isPlaying = controller.isPlaying,
                currentPositionMs = controller.currentPosition.coerceAtLeast(0L),
                durationMs = controller.duration.coerceAtLeast(0L),
                shuffleModeEnabled = controller.shuffleModeEnabled,
                repeatMode = controller.repeatMode,
                queue = activeQueueTracks,
                activePlaylistName = activePlaylistName
            )
        }
    }

    fun getCurrentPosition(): Long = mediaController?.currentPosition?.coerceAtLeast(0L) ?: 0L

    fun updateTrackTitle(trackId: String, newTitle: String) {
        activeQueueTracks = activeQueueTracks.map {
            if (it.id == trackId) it.copy(title = newTitle) else it
        }
        _state.update { state ->
            state.copy(
                currentTrack = state.currentTrack?.let { if (it.id == trackId) it.copy(title = newTitle) else it },
                nextTrack = state.nextTrack?.let { if (it.id == trackId) it.copy(title = newTitle) else it },
                previousTrack = state.previousTrack?.let { if (it.id == trackId) it.copy(title = newTitle) else it },
                queue = activeQueueTracks
            )
        }
    }

    fun stop() {
        val controller = mediaController ?: return
        if (controller.isPlaying) {
            controller.stop()
        }
        controller.clearMediaItems()
        activeQueueTracks = emptyList()
        activePlaylistName = null
        updateStateFromController()
    }

    fun playTrackList(tracks: List<Track>, startIndex: Int = 0, playlistName: String? = null) {
        if (tracks.isEmpty()) return
        val controller = mediaController
        if (controller == null) {
            pendingAction = { c ->
                playTrackListInternal(c, tracks, startIndex, playlistName)
            }
            return
        }
        playTrackListInternal(controller, tracks, startIndex, playlistName)
    }

    private fun playTrackListInternal(
        controller: MediaController,
        tracks: List<Track>,
        startIndex: Int = 0,
        playlistName: String? = null
    ) {
        if (tracks.isEmpty()) return

        // Immediately stop any currently playing audio and clear previous queue
        if (controller.isPlaying) {
            controller.stop()
        }
        controller.clearMediaItems()

        activeQueueTracks = tracks
        activePlaylistName = playlistName

        val mediaItems = tracks.map { track ->
            val uri = parseUri(track.uri)
            val metadataBuilder = MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artist ?: "Unknown Artist")
            val artPath = track.artworkPath
            if (!artPath.isNullOrBlank()) {
                val artFile = File(artPath)
                if (artFile.exists() && artFile.length() > 0) {
                    metadataBuilder.setArtworkUri(Uri.fromFile(artFile))
                }
            }
            val metadata = metadataBuilder.build()

            MediaItem.Builder()
                .setMediaId(track.id)
                .setUri(uri)
                .setMediaMetadata(metadata)
                .build()
        }

        val index = startIndex.coerceIn(0, mediaItems.lastIndex)
        controller.setMediaItems(mediaItems, index, 0L)
        controller.prepare()
        controller.play()
        updateStateFromController()
    }

    private fun parseUri(raw: String): Uri {
        val trimmed = raw.trim()
        return when {
            trimmed.startsWith("content://") || trimmed.startsWith("file://") || trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed.toUri()
            trimmed.startsWith("/") -> Uri.fromFile(File(trimmed))
            else -> trimmed.toUri()
        }
    }

    fun play() {
        mediaController?.play()
    }

    fun pause() {
        mediaController?.pause()
    }

    fun togglePlayPause() {
        val controller = mediaController ?: return
        if (controller.isPlaying) {
            controller.pause()
        } else {
            if (controller.mediaItemCount == 0) {
                val cached = libraryRepository.loadCachedIndex()
                if (cached.isNotEmpty()) {
                    playTrackList(cached, 0)
                    return
                }
            }
            controller.play()
        }
    }

    fun seekTo(positionMs: Long) {
        mediaController?.seekTo(positionMs)
        _state.update { it.copy(currentPositionMs = positionMs) }
    }

    fun skipToNext() {
        val controller = mediaController ?: return
        if (controller.hasNextMediaItem()) {
            controller.seekToNextMediaItem()
        }
    }

    fun skipToPrevious() {
        val controller = mediaController ?: return
        if (controller.currentPosition > 3000L) {
            controller.seekTo(0L)
        } else if (controller.hasPreviousMediaItem()) {
            controller.seekToPreviousMediaItem()
        } else {
            controller.seekTo(0L)
        }
    }

    fun skipToPreviousDirect() {
        val controller = mediaController ?: return
        if (controller.hasPreviousMediaItem()) {
            controller.seekToPreviousMediaItem()
        }
    }

    /**
     * Queues [track] to play immediately next in the active playback queue without modifying
     * any saved playlist or album. If already in the queue (including shuffled playlists),
     * moves it to the next position; otherwise inserts it at the next position.
     */
    fun queueTrackNext(
        track: Track,
        onResult: ((handled: Boolean, moved: Boolean, alreadyPlaying: Boolean) -> Unit)? = null
    ) {
        val controller = mediaController
        if (controller == null || controller.mediaItemCount == 0) {
            onResult?.invoke(false, false, false)
            return
        }

        if (activeQueueTracks.none { it.id == track.id }) {
            activeQueueTracks = activeQueueTracks + track
        }

        val args = bundleOf(
            PlaybackService.ARG_TRACK_ID to track.id,
            PlaybackService.ARG_TRACK_URI to track.uri,
            PlaybackService.ARG_TRACK_TITLE to track.title,
            PlaybackService.ARG_TRACK_ARTIST to (track.artist ?: "Unknown Artist"),
            PlaybackService.ARG_TRACK_ARTWORK_PATH to track.artworkPath
        )

        val command = SessionCommand(PlaybackService.COMMAND_QUEUE_NEXT, Bundle.EMPTY)
        val future = controller.sendCustomCommand(command, args)
        future.addListener({
            try {
                val res = future.get()
                val extras = res.extras
                val handled = extras.getBoolean(PlaybackService.RESULT_HANDLED, false)
                val moved = extras.getBoolean(PlaybackService.RESULT_MOVED, false)
                val alreadyPlaying = extras.getBoolean(PlaybackService.RESULT_ALREADY_PLAYING, false)
                updateStateFromController()
                onResult?.invoke(handled, moved, alreadyPlaying)
            } catch (e: Exception) {
                e.printStackTrace()
                onResult?.invoke(false, false, false)
            }
        }, MoreExecutors.directExecutor())
    }

    fun toggleShuffle() {
        val controller = mediaController ?: return
        val nextShuffle = !controller.shuffleModeEnabled
        controller.shuffleModeEnabled = nextShuffle
        _state.update { it.copy(shuffleModeEnabled = nextShuffle) }
    }

    fun toggleRepeatMode() {
        val controller = mediaController ?: return
        val nextMode = when (controller.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        controller.repeatMode = nextMode
        _state.update { it.copy(repeatMode = nextMode) }
    }

    fun setRepeatMode(mode: Int) {
        mediaController?.repeatMode = mode
        _state.update { it.copy(repeatMode = mode) }
    }

    fun setShuffleMode(enabled: Boolean) {
        mediaController?.shuffleModeEnabled = enabled
        _state.update { it.copy(shuffleModeEnabled = enabled) }
    }

    fun release() {
        mediaController?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        scope.cancel()
    }
}
