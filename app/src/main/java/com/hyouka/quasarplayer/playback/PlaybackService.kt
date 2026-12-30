package com.hyouka.quasarplayer.playback

import android.content.Context
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.net.toUri
import androidx.core.os.bundleOf
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.hyouka.quasarplayer.ui.settings.AudioBalancingMode
import com.hyouka.quasarplayer.ui.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaSessionService() {

    companion object {
        const val COMMAND_QUEUE_NEXT = "com.hyouka.quasarplayer.COMMAND_QUEUE_NEXT"
        const val ARG_TRACK_ID = "track_id"
        const val ARG_TRACK_URI = "track_uri"
        const val ARG_TRACK_TITLE = "track_title"
        const val ARG_TRACK_ARTIST = "track_artist"
        const val ARG_TRACK_ARTWORK_PATH = "track_artwork_path"
        const val RESULT_HANDLED = "handled"
        const val RESULT_MOVED = "moved"
        const val RESULT_ALREADY_PLAYING = "already_playing"
    }

    private var mediaSession: MediaSession? = null
    private var sleepModeEnabled = false
    private var sleepModeEndTimestamp = 0L

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val speakerMonoProcessor = SpeakerMonoAudioProcessor()
    private var audioManager: AudioManager? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null

    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var currentAudioSessionId: Int = 0
    private var audioBalancingEnabled = true
    private var audioBalancingMode = AudioBalancingMode.BALANCED
    private var transitionGateJob: Job? = null

    override fun onCreate() {
        super.onCreate()

        val dataSourceFactory = androidx.media3.datasource.DefaultDataSource.Factory(this)
        val mediaSourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this)
            .setDataSourceFactory(dataSourceFactory)

        val audioAttributes = androidx.media3.common.AudioAttributes.Builder()
            .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(androidx.media3.common.C.USAGE_MEDIA)
            .build()

        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 60_000,
                /* maxBufferMs = */ 120_000,
                /* bufferForPlaybackMs = */ 1_000,
                /* bufferForPlaybackAfterRebufferMs = */ 2_000
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                val sink = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(speakerMonoProcessor))
                    .build()
                return SpeakerMonoAudioSink(sink) { speakerMonoProcessor.monoEnabled }
            }
        }.setEnableAudioFloatOutput(true)

        val player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttributes, true)
            .setLoadControl(loadControl)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(androidx.media3.common.C.WAKE_MODE_LOCAL)
            .build()

        val intent = android.content.Intent(this, com.hyouka.quasarplayer.MainActivity::class.java).apply {
            action = com.hyouka.quasarplayer.MainActivity.ACTION_VIEW_PLAYING
            putExtra(com.hyouka.quasarplayer.MainActivity.EXTRA_TARGET_SCREEN, "playing")
            flags = android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = android.app.PendingIntent.getActivity(
            this,
            1001,
            intent,
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
        )

        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(pendingIntent)
            .setCallback(MediaSessionCallback())
            .build()

        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val deviceCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) {
                updateAudioOutputRouting()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) {
                updateAudioOutputRouting()
            }
        }
        audioDeviceCallback = deviceCallback
        audioManager?.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
        updateAudioOutputRouting()

        val settingsRepo = SettingsRepository(this@PlaybackService)

        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (audioSessionId > 0) {
                    applyAudioBalancing()
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                closeTransitionGate()
                if (player.isPlaying && player.playbackState == Player.STATE_READY) {
                    openTransitionGate()
                }

                if (sleepModeEnabled) {
                    val now = System.currentTimeMillis()
                    if (now >= sleepModeEndTimestamp) {
                        player.pause()
                        serviceScope.launch {
                            settingsRepo.setSleepModeEnabled(false)
                        }
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    updateAudioOutputRouting()
                }
                if (isPlaying && player.playbackState == Player.STATE_READY) {
                    openTransitionGate()
                } else {
                    closeTransitionGate()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && player.isPlaying) {
                    openTransitionGate()
                } else if (playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_ENDED) {
                    closeTransitionGate()
                }
            }
        })

        serviceScope.launch {
            launch {
                settingsRepo.sleepModeEnabledFlow.collect { enabled ->
                    sleepModeEnabled = enabled
                }
            }
            launch {
                settingsRepo.sleepModeEndTimestampFlow.collect { timestamp ->
                    sleepModeEndTimestamp = timestamp
                }
            }
            launch {
                settingsRepo.audioBalancingEnabledFlow.collect { enabled ->
                    audioBalancingEnabled = enabled
                    withContext(Dispatchers.Main) {
                        applyAudioBalancing()
                    }
                }
            }
            launch {
                settingsRepo.audioBalancingModeFlow.collect { mode ->
                    audioBalancingMode = mode
                    withContext(Dispatchers.Main) {
                        applyAudioBalancing()
                    }
                }
            }
            launch {
                settingsRepo.ignoreAudioFocusFlow.collect { ignore ->
                    withContext(Dispatchers.Main) {
                        val p = (mediaSession?.player as? ExoPlayer) ?: player
                        p.setAudioAttributes(audioAttributes, !ignore)
                    }
                }
            }
            val loop = settingsRepo.loopDefaultFlow.first()
            val shuffle = settingsRepo.shuffleDefaultFlow.first()
            withContext(Dispatchers.Main) {
                player.repeatMode = loop
                player.shuffleModeEnabled = shuffle
            }
        }
    }

    private inner class MediaSessionCallback : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                .buildUpon()
                .add(SessionCommand(COMMAND_QUEUE_NEXT, Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == COMMAND_QUEUE_NEXT) {
                val resultBundle = handleQueueNextCommand(session.player, args)
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, resultBundle))
            }
            return super.onCustomCommand(session, controller, customCommand, args)
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<List<MediaItem>> {
            val resolvedItems = mediaItems.map { item ->
                if (item.localConfiguration != null) {
                    item
                } else {
                    val uriString = item.requestMetadata.mediaUri?.toString() ?: item.mediaId
                    val uri = parseUri(uriString)
                    item.buildUpon()
                        .setUri(uri)
                        .build()
                }
            }
            return Futures.immediateFuture(resolvedItems)
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val player = mediaSession.player
            if (player.mediaItemCount > 0) {
                return Futures.immediateFuture(
                    MediaSession.MediaItemsWithStartPosition(
                        (0 until player.mediaItemCount).map { player.getMediaItemAt(it) },
                        player.currentMediaItemIndex,
                        player.currentPosition
                    )
                )
            }
            val cachedTracks = com.hyouka.quasarplayer.data.LibraryRepository(
                this@PlaybackService,
                SettingsRepository(this@PlaybackService)
            ).loadCachedIndex()
            if (cachedTracks.isNotEmpty()) {
                val items = cachedTracks.map { track ->
                    val uri = parseUri(track.uri)
                    val metadata = androidx.media3.common.MediaMetadata.Builder()
                        .setTitle(track.title)
                        .setArtist(track.artist ?: "Unknown Artist")
                        .build()
                    val reqMetadata = androidx.media3.common.MediaItem.RequestMetadata.Builder()
                        .setMediaUri(uri)
                        .build()
                    MediaItem.Builder()
                        .setMediaId(track.id)
                        .setUri(uri)
                        .setRequestMetadata(reqMetadata)
                        .setMediaMetadata(metadata)
                        .build()
                }
                return Futures.immediateFuture(
                    MediaSession.MediaItemsWithStartPosition(items, 0, 0L)
                )
            }
            return super.onPlaybackResumption(mediaSession, controller)
        }
    }

    private fun handleQueueNextCommand(player: Player, args: Bundle): Bundle {
        val exoPlayer = player as? ExoPlayer ?: return bundleOf(RESULT_HANDLED to false)
        val count = exoPlayer.mediaItemCount
        val currentIdx = exoPlayer.currentMediaItemIndex
        if (count <= 0 || currentIdx !in 0 until count) {
            return bundleOf(RESULT_HANDLED to false)
        }

        val trackId = args.getString(ARG_TRACK_ID)?.takeIf { it.isNotBlank() }
            ?: return bundleOf(RESULT_HANDLED to false)
        val trackUri = args.getString(ARG_TRACK_URI).orEmpty()
        val title = args.getString(ARG_TRACK_TITLE) ?: "Unknown Title"
        val artist = args.getString(ARG_TRACK_ARTIST) ?: "Unknown Artist"
        val artworkPath = args.getString(ARG_TRACK_ARTWORK_PATH)

        val existingIdx = (0 until count).firstOrNull { exoPlayer.getMediaItemAt(it).mediaId == trackId } ?: -1
        if (existingIdx == currentIdx) {
            return bundleOf(RESULT_HANDLED to true, RESULT_ALREADY_PLAYING to true, RESULT_MOVED to false)
        }

        val shuffleEnabled = exoPlayer.shuffleModeEnabled

        if (shuffleEnabled) {
            val timeline = exoPlayer.currentTimeline
            val currentOrder = mutableListOf<Int>()
            var idx = timeline.getFirstWindowIndex(true)
            while (idx != C.INDEX_UNSET && currentOrder.size < count) {
                currentOrder.add(idx)
                idx = timeline.getNextWindowIndex(idx, Player.REPEAT_MODE_OFF, true)
            }
            if (currentOrder.size < count) {
                for (i in 0 until count) {
                    if (i !in currentOrder) currentOrder.add(i)
                }
            }

            return if (existingIdx != -1) {
                val newOrder = QueueOrderHelper.moveToNextInShuffleOrder(currentOrder, currentIdx, existingIdx)
                exoPlayer.setShuffleOrder(
                    ShuffleOrder.DefaultShuffleOrder(newOrder.toIntArray(), kotlin.random.Random.nextLong())
                )
                bundleOf(RESULT_HANDLED to true, RESULT_MOVED to true)
            } else {
                val newItem = buildMediaItem(trackId, trackUri, title, artist, artworkPath)
                val newIdx = count
                exoPlayer.addMediaItem(newIdx, newItem)
                val newOrder = QueueOrderHelper.insertNextInShuffleOrder(currentOrder, currentIdx, newIdx)
                exoPlayer.setShuffleOrder(
                    ShuffleOrder.DefaultShuffleOrder(newOrder.toIntArray(), kotlin.random.Random.nextLong())
                )
                bundleOf(RESULT_HANDLED to true, RESULT_MOVED to false)
            }
        } else {
            return if (existingIdx != -1) {
                if (existingIdx != currentIdx + 1) {
                    val targetIdx = QueueOrderHelper.moveTargetIndexLinear(currentIdx, existingIdx)
                    exoPlayer.moveMediaItem(existingIdx, targetIdx)
                }
                bundleOf(RESULT_HANDLED to true, RESULT_MOVED to true)
            } else {
                val newItem = buildMediaItem(trackId, trackUri, title, artist, artworkPath)
                exoPlayer.addMediaItem(currentIdx + 1, newItem)
                bundleOf(RESULT_HANDLED to true, RESULT_MOVED to false)
            }
        }
    }

    private fun buildMediaItem(
        trackId: String,
        trackUri: String,
        title: String,
        artist: String,
        artworkPath: String?
    ): MediaItem {
        val uri = parseUri(trackUri)
        val metadataBuilder = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
        if (!artworkPath.isNullOrBlank()) {
            val artFile = File(artworkPath)
            if (artFile.exists() && artFile.length() > 0L) {
                metadataBuilder.setArtworkUri(Uri.fromFile(artFile))
            }
        }
        return MediaItem.Builder()
            .setMediaId(trackId)
            .setUri(uri)
            .setMediaMetadata(metadataBuilder.build())
            .build()
    }

    private fun parseUri(raw: String): Uri {
        val trimmed = raw.trim()
        return when {
            trimmed.startsWith("content://") || trimmed.startsWith("file://") || trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed.toUri()
            trimmed.startsWith("/") -> Uri.fromFile(File(trimmed))
            else -> trimmed.toUri()
        }
    }

    private fun closeTransitionGate() {
        transitionGateJob?.cancel()
        if (audioBalancingEnabled && loudnessEnhancer != null) {
            try {
                loudnessEnhancer?.setTargetGain(0)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun openTransitionGate() {
        transitionGateJob?.cancel()
        if (!audioBalancingEnabled) return
        transitionGateJob = CoroutineScope(Dispatchers.Main).launch {
            // Delay 250ms into playback to ensure music PCM signal is flowing in the buffer,
            // preventing the compressor from boosting silence or lead-in noise floor.
            delay(250L)
            val player = (mediaSession?.player as? ExoPlayer) ?: return@launch
            if (player.isPlaying && player.playbackState == Player.STATE_READY) {
                try {
                    loudnessEnhancer?.setTargetGain(audioBalancingMode.gainMb)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    private fun applyAudioBalancing() {
        val player = (mediaSession?.player as? ExoPlayer) ?: return
        val sessionId = player.audioSessionId

        if (!audioBalancingEnabled) {
            transitionGateJob?.cancel()
            try {
                loudnessEnhancer?.enabled = false
                loudnessEnhancer?.release()
                loudnessEnhancer = null
            } catch (e: Exception) {
                e.printStackTrace()
            }
            updateAudioOffload()
            return
        }

        updateAudioOffload()

        if (sessionId <= 0) return

        try {
            if (loudnessEnhancer == null || currentAudioSessionId != sessionId) {
                loudnessEnhancer?.release()
                loudnessEnhancer = LoudnessEnhancer(sessionId)
                currentAudioSessionId = sessionId
            }
            loudnessEnhancer?.enabled = true
            if (player.isPlaying && player.playbackState == Player.STATE_READY) {
                openTransitionGate()
            } else {
                loudnessEnhancer?.setTargetGain(0)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun updateAudioOutputRouting() {
        val am = audioManager ?: return
        val deviceTypes: List<Int> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val attrs = PlatformAudioAttributes.Builder()
                .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
                .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                .build()
            val routed = am.getAudioDevicesForAttributes(attrs)
            if (routed.isNotEmpty()) {
                routed.map { it.type }
            } else {
                am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
            }
        } else {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        }
        speakerMonoProcessor.monoEnabled = SpeakerMonoAudioProcessor.shouldUseSpeakerMono(deviceTypes)
        updateAudioOffload()
    }

    private fun updateAudioOffload() {
        val player = (mediaSession?.player as? ExoPlayer) ?: return
        // Hardware offload bypasses software AudioProcessors and LoudnessEnhancer.
        val enableOffload = !audioBalancingEnabled && !speakerMonoProcessor.monoEnabled
        val targetMode = if (enableOffload) {
            androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
        } else {
            androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
        }
        val currentMode = player.trackSelectionParameters.audioOffloadPreferences.audioOffloadMode
        if (currentMode == targetMode) return

        val audioOffloadPreferences = androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.Builder()
            .setAudioOffloadMode(targetMode)
            .setIsGaplessSupportRequired(true)
            .build()
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setAudioOffloadPreferences(audioOffloadPreferences)
            .build()
    }

    override fun onGetSession(
        controllerInfo: MediaSession.ControllerInfo
    ): MediaSession? = mediaSession

    override fun onDestroy() {
        transitionGateJob?.cancel()
        audioDeviceCallback?.let { audioManager?.unregisterAudioDeviceCallback(it) }
        audioDeviceCallback = null
        audioManager = null
        serviceScope.cancel()
        try {
            loudnessEnhancer?.enabled = false
            loudnessEnhancer?.release()
            loudnessEnhancer = null
        } catch (e: Exception) {
            e.printStackTrace()
        }
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        val player = mediaSession?.player ?: return
        if (!player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }
}
