package com.hyouka.quasarplayer.desktop

import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.playback.QueueOrderHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.concurrent.thread
import kotlin.math.pow
import kotlin.math.tanh

object DesktopRepeatMode {
    const val OFF = 0
    const val ONE = 1
    const val ALL = 2
}

data class DesktopPlayerState(
    val currentTrack: Track? = null,
    val nextTrack: Track? = null,
    val previousTrack: Track? = null,
    val isPlaying: Boolean = false,
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleModeEnabled: Boolean = false,
    val repeatMode: Int = DesktopRepeatMode.OFF,
    val volume: Float = 0.85f,
    val activePlaylistName: String? = null,
    val lastError: String? = null,
    val previewPlayingUrl: String? = null
)

/**
 * Cross-platform Desktop audio engine (Windows, macOS, Linux).
 * Decodes any format (.opus, .mp3, .m4a, .ogg, .webm, .flac, .wav, HTTP streams) via ffmpeg
 * into 44.1 kHz 16-bit stereo PCM fed directly into JVM javax.sound.sampled.SourceDataLine.
 */
class DesktopAudioPlayer(
    private val settings: DesktopSettingsRepository,
    private val toolManager: DesktopToolManager
) {
    private val sampleRate = 44100
    private val channels = 2
    private val bytesPerFrame = 4 // 16-bit * 2 channels
    private val pcmFormat = AudioFormat(sampleRate.toFloat(), 16, channels, true, false)

    private val _state = MutableStateFlow(
        DesktopPlayerState(
            shuffleModeEnabled = settings.current.shuffleDefault,
            repeatMode = settings.current.repeatMode,
            volume = settings.current.volume
        )
    )
    val state: StateFlow<DesktopPlayerState> = _state.asStateFlow()

    private val queueLock = Any()
    private var queue: MutableList<Track> = mutableListOf()
    private var currentIndex: Int = -1
    private var shuffleOrder: MutableList<Int> = mutableListOf()
    private var activePlaylistName: String? = null

    private val playbackGeneration = AtomicInteger(0)
    private val isPaused = AtomicBoolean(false)
    private val pauseMonitor = Object()
    private val seekBaseMs = AtomicLong(0L)

    @Volatile
    var uiPositionUpdatesEnabled: Boolean = true

    @Volatile
    private var lastKnownPositionMs: Long = 0L

    fun syncPositionNow() {
        val pos = lastKnownPositionMs
        if (_state.value.currentPositionMs != pos) {
            _state.value = _state.value.copy(currentPositionMs = pos)
        }
    }

    @Volatile
    private var currentProcess: Process? = null
    @Volatile
    private var currentLine: SourceDataLine? = null
    @Volatile
    private var currentThread: Thread? = null

    // Preview player state (for Search stream preview)
    @Volatile
    private var previewProcess: Process? = null
    @Volatile
    private var previewLine: SourceDataLine? = null
    @Volatile
    private var previewThread: Thread? = null
    private val previewGeneration = AtomicInteger(0)

    fun clearError() {
        _state.value = _state.value.copy(lastError = null)
    }

    fun playTracks(
        tracks: List<Track>,
        startIndex: Int = 0,
        playlistName: String? = null
    ) {
        if (tracks.isEmpty()) return
        stopPreview()
        val clamped = startIndex.coerceIn(0, tracks.lastIndex)
        synchronized(queueLock) {
            queue = tracks.toMutableList()
            currentIndex = clamped
            activePlaylistName = playlistName
            rebuildShuffleOrderLocked(anchorIndex = clamped)
        }
        startPlaybackForCurrent(startMs = 0L)
    }

    fun playTrack(track: Track) {
        playTracks(listOf(track), 0, null)
    }

    fun queueTrackNext(track: Track): String {
        synchronized(queueLock) {
            if (queue.isEmpty() || currentIndex !in queue.indices) {
                queue = mutableListOf(track)
                currentIndex = 0
                activePlaylistName = null
                rebuildShuffleOrderLocked(0)
                startPlaybackForCurrent(0L)
                return "Playing \"${track.title}\""
            }

            if (queue[currentIndex].id == track.id) {
                return "\"${track.title}\" is already playing"
            }

            val existingIdx = queue.indexOfFirst { it.id == track.id }
            if (existingIdx != -1) {
                if (_state.value.shuffleModeEnabled) {
                    shuffleOrder = QueueOrderHelper.moveToNextInShuffleOrder(
                        currentOrder = shuffleOrder,
                        currentIndex = currentIndex,
                        existingIndex = existingIdx
                    ).toMutableList()
                } else {
                    val target = QueueOrderHelper.moveTargetIndexLinear(currentIndex, existingIdx)
                    val item = queue.removeAt(existingIdx)
                    val adjustedCurrent = if (existingIdx < currentIndex) currentIndex - 1 else currentIndex
                    val insertAt = (adjustedCurrent + 1).coerceIn(0, queue.size)
                    queue.add(insertAt, item)
                    currentIndex = adjustedCurrent
                    // Re-sync shuffle order indices for consistency
                    rebuildShuffleOrderLocked(currentIndex)
                    // Touch target to keep logic aligned
                    @Suppress("UNUSED_VARIABLE")
                    val _unused = target
                }
            } else {
                val insertAt = (currentIndex + 1).coerceIn(0, queue.size)
                queue.add(insertAt, track)
                if (_state.value.shuffleModeEnabled) {
                    // Shift indices >= insertAt in shuffleOrder, then insert insertAt right after currentIndex
                    val shifted = shuffleOrder.map { if (it >= insertAt) it + 1 else it }
                    shuffleOrder = QueueOrderHelper.insertNextInShuffleOrder(
                        currentOrder = shifted,
                        currentIndex = currentIndex,
                        newIndex = insertAt
                    ).toMutableList()
                } else {
                    rebuildShuffleOrderLocked(currentIndex)
                }
            }
            publishQueueMetadataLocked()
            return "Queued \"${track.title}\" to play next"
        }
    }

    fun syncTrackMetadata(updatedTrack: Track) {
        synchronized(queueLock) {
            var changed = false
            for (i in queue.indices) {
                if (queue[i].id == updatedTrack.id) {
                    queue[i] = updatedTrack
                    changed = true
                }
            }
            if (changed) publishQueueMetadataLocked()
        }
    }

    fun removeDeletedTracks(deletedIds: Set<String>) {
        if (deletedIds.isEmpty()) return
        var needRestart = false
        var needStop = false
        synchronized(queueLock) {
            val playingId = queue.getOrNull(currentIndex)?.id
            val filtered = queue.filterNot { it.id in deletedIds }.toMutableList()
            if (filtered.size == queue.size) return
            queue = filtered
            if (queue.isEmpty()) {
                currentIndex = -1
                shuffleOrder.clear()
                needStop = true
            } else if (playingId != null && playingId in deletedIds) {
                currentIndex = currentIndex.coerceIn(0, queue.lastIndex)
                rebuildShuffleOrderLocked(currentIndex)
                needRestart = true
            } else {
                currentIndex = queue.indexOfFirst { it.id == playingId }.coerceAtLeast(0)
                rebuildShuffleOrderLocked(currentIndex)
                publishQueueMetadataLocked()
            }
        }
        if (needStop) {
            stopInternal()
            _state.value = _state.value.copy(
                currentTrack = null,
                nextTrack = null,
                previousTrack = null,
                isPlaying = false,
                currentPositionMs = 0L,
                durationMs = 0L
            )
        } else if (needRestart) {
            startPlaybackForCurrent(0L)
        }
    }

    fun togglePlayPause() {
        val current = _state.value.currentTrack ?: return
        stopPreview()
        if (currentThread?.isAlive == true) {
            val nowPaused = !isPaused.get()
            isPaused.set(nowPaused)
            if (nowPaused) {
                try { currentLine?.stop() } catch (_: Exception) {}
                _state.value = _state.value.copy(isPlaying = false)
            } else {
                try { currentLine?.start() } catch (_: Exception) {}
                synchronized(pauseMonitor) { pauseMonitor.notifyAll() }
                _state.value = _state.value.copy(isPlaying = true)
            }
        } else {
            // Restart from saved position or beginning
            val pos = _state.value.currentPositionMs
            val startAt = if (current.durationMs > 0 && pos >= current.durationMs - 500) 0L else pos
            startPlaybackForCurrent(startAt)
        }
    }

    fun pause() {
        if (_state.value.isPlaying) {
            isPaused.set(true)
            try { currentLine?.stop() } catch (_: Exception) {}
            _state.value = _state.value.copy(isPlaying = false)
        }
    }

    fun seekTo(positionMs: Long) {
        val track = _state.value.currentTrack ?: return
        val clamped = positionMs.coerceIn(0L, maxOf(track.durationMs, positionMs).coerceAtLeast(0L))
        val wasPlaying = _state.value.isPlaying
        startPlaybackForCurrent(startMs = clamped, startPaused = !wasPlaying)
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        settings.setVolume(clamped)
        _state.value = _state.value.copy(volume = clamped)
    }

    fun toggleShuffle() {
        synchronized(queueLock) {
            val next = !_state.value.shuffleModeEnabled
            settings.setShuffleDefault(next)
            _state.value = _state.value.copy(shuffleModeEnabled = next)
            if (next && currentIndex in queue.indices) {
                rebuildShuffleOrderLocked(anchorIndex = currentIndex)
            }
            publishQueueMetadataLocked()
        }
    }

    fun cycleRepeatMode() {
        synchronized(queueLock) {
            val next = when (_state.value.repeatMode) {
                DesktopRepeatMode.OFF -> DesktopRepeatMode.ALL
                DesktopRepeatMode.ALL -> DesktopRepeatMode.ONE
                else -> DesktopRepeatMode.OFF
            }
            settings.setRepeatMode(next)
            _state.value = _state.value.copy(repeatMode = next)
            publishQueueMetadataLocked()
        }
    }

    fun skipToNext() {
        val nextIdx = synchronized(queueLock) { resolveNextIndexLocked(allowRepeatOne = false) }
        if (nextIdx != null) {
            synchronized(queueLock) { currentIndex = nextIdx }
            startPlaybackForCurrent(0L)
        } else {
            pause()
        }
    }

    fun skipToPrevious() {
        if (_state.value.currentPositionMs > 3000L) {
            seekTo(0L)
            return
        }
        skipToPreviousDirect()
    }

    fun skipToPreviousDirect() {
        val prevIdx = synchronized(queueLock) { resolvePreviousIndexLocked() }
        if (prevIdx != null) {
            synchronized(queueLock) { currentIndex = prevIdx }
            startPlaybackForCurrent(0L)
        } else {
            seekTo(0L)
        }
    }

    fun playPreviewUrl(streamUrl: String) {
        stopPreview()
        pause()
        val ffmpeg = toolManager.findFfmpeg()
        if (ffmpeg == null) {
            _state.value = _state.value.copy(
                lastError = "ffmpeg is required for audio playback. Install it in Settings -> Downloader Tools."
            )
            return
        }
        val gen = previewGeneration.incrementAndGet()
        _state.value = _state.value.copy(previewPlayingUrl = streamUrl, lastError = null)

        previewThread = thread(name = "QuasarPreview-$gen", isDaemon = true) {
            var proc: Process? = null
            var line: SourceDataLine? = null
            try {
                proc = ProcessBuilder(
                    ffmpeg.absolutePath,
                    "-v", "error",
                    "-i", streamUrl,
                    "-vn",
                    "-f", "s16le",
                    "-acodec", "pcm_s16le",
                    "-ar", sampleRate.toString(),
                    "-ac", channels.toString(),
                    "pipe:1"
                ).start()
                previewProcess = proc

                val info = DataLine.Info(SourceDataLine::class.java, pcmFormat)
                line = (AudioSystem.getLine(info) as SourceDataLine).apply {
                    open(pcmFormat, sampleRate * bytesPerFrame / 4)
                    start()
                }
                previewLine = line

                val buf = ByteArray(8192)
                val input = proc.inputStream
                while (previewGeneration.get() == gen) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    applyVolumeAndGainInPlace(buf, read)
                    line.write(buf, 0, read)
                }
                if (previewGeneration.get() == gen) {
                    line.drain()
                }
            } catch (_: Exception) {
            } finally {
                try { line?.stop(); line?.close() } catch (_: Exception) {}
                try { proc?.destroyForcibly() } catch (_: Exception) {}
                if (previewGeneration.get() == gen) {
                    _state.value = _state.value.copy(previewPlayingUrl = null)
                }
            }
        }
    }

    fun stopPreview() {
        previewGeneration.incrementAndGet()
        try { previewLine?.stop(); previewLine?.close() } catch (_: Exception) {}
        try { previewProcess?.destroyForcibly() } catch (_: Exception) {}
        previewLine = null
        previewProcess = null
        if (_state.value.previewPlayingUrl != null) {
            _state.value = _state.value.copy(previewPlayingUrl = null)
        }
    }

    fun release() {
        stopPreview()
        stopInternal()
    }

    /**
     * Stops any active playback or preview ffmpeg process so the ffmpeg binary can be
     * replaced safely (especially on Windows where running executables are file-locked).
     * Preserves the current queue, track, and timestamp so pressing Play resumes cleanly.
     * Returns true if an active ffmpeg process was stopped.
     */
    fun releaseFfmpegForUpdate(): Boolean {
        val mainProc = currentProcess
        val prevProc = previewProcess
        val mainThread = currentThread
        val prevThread = previewThread
        val wasActive = (mainProc?.isAlive == true) ||
            (prevProc?.isAlive == true) ||
            _state.value.isPlaying ||
            _state.value.previewPlayingUrl != null

        if (!wasActive) return false

        syncPositionNow()
        val savedPos = lastKnownPositionMs
        stopPreview()
        stopInternal()
        _state.value = _state.value.copy(
            isPlaying = false,
            currentPositionMs = savedPos
        )

        // Wait for child ffmpeg processes to fully exit so OS file locks are released
        try { mainProc?.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) {}
        try { prevProc?.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) {}
        try { mainThread?.join(1500L) } catch (_: Exception) {}
        try { prevThread?.join(1500L) } catch (_: Exception) {}
        return true
    }

    private fun stopInternal() {
        playbackGeneration.incrementAndGet()
        isPaused.set(false)
        synchronized(pauseMonitor) { pauseMonitor.notifyAll() }
        try { currentLine?.stop(); currentLine?.flush(); currentLine?.close() } catch (_: Exception) {}
        try { currentProcess?.destroyForcibly() } catch (_: Exception) {}
        currentLine = null
        currentProcess = null
    }

    private fun startPlaybackForCurrent(startMs: Long, startPaused: Boolean = false) {
        stopInternal()
        val track = synchronized(queueLock) {
            publishQueueMetadataLocked()
            queue.getOrNull(currentIndex)
        } ?: return

        val ffmpeg = toolManager.findFfmpeg()
        if (ffmpeg == null) {
            _state.value = _state.value.copy(
                currentTrack = track,
                isPlaying = false,
                currentPositionMs = startMs,
                durationMs = track.durationMs,
                lastError = "ffmpeg is required for desktop audio playback. Click Install Tools in Settings or the top banner."
            )
            return
        }

        val inputFile = File(track.uri)
        if (!inputFile.exists()) {
            _state.value = _state.value.copy(
                currentTrack = track,
                isPlaying = false,
                lastError = "Audio file not found: ${inputFile.name}"
            )
            return
        }

        val gen = playbackGeneration.incrementAndGet()
        isPaused.set(startPaused)
        seekBaseMs.set(startMs)

        _state.value = _state.value.copy(
            currentTrack = track,
            isPlaying = !startPaused,
            currentPositionMs = startMs,
            durationMs = track.durationMs,
            lastError = null
        )

        currentThread = thread(name = "QuasarAudio-$gen", isDaemon = true) {
            var proc: Process? = null
            var line: SourceDataLine? = null
            var reachedEof = false

            try {
                val cmd = mutableListOf(ffmpeg.absolutePath, "-v", "error")
                if (startMs > 0L) {
                    cmd += listOf("-ss", "%.3f".format(java.util.Locale.US, startMs / 1000.0))
                }
                cmd += listOf(
                    "-i", inputFile.absolutePath,
                    "-vn",
                    "-f", "s16le",
                    "-acodec", "pcm_s16le",
                    "-ar", sampleRate.toString(),
                    "-ac", channels.toString(),
                    "pipe:1"
                )

                proc = ProcessBuilder(cmd).start()
                currentProcess = proc

                val info = DataLine.Info(SourceDataLine::class.java, pcmFormat)
                val bufferBytes = sampleRate * bytesPerFrame / 4 // 250ms buffer
                line = (AudioSystem.getLine(info) as SourceDataLine).apply {
                    open(pcmFormat, bufferBytes)
                    if (!startPaused) start()
                }
                currentLine = line

                val buf = ByteArray(8192)
                val input = proc.inputStream
                var framesWritten = 0L
                var lastUiUpdate = 0L

                while (playbackGeneration.get() == gen) {
                    if (isPaused.get()) {
                        synchronized(pauseMonitor) {
                            while (isPaused.get() && playbackGeneration.get() == gen) {
                                try { pauseMonitor.wait(150) } catch (_: InterruptedException) { break }
                            }
                        }
                        if (playbackGeneration.get() != gen) break
                    }

                    val read = input.read(buf)
                    if (read <= 0) {
                        reachedEof = true
                        break
                    }
                    // Ensure whole frames (multiples of 4 bytes)
                    val aligned = read - (read % bytesPerFrame)
                    if (aligned <= 0) continue

                    applyVolumeAndGainInPlace(buf, aligned)
                    line.write(buf, 0, aligned)
                    framesWritten += aligned / bytesPerFrame

                    val now = System.currentTimeMillis()
                    if (now - lastUiUpdate >= 350L && playbackGeneration.get() == gen) {
                        lastUiUpdate = now
                        val playedFrames = line.longFramePosition.coerceAtMost(framesWritten)
                        val posMs = seekBaseMs.get() + (playedFrames * 1000L / sampleRate)
                        lastKnownPositionMs = posMs
                        if (uiPositionUpdatesEnabled) {
                            val dur = maxOf(_state.value.durationMs, posMs)
                            _state.value = _state.value.copy(
                                currentPositionMs = posMs,
                                durationMs = dur
                            )
                        }
                    }
                }

                if (reachedEof && playbackGeneration.get() == gen) {
                    line.drain()
                }
            } catch (e: Exception) {
                if (playbackGeneration.get() == gen) {
                    _state.value = _state.value.copy(
                        isPlaying = false,
                        lastError = "Playback error: ${e.message}"
                    )
                }
            } finally {
                try { line?.stop(); line?.close() } catch (_: Exception) {}
                try { proc?.destroyForcibly() } catch (_: Exception) {}
            }

            if (reachedEof && playbackGeneration.get() == gen) {
                handleTrackEnded()
            }
        }
    }

    private fun handleTrackEnded() {
        // Check Sleep Timer on track completion
        val s = settings.current
        if (s.sleepModeEnabled && s.sleepModeEndTimestamp > 0L &&
            System.currentTimeMillis() >= s.sleepModeEndTimestamp
        ) {
            settings.setSleepMode(false, 0L)
            _state.value = _state.value.copy(isPlaying = false)
            return
        }

        val nextIdx = synchronized(queueLock) { resolveNextIndexLocked(allowRepeatOne = true) }
        if (nextIdx != null) {
            synchronized(queueLock) { currentIndex = nextIdx }
            startPlaybackForCurrent(0L)
        } else {
            _state.value = _state.value.copy(
                isPlaying = false,
                currentPositionMs = _state.value.durationMs
            )
        }
    }

    private fun applyVolumeAndGainInPlace(buf: ByteArray, length: Int) {
        val vol = _state.value.volume.toDouble()
        val s = settings.current
        val balancingGain = if (s.audioBalancingEnabled) {
            val mode = settings.getAudioBalancingMode()
            10.0.pow(mode.gainMb / 2000.0)
        } else {
            1.0
        }
        val combinedGain = vol * balancingGain
        if (kotlin.math.abs(combinedGain - 1.0) < 0.001 && !s.audioBalancingEnabled) return

        var i = 0
        while (i + 1 < length) {
            val lo = buf[i].toInt() and 0xFF
            val hi = buf[i + 1].toInt()
            val sample = (hi shl 8) or lo
            var scaled = (sample / 32768.0) * combinedGain
            if (s.audioBalancingEnabled && kotlin.math.abs(scaled) > 0.85) {
                // Soft limiter to keep boosted audio punchy without harsh digital clipping
                scaled = tanh(scaled)
            }
            val clamped = (scaled * 32767.0).toInt().coerceIn(-32768, 32767)
            buf[i] = (clamped and 0xFF).toByte()
            buf[i + 1] = ((clamped shr 8) and 0xFF).toByte()
            i += 2
        }
    }

    private fun rebuildShuffleOrderLocked(anchorIndex: Int) {
        if (queue.isEmpty()) {
            shuffleOrder.clear()
            return
        }
        val others = queue.indices.filter { it != anchorIndex }.shuffled()
        shuffleOrder = (listOf(anchorIndex) + others).toMutableList()
    }

    private fun resolveNextIndexLocked(allowRepeatOne: Boolean): Int? {
        if (queue.isEmpty() || currentIndex !in queue.indices) return null
        val repeat = _state.value.repeatMode
        if (allowRepeatOne && repeat == DesktopRepeatMode.ONE) return currentIndex

        return if (_state.value.shuffleModeEnabled) {
            if (shuffleOrder.size != queue.size) rebuildShuffleOrderLocked(currentIndex)
            val pos = shuffleOrder.indexOf(currentIndex)
            when {
                pos == -1 -> shuffleOrder.firstOrNull()
                pos + 1 < shuffleOrder.size -> shuffleOrder[pos + 1]
                repeat == DesktopRepeatMode.ALL -> shuffleOrder.firstOrNull()
                else -> null
            }
        } else {
            when {
                currentIndex + 1 < queue.size -> currentIndex + 1
                repeat == DesktopRepeatMode.ALL -> 0
                else -> null
            }
        }
    }

    private fun resolvePreviousIndexLocked(): Int? {
        if (queue.isEmpty() || currentIndex !in queue.indices) return null
        val repeat = _state.value.repeatMode
        return if (_state.value.shuffleModeEnabled) {
            if (shuffleOrder.size != queue.size) rebuildShuffleOrderLocked(currentIndex)
            val pos = shuffleOrder.indexOf(currentIndex)
            when {
                pos > 0 -> shuffleOrder[pos - 1]
                repeat == DesktopRepeatMode.ALL -> shuffleOrder.lastOrNull()
                else -> null
            }
        } else {
            when {
                currentIndex > 0 -> currentIndex - 1
                repeat == DesktopRepeatMode.ALL -> queue.lastIndex
                else -> null
            }
        }
    }

    private fun publishQueueMetadataLocked() {
        val current = queue.getOrNull(currentIndex)
        val next = resolveNextIndexLocked(allowRepeatOne = false)?.let { queue.getOrNull(it) }
        val prev = resolvePreviousIndexLocked()?.let { queue.getOrNull(it) }
        _state.value = _state.value.copy(
            currentTrack = current,
            nextTrack = next,
            previousTrack = prev,
            activePlaylistName = activePlaylistName
        )
    }
}
