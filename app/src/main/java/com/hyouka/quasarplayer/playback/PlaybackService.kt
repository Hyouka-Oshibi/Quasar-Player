package com.hyouka.quasarplayer.playback

import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.hyouka.quasarplayer.ui.settings.AudioBalancingMode
import com.hyouka.quasarplayer.ui.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var sleepModeEnabled = false
    private var sleepModeEndTimestamp = 0L

    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var currentAudioSessionId: Int = 0
    private var audioBalancingEnabled = true
    private var audioBalancingMode = AudioBalancingMode.BALANCED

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

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttributes, true)
            .setLoadControl(loadControl)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(androidx.media3.common.C.WAKE_MODE_LOCAL)
            .build()

        val audioOffloadPreferences = androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.Builder()
            .setAudioOffloadMode(androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
            .setIsGaplessSupportRequired(true)
            .build()

        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setAudioOffloadPreferences(audioOffloadPreferences)
            .build()

        val intent = android.content.Intent(this, com.hyouka.quasarplayer.MainActivity::class.java).apply {
            flags = android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = android.app.PendingIntent.getActivity(
            this,
            0,
            intent,
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
        )

        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(pendingIntent)
            .setCallback(MediaSessionCallback())
            .build()

        val settingsRepo = SettingsRepository(this@PlaybackService)

        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (audioSessionId > 0) {
                    currentAudioSessionId = audioSessionId
                    applyAudioBalancing()
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (sleepModeEnabled) {
                    val now = System.currentTimeMillis()
                    if (now >= sleepModeEndTimestamp) {
                        player.pause()
                        CoroutineScope(Dispatchers.IO).launch {
                            settingsRepo.setSleepModeEnabled(false)
                        }
                    }
                }
            }
        })

        CoroutineScope(Dispatchers.IO).launch {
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
            val loop = settingsRepo.loopDefaultFlow.first()
            val shuffle = settingsRepo.shuffleDefaultFlow.first()
            withContext(Dispatchers.Main) {
                player.repeatMode = loop
                player.shuffleModeEnabled = shuffle
            }
        }
    }

    private inner class MediaSessionCallback : MediaSession.Callback {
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

    private fun parseUri(raw: String): Uri {
        val trimmed = raw.trim()
        return when {
            trimmed.startsWith("content://") || trimmed.startsWith("file://") || trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed.toUri()
            trimmed.startsWith("/") -> Uri.fromFile(File(trimmed))
            else -> trimmed.toUri()
        }
    }

    private fun applyAudioBalancing() {
        val player = (mediaSession?.player as? ExoPlayer) ?: return
        val sessionId = player.audioSessionId

        if (!audioBalancingEnabled) {
            try {
                loudnessEnhancer?.enabled = false
                loudnessEnhancer?.release()
                loudnessEnhancer = null
            } catch (e: Exception) {
                e.printStackTrace()
            }
            updateAudioOffload(true)
            return
        }

        updateAudioOffload(false)

        if (sessionId <= 0) return

        try {
            if (loudnessEnhancer == null || currentAudioSessionId != sessionId) {
                loudnessEnhancer?.release()
                loudnessEnhancer = LoudnessEnhancer(sessionId)
                currentAudioSessionId = sessionId
            }
            loudnessEnhancer?.setTargetGain(audioBalancingMode.gainMb)
            loudnessEnhancer?.enabled = true
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun updateAudioOffload(enableOffload: Boolean) {
        val player = (mediaSession?.player as? ExoPlayer) ?: return
        val offloadMode = if (enableOffload) {
            androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
        } else {
            androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
        }
        val audioOffloadPreferences = androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.Builder()
            .setAudioOffloadMode(offloadMode)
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
