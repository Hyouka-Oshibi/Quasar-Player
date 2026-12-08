package com.hyouka.quasarplayer.desktop

import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.source.MetadataCleaner
import com.hyouka.quasarplayer.source.SearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

data class DesktopDownloadTask(
    val id: String,
    val title: String,
    val progress: Float = 0f,
    val status: String = "Starting..."
)

class DesktopDownloader(
    private val libraryRepository: DesktopLibraryRepository,
    private val toolManager: DesktopToolManager
) {
    private val _activeDownloads = MutableStateFlow<List<DesktopDownloadTask>>(emptyList())
    val activeDownloads: StateFlow<List<DesktopDownloadTask>> = _activeDownloads.asStateFlow()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val progressRegex = Regex("""\[download\]\s+(\d+(?:\.\d+)?)%""")

    suspend fun downloadAudio(result: SearchResult): Result<Track> = withContext(Dispatchers.IO) {
        val ytDlp = toolManager.findYtDlp()
            ?: return@withContext Result.failure(IllegalStateException("yt-dlp is not installed. Install it in Settings -> Downloader Tools."))
        val ffmpeg = toolManager.findFfmpeg()
            ?: return@withContext Result.failure(IllegalStateException("ffmpeg is not installed. Install it in Settings -> Downloader Tools."))

        val cleanTitle = MetadataCleaner.cleanTitle(result.title)
        val cleanArtist = MetadataCleaner.cleanChannelName(result.uploader)
        val safeTitle = cleanTitle.replace(Regex("[\\\\/:*?\"<>|\\x00]"), "_").trim().take(120).ifEmpty { "Track" }
        val safeId = result.id.replace(Regex("[^A-Za-z0-9_-]"), "").take(32)
        val fileBase = if (safeId.isNotBlank()) "$safeTitle [$safeId]" else safeTitle

        val musicDir = libraryRepository.musicDir
        val outputTemplate = File(musicDir, "$fileBase.%(ext)s").absolutePath

        val taskId = "${result.source.name}:${result.id}:${System.nanoTime()}"
        _activeDownloads.update { it + DesktopDownloadTask(taskId, cleanTitle, 0f, "Downloading...") }

        try {
            val cmd = mutableListOf(
                ytDlp.absolutePath,
                "-f", "251/bestaudio/best",
                "--no-playlist",
                "--newline",
                "--ffmpeg-location", ffmpeg.parentFile.absolutePath,
                "-x",
                "--audio-format", "opus",
                "--audio-quality", "0",
                "--embed-metadata",
                "--embed-thumbnail",
                "-o", outputTemplate,
                result.webpageUrl
            )

            val proc = ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .start()

            val lastLines = ArrayDeque<String>()
            proc.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (lastLines.size >= 15) lastLines.removeFirst()
                    lastLines.addLast(line)

                    val m = progressRegex.find(line)
                    if (m != null) {
                        val pct = (m.groupValues[1].toFloatOrNull() ?: 0f) / 100f
                        updateTask(taskId, pct.coerceIn(0f, 0.95f), "Downloading... ${(pct * 100).toInt()}%")
                    } else if (line.contains("[ExtractAudio]") || line.contains("[EmbedThumbnail]")) {
                        updateTask(taskId, 0.96f, "Processing Opus & metadata...")
                    }
                }
            }

            val finished = proc.waitFor(5, TimeUnit.MINUTES)
            if (!finished) {
                proc.destroyForcibly()
                return@withContext Result.failure(IllegalStateException("Download timed out"))
            }
            if (proc.exitValue() != 0) {
                val errLine = lastLines.lastOrNull { it.contains("ERROR", ignoreCase = true) }
                    ?: lastLines.lastOrNull()
                    ?: "yt-dlp exited with code ${proc.exitValue()}"
                return@withContext Result.failure(IllegalStateException(errLine))
            }

            // Locate the downloaded file
            val candidates = listOf("opus", "m4a", "webm", "ogg", "mp3").map { ext ->
                File(musicDir, "$fileBase.$ext")
            }
            val finalFile = candidates.firstOrNull { it.exists() && it.length() > 0L }
                ?: musicDir.listFiles()
                    ?.filter { it.isFile && it.name.startsWith(fileBase) }
                    ?.maxByOrNull { it.lastModified() }
                ?: return@withContext Result.failure(IllegalStateException("Downloaded file not found"))

            val trackId = DesktopLibraryRepository.generateStableId(finalFile)

            // Download thumbnail if not already embedded/extracted
            var artworkPath: String? = null
            val probed = libraryRepository.extractMetadataForFile(finalFile, trackId)
            artworkPath = probed.artworkPath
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
