package com.hyouka.quasarplayer.desktop

import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.source.MetadataCleaner
import com.hyouka.quasarplayer.source.SearchResult
import com.hyouka.quasarplayer.source.YtDlpProgressParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class DesktopDownloadTask(
    val id: String,
    val title: String,
    /** Normalized 0f..1f progress, or < 0f when indeterminate (resolving/retrying). */
    val progress: Float = -1f,
    val status: String = "Resolving...",
    val fromPlaylistImport: Boolean = false
)

class DesktopDownloader(
    private val libraryRepository: DesktopLibraryRepository,
    private val toolManager: DesktopToolManager
) {
    private val _activeDownloads = MutableStateFlow<List<DesktopDownloadTask>>(emptyList())
    val activeDownloads: StateFlow<List<DesktopDownloadTask>> = _activeDownloads.asStateFlow()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun downloadAudio(
        result: SearchResult,
        fromPlaylistImport: Boolean = false
    ): Result<Track> = withContext(Dispatchers.IO) {
        val safeId = result.id.replace(Regex("[^A-Za-z0-9_-]"), "").take(32)
        // Duplicate check before downloading: reuse existing local track if the same source ID is already in library
        if (safeId.isNotBlank()) {
            val existing = libraryRepository.loadCachedIndex().firstOrNull { track ->
                val matchesId = track.sourceId.equals(result.id, ignoreCase = true) ||
                    track.uri.contains("[$safeId]", ignoreCase = true)
                matchesId && File(track.uri).let { it.isFile && it.length() > 0L }
            }
            if (existing != null) {
                return@withContext Result.success(existing)
            }
        }

        val ytDlp = toolManager.findYtDlp()
            ?: return@withContext Result.failure(IllegalStateException("yt-dlp is not installed. Install it in Settings -> Downloader Tools."))
        val ffmpeg = toolManager.findFfmpeg()
            ?: return@withContext Result.failure(IllegalStateException("ffmpeg is not installed. Install it in Settings -> Downloader Tools."))

        val cleanTitle = MetadataCleaner.cleanTitle(result.title)
        val cleanArtist = MetadataCleaner.cleanChannelName(result.uploader)
        val safeTitle = cleanTitle.replace(Regex("[\\\\/:*?\"<>|\\x00]"), "_").trim().take(120).ifEmpty { "Track" }
        val fileBase = if (safeId.isNotBlank()) "$safeTitle [$safeId]" else safeTitle

        val musicDir = libraryRepository.musicDir
        val outputTemplate = File(musicDir, "$fileBase.%(ext)s").absolutePath

        val taskId = "${result.source.name}:${result.id}:${System.nanoTime()}"
        _activeDownloads.update {
            it + DesktopDownloadTask(
                id = taskId,
                title = cleanTitle,
                progress = -1f,
                status = "Resolving...",
                fromPlaylistImport = fromPlaylistImport
            )
        }

        try {
            var runError = runYtDlpProcess(
                taskId = taskId,
                ytDlp = ytDlp,
                ffmpeg = ffmpeg,
                outputTemplate = outputTemplate,
                webpageUrl = result.webpageUrl,
                expectedDurationMs = result.durationMs,
                embedThumbnail = true
            )
            if (runError != null && runError != "Download timed out") {
                val isThumbnailError = runError.contains("thumbnail", ignoreCase = true) ||
                    runError.contains("EmbedThumbnail", ignoreCase = true)
                updateTask(taskId, -1f, "Retrying...")
                delay(if (isThumbnailError) 500L else 2000L)
                runError = runYtDlpProcess(
                    taskId = taskId,
                    ytDlp = ytDlp,
                    ffmpeg = ffmpeg,
                    outputTemplate = outputTemplate,
                    webpageUrl = result.webpageUrl,
                    expectedDurationMs = result.durationMs,
                    embedThumbnail = !isThumbnailError
                )
            }
            if (runError != null) {
                return@withContext Result.failure(IllegalStateException(runError))
            }

            // Locate the downloaded audio file (ignoring partial or thumbnail artifacts)
            val ignoredExts = setOf("part", "ytdl", "jpg", "jpeg", "png", "webp", "json", "description", "temp")
            val candidates = listOf("opus", "m4a", "webm", "ogg", "mp3").map { ext ->
                File(musicDir, "$fileBase.$ext")
            }
            val finalFile = candidates.firstOrNull { it.exists() && it.length() > 0L }
                ?: musicDir.listFiles()
                    ?.filter {
                        it.isFile &&
                            it.length() > 0L &&
                            it.name.startsWith("$fileBase.") &&
                            it.extension.lowercase() !in ignoredExts
                    }
                    ?.maxByOrNull { it.lastModified() }
                ?: return@withContext Result.failure(IllegalStateException("Downloaded file not found"))

            updateTask(taskId, 0.98f, "Saving metadata...")
            val trackId = DesktopLibraryRepository.generateStableId(finalFile)

            // Download thumbnail if not already embedded/extracted
            val probed = libraryRepository.extractMetadataForFile(finalFile, trackId)
            var artworkPath = probed.artworkPath
            if (artworkPath == null && !result.thumbnailUrl.isNullOrBlank()) {
                val artFile = File(libraryRepository.artworksDir, "$trackId.jpg")
                if (downloadThumbnail(result.thumbnailUrl!!, artFile)) {
                    artworkPath = artFile.absolutePath
                }
            }

            val track = Track(
                id = trackId,
                uri = finalFile.absolutePath,
                title = cleanTitle,
                artist = cleanArtist,
                durationMs = if (probed.durationMs > 0L) probed.durationMs else result.durationMs,
                hasEmbeddedArt = artworkPath != null,
                artworkPath = artworkPath,
                lastModified = finalFile.lastModified(),
                sourceType = result.source.name,
                sourceId = result.id,
                sourceUrl = result.webpageUrl
            )
            libraryRepository.addTrackToIndex(track)
            Result.success(track)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            _activeDownloads.update { list -> list.filterNot { it.id == taskId } }
        }
    }

    /**
     * Runs yt-dlp with a real watchdog timeout so stalled sockets cannot block stdout reading indefinitely.
     * Returns null on success, or an error message on failure.
     */
    private suspend fun runYtDlpProcess(
        taskId: String,
        ytDlp: File,
        ffmpeg: File,
        outputTemplate: String,
        webpageUrl: String,
        expectedDurationMs: Long,
        embedThumbnail: Boolean
    ): String? = coroutineScope {
        val cmd = mutableListOf(
            ytDlp.absolutePath,
            "-f", "251/bestaudio/best",
            "--no-playlist",
            "--no-warnings",
            "--newline",
            "--progress",
            "--force-ipv4",
            "--socket-timeout", "20",
            "--retries", "3",
            "--fragment-retries", "3",
            "--concurrent-fragments", "4",
            "--ffmpeg-location", ffmpeg.parentFile.absolutePath,
            "-x",
            "--audio-format", "opus",
            "--audio-quality", "0",
            "--embed-metadata"
        )
        if (embedThumbnail) {
            cmd.add("--embed-thumbnail")
        }
        cmd.addAll(listOf("-o", outputTemplate, webpageUrl))

        val proc = ProcessBuilder(cmd)
            .redirectErrorStream(true)
            .start()

        val timedOut = AtomicBoolean(false)
        val watchdog = launch {
            delay(5 * 60_000L)
            timedOut.set(true)
            proc.destroyForcibly()
        }

        val lastLines = ArrayDeque<String>()
        var currentProgress = -1f
        try {
            proc.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (lastLines.size >= 15) lastLines.removeFirst()
                    lastLines.addLast(line)

                    val parsed = YtDlpProgressParser.parse(
                        line = line,
                        currentProgress = currentProgress,
                        expectedDurationMs = expectedDurationMs
                    )
                    if (parsed != null) {
                        currentProgress = parsed.progress
                        val displayStatus = if (parsed.statusText.endsWith("%")) {
                            "Downloading... ${parsed.statusText}"
                        } else if (parsed.statusText == "Processing...") {
                            "Processing Opus & metadata..."
                        } else {
                            parsed.statusText
                        }
                        updateTask(taskId, parsed.progress, displayStatus)
                    }
                }
            }
            proc.waitFor(10, TimeUnit.SECONDS)
        } finally {
            watchdog.cancel()
            if (proc.isAlive) {
                proc.destroyForcibly()
            }
        }

        if (timedOut.get()) {
            return@coroutineScope "Download timed out"
        }
        if (proc.exitValue() != 0) {
            return@coroutineScope lastLines.lastOrNull { it.contains("ERROR", ignoreCase = true) }
                ?: lastLines.lastOrNull()
                ?: "yt-dlp exited with code ${proc.exitValue()}"
        }
        null
    }

    private fun updateTask(taskId: String, progress: Float, status: String) {
        _activeDownloads.update { list ->
            list.map { if (it.id == taskId) it.copy(progress = progress, status = status) else it }
        }
    }

    private fun downloadThumbnail(url: String, dest: File): Boolean {
        return try {
            val req = Request.Builder().url(url).build()
            httpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return false
                val bytes = res.body?.bytes() ?: return false
                if (bytes.size < 100) return false
                dest.parentFile?.mkdirs()
                dest.writeBytes(bytes)
                true
            }
        } catch (_: Exception) {
            false
        }
    }
}
