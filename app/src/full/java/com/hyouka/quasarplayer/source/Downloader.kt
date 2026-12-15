package com.hyouka.quasarplayer.source

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import com.hyouka.quasarplayer.data.LibraryRepository
import com.hyouka.quasarplayer.data.Track
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class DownloadStatus {
    DOWNLOADING, COMPLETED, FAILED
}

data class DownloadTask(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    /** Normalized 0f..1f progress, or < 0f when indeterminate (queued/resolving). */
    val progress: Float = -1f,
    val status: DownloadStatus = DownloadStatus.DOWNLOADING,
    val statusText: String = "Queued...",
    val fromPlaylistImport: Boolean = false
)

class Downloader(
    private val context: Context,
    private val libraryRepository: LibraryRepository,
    private val sourceExtractor: SourceExtractor,
    private val settingsRepository: com.hyouka.quasarplayer.ui.settings.SettingsRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Cap concurrent Python/QuickJS/ffmpeg subprocesses so tapping multiple tracks
    // doesn't starve CPU/RAM and cause socket timeouts.
    private val downloadSemaphore = Semaphore(2)

    // Optional active batch import state so the foreground service stays alive between tracks
    @Volatile
    private var batchImportTitle: String? = null
    @Volatile
    private var batchImportText: String = ""
    @Volatile
    private var batchImportProgress: Int = -1

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val artworkDir = File(context.filesDir, "artworks").apply { mkdirs() }

    private val _activeDownloads = MutableStateFlow<List<DownloadTask>>(emptyList())
    val activeDownloads: StateFlow<List<DownloadTask>> = _activeDownloads.asStateFlow()

    fun enqueueDownload(searchResult: SearchResult, onComplete: ((Boolean) -> Unit)? = null) {
        scope.launch {
            val success = download(searchResult)
            withContext(Dispatchers.Main) {
                onComplete?.invoke(success)
            }
        }
    }

    suspend fun download(searchResult: SearchResult): Boolean = downloadAndGetTrack(searchResult) != null

    suspend fun downloadAndGetTrack(
        searchResult: SearchResult,
        fromPlaylistImport: Boolean = false
    ): Track? = withContext(Dispatchers.IO) {
        val safeId = searchResult.id.replace(Regex("[^A-Za-z0-9_-]"), "").take(32)
        // Duplicate check before downloading: reuse existing local track if the same source ID is already in library
        if (safeId.isNotBlank()) {
            val existing = libraryRepository.loadCachedIndex().firstOrNull { track ->
                track.sourceId.equals(searchResult.id, ignoreCase = true) ||
                    track.uri.contains("[$safeId]", ignoreCase = true)
            }
            if (existing != null) {
                return@withContext existing
            }
        }

        val taskId = UUID.randomUUID().toString()
        val initialTask = DownloadTask(
            id = taskId,
            title = searchResult.title,
            progress = -1f,
            status = DownloadStatus.DOWNLOADING,
            statusText = "Queued...",
            fromPlaylistImport = fromPlaylistImport
        )

        _activeDownloads.update { it + initialTask }
        syncForegroundService(force = true)

        try {
            downloadInternal(
                taskId = taskId,
                sourceId = searchResult.id,
                webpageUrl = searchResult.webpageUrl,
                initialTitle = searchResult.title,
                initialArtist = searchResult.uploader,
                initialDurationMs = searchResult.durationMs,
                thumbnailUrl = searchResult.thumbnailUrl
            )
        } catch (e: CancellationException) {
            _activeDownloads.update { list -> list.filterNot { it.id == taskId } }
            syncForegroundService(force = true)
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            markFailedAndScheduleRemoval(taskId)
            null
        }
    }

    suspend fun download(streamInfo: StreamInfo): Boolean = withContext(Dispatchers.IO) {
        val taskId = UUID.randomUUID().toString()
        val initialTask = DownloadTask(
            id = taskId,
            title = streamInfo.title,
            progress = -1f,
            status = DownloadStatus.DOWNLOADING,
            statusText = "Queued..."
        )

        _activeDownloads.update { it + initialTask }
        syncForegroundService(force = true)

        try {
            downloadInternal(
                taskId = taskId,
                sourceId = streamInfo.id,
                webpageUrl = streamInfo.webpageUrl,
                initialTitle = streamInfo.title,
                initialArtist = streamInfo.uploader,
                initialDurationMs = streamInfo.durationMs,
                thumbnailUrl = streamInfo.thumbnailUrl
            ) != null
        } catch (e: CancellationException) {
            _activeDownloads.update { list -> list.filterNot { it.id == taskId } }
            syncForegroundService(force = true)
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            markFailedAndScheduleRemoval(taskId)
            false
        }
    }

    fun setBatchImportNotification(title: String, text: String, progressPercent: Int) {
        batchImportTitle = title
        batchImportText = text
        batchImportProgress = progressPercent
        syncForegroundService(force = true)
    }

    fun clearBatchImportNotification() {
        batchImportTitle = null
        batchImportText = ""
        batchImportProgress = -1
        syncForegroundService(force = true)
    }

    private suspend fun downloadInternal(
        taskId: String,
        sourceId: String,
        webpageUrl: String,
        initialTitle: String,
        initialArtist: String?,
        initialDurationMs: Long,
        thumbnailUrl: String?
    ): Track? {
        val tempBaseName = "temp_${UUID.randomUUID()}"
        val outputTemplate = File(context.cacheDir, "$tempBaseName.%(ext)s").absolutePath
        var localArtworkFile: File? = null
        var jpegBytes: ByteArray? = null

        try {
            downloadSemaphore.withPermit {
                updateTaskProgress(taskId, -1f, "Resolving...")

                var currentProgress = -1f
                var lastErrorLine: String? = null

                suspend fun executeYtDlp(procId: String, embedThumbnail: Boolean) = coroutineScope {
                    val ytdlReq = YoutubeDLRequest(webpageUrl).apply {
                        addOption("-f", "251/bestaudio/best")
                        addOption("-x")
                        addOption("--audio-format", "opus")
                        addOption("-o", outputTemplate)
                        addOption("--no-playlist")
                        addOption("--no-warnings")
                        addOption("--newline")
                        addOption("--progress")
                        addOption("--force-ipv4")
                        addOption("--socket-timeout", "20")
                        addOption("--retries", "3")
                        addOption("--fragment-retries", "3")
                        addOption("--concurrent-fragments", "4")
                        addOption("--embed-metadata")
                        if (embedThumbnail) {
                            addOption("--embed-thumbnail")
                        }
                    }

                    val timedOut = AtomicBoolean(false)
                    val watchdog = launch {
                        delay(4 * 60_000L)
                        timedOut.set(true)
                        runCatching { YoutubeDL.getInstance().destroyProcessById(procId) }
                    }

                    try {
                        YoutubeDL.getInstance().execute(
                            request = ytdlReq,
                            processId = procId,
                            redirectErrorStream = true
                        ) { progress, _, line ->
                            if (line.contains("ERROR:", ignoreCase = true)) {
                                lastErrorLine = line.trim()
                            }
                            val parsed = YtDlpProgressParser.parse(
                                line = line,
                                currentProgress = currentProgress,
                                fallbackPercent = progress,
                                expectedDurationMs = initialDurationMs
                            )
                            if (parsed != null) {
                                currentProgress = parsed.progress
                                updateTaskProgress(taskId, parsed.progress, parsed.statusText)
                            }
                        }
                        if (timedOut.get()) {
                            throw IllegalStateException("Download timed out")
                        }
                    } catch (e: CancellationException) {
                        runCatching { YoutubeDL.getInstance().destroyProcessById(procId) }
                        throw e
                    } finally {
                        watchdog.cancel()
                    }
                }

                try {
                    executeYtDlp(procId = "${taskId}_1", embedThumbnail = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (firstErr: Exception) {
                    val errText = listOfNotNull(firstErr.message, lastErrorLine).joinToString(" ")
                    val isThumbnailError = errText.contains("thumbnail", ignoreCase = true) ||
                        errText.contains("EmbedThumbnail", ignoreCase = true)
                    // Automatic single retry after brief backoff for transient network/YouTube glitches
                    cleanupTempFiles(tempBaseName)
                    currentProgress = -1f
                    lastErrorLine = null
                    updateTaskProgress(taskId, -1f, "Retrying...")
                    delay(if (isThumbnailError) 500L else 2000L)
                    executeYtDlp(procId = "${taskId}_2", embedThumbnail = !isThumbnailError)
                }
            }

            val ignoredExts = setOf("part", "ytdl", "jpg", "jpeg", "png", "webp", "json", "description", "temp")
            val preferredOpus = File(context.cacheDir, "$tempBaseName.opus")
            val downloadedTempFile = if (preferredOpus.exists() && preferredOpus.length() > 0L) {
                preferredOpus
            } else {
                context.cacheDir.listFiles { f ->
                    f.isFile &&
                        f.length() > 0L &&
                        f.name.startsWith("$tempBaseName.") &&
                        f.extension.lowercase() !in ignoredExts
                }?.maxByOrNull { it.length() }
            }

            if (downloadedTempFile == null || !downloadedTempFile.exists()) {
                markFailedAndScheduleRemoval(taskId)
                return null
            }

            updateTaskProgress(taskId, 0.98f, "Saving...")

            // Probe local file once for missing duration/title/artist and already-embedded artwork
            var finalTitle = initialTitle
            var finalArtist = initialArtist
            var finalDurationMs = initialDurationMs
            var embeddedPictureBytes: ByteArray? = null

            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(downloadedTempFile.absolutePath)
                if (finalDurationMs <= 0L) {
                    finalDurationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()
                        ?.coerceAtLeast(0L)
                        ?: 0L
                }
                val isGenericTitle = finalTitle.isBlank() ||
                    finalTitle.equals("YouTube Video", ignoreCase = true) ||
                    finalTitle.equals("SoundCloud Track", ignoreCase = true)
                if (isGenericTitle) {
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { finalTitle = MetadataCleaner.cleanTitle(it) }
                }
                val isGenericArtist = finalArtist.isNullOrBlank() ||
                    finalArtist.equals("YouTube", ignoreCase = true) ||
                    finalArtist.equals("SoundCloud", ignoreCase = true) ||
                    finalArtist.equals("Unknown Artist", ignoreCase = true)
                if (isGenericArtist) {
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { finalArtist = MetadataCleaner.cleanChannelName(it) }
                }
                embeddedPictureBytes = retriever.embeddedPicture
            } catch (_: Exception) {
            } finally {
                runCatching { retriever.release() }
            }

            // Prefer embedded artwork already fetched by yt-dlp; fall back to HTTP fetch only if missing
            if (embeddedPictureBytes != null && embeddedPictureBytes.isNotEmpty()) {
                try {
                    val bitmap = BitmapFactory.decodeByteArray(embeddedPictureBytes, 0, embeddedPictureBytes.size)
                    if (bitmap != null) {
                        val baos = ByteArrayOutputStream()
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, baos)
                        jpegBytes = baos.toByteArray()
                        val artFile = File(artworkDir, "${UUID.randomUUID()}.jpg")
                        FileOutputStream(artFile).use { artFos ->
                            artFos.write(jpegBytes)
                            artFos.flush()
                        }
                        localArtworkFile = artFile
                    }
                } catch (_: Exception) {}
            }

            if (localArtworkFile == null) {
                val candidateUrls = mutableListOf<String>()
                if (!thumbnailUrl.isNullOrBlank()) {
                    candidateUrls.add(thumbnailUrl)
                }
                val ytMatch = Regex("(?:v=|\\/|shorts\\/)([A-Za-z0-9_-]{11})").find(webpageUrl)
                if (ytMatch != null) {
                    val videoId = ytMatch.groupValues[1]
                    candidateUrls.add("https://i.ytimg.com/vi/$videoId/maxresdefault.jpg")
                    candidateUrls.add("https://i.ytimg.com/vi/$videoId/hqdefault.jpg")
                    candidateUrls.add("https://i.ytimg.com/vi/$videoId/sddefault.jpg")
                    candidateUrls.add("https://i.ytimg.com/vi/$videoId/mqdefault.jpg")
                }

                for (thumbUrl in candidateUrls.distinct()) {
                    try {
                        val imgReq = Request.Builder()
                            .url(thumbUrl)
                            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                            .build()
                        client.newCall(imgReq).execute().use { imgResp ->
                            if (imgResp.isSuccessful && imgResp.body != null) {
                                val rawBytes = imgResp.body!!.bytes()
                                val bitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
                                if (bitmap != null) {
                                    val baos = ByteArrayOutputStream()
                                    bitmap.compress(Bitmap.CompressFormat.JPEG, 90, baos)
                                    jpegBytes = baos.toByteArray()

                                    val artFile = File(artworkDir, "${UUID.randomUUID()}.jpg")
                                    FileOutputStream(artFile).use { artFos ->
                                        artFos.write(jpegBytes)
                                        artFos.flush()
                                    }
                                    localArtworkFile = artFile
                                    return@use
                                }
                            }
                        }
                        if (localArtworkFile != null) break
                    } catch (_: Exception) {}
                }
            }

            val ext = downloadedTempFile.extension.lowercase().ifBlank { "opus" }
            if (ext == "mp3" || ext == "m4a" || ext == "mp4") {
                Id3TagWriter.embedId3Tags(
                    mp3File = downloadedTempFile,
                    title = finalTitle,
                    artist = finalArtist,
                    imageBytes = jpegBytes,
                    mimeType = "image/jpeg"
                )
            }

            var sanitizedTitle = finalTitle.replace(Regex("[\\\\/:*?\"<>|\\x00]"), "_").trim()
            if (sanitizedTitle.isBlank()) sanitizedTitle = "Unknown Track"

            val mimeType = when (ext) {
                "opus" -> "audio/opus"
                "m4a" -> "audio/mp4"
                "mp3" -> "audio/mpeg"
                "ogg" -> "audio/ogg"
                "webm" -> "audio/webm"
                else -> "audio/*"
            }

            val root = libraryRepository.getMusicDirDocument()
            val fileName = "$sanitizedTitle [$sourceId].$ext"
            var targetDocFile = root?.findFile(fileName)
            if (targetDocFile == null) {
                targetDocFile = root?.createFile(mimeType, fileName)
            }

            if (targetDocFile != null) {
                val outStream = try {
                    context.contentResolver.openOutputStream(targetDocFile.uri, "wt")
                } catch (_: Exception) {
                    context.contentResolver.openOutputStream(targetDocFile.uri, "w")
                }
                if (outStream == null) {
                    markFailedAndScheduleRemoval(taskId)
                    return null
                }
                outStream.use { out ->
                    downloadedTempFile.inputStream().use { input ->
                        input.copyTo(out)
                    }
                }
            } else {
                markFailedAndScheduleRemoval(taskId)
                return null
            }

            val actualFileName = targetDocFile.name ?: fileName
            val fileUri = targetDocFile.uri.toString()
            val targetPath = if (!libraryRepository.currentMusicFolder.startsWith("content://")) {
                val pFile = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "QuasarPlayer/$actualFileName")
                if (pFile.exists()) {
                    MediaScannerConnection.scanFile(context, arrayOf(pFile.absolutePath), null) { _, _ -> }
                }
                pFile.absolutePath
            } else {
                actualFileName
            }

            val detectedSourceType = if (webpageUrl.contains("soundcloud.com", ignoreCase = true)) {
                SourceType.SOUNDCLOUD.name
            } else {
                SourceType.YOUTUBE.name
            }

            val newTrack = Track(
                id = libraryRepository.generateStableId(if (libraryRepository.currentMusicFolder.startsWith("content://")) actualFileName else targetPath),
                uri = fileUri,
                title = finalTitle,
                artist = finalArtist ?: "Unknown Artist",
                durationMs = finalDurationMs,
                hasEmbeddedArt = jpegBytes != null,
                artworkPath = localArtworkFile?.absolutePath,
                lastModified = System.currentTimeMillis(),
                sourceType = detectedSourceType,
                sourceId = sourceId,
                sourceUrl = webpageUrl
            )
            libraryRepository.addTrackToIndex(newTrack)

            updateTaskStatus(taskId, DownloadStatus.COMPLETED, 1f, "Done")
            scheduleTaskRemoval(taskId)
            return newTrack
        } catch (e: CancellationException) {
            _activeDownloads.update { list -> list.filterNot { it.id == taskId } }
            syncForegroundService(force = true)
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            markFailedAndScheduleRemoval(taskId)
            return null
        } finally {
            cleanupTempFiles(tempBaseName)
        }
    }

    private fun syncForegroundService(force: Boolean = false) {
        val active = _activeDownloads.value.filter { it.status == DownloadStatus.DOWNLOADING }
        val batchTitle = batchImportTitle
        if (batchTitle != null) {
            val currentTask = active.firstOrNull()
            val detailText = if (currentTask != null) {
                "${currentTask.title} • ${currentTask.statusText}"
            } else {
                batchImportText
            }
            DownloadForegroundService.startOrUpdate(
                context = context,
                title = batchTitle,
                text = detailText,
                progressPercent = batchImportProgress,
                force = force
            )
            return
        }

        if (active.isEmpty()) {
            DownloadForegroundService.stop(context)
            return
        }

        val primary = active.first()
        val title = if (active.size == 1) {
            "Downloading: ${primary.title}"
        } else {
            "Downloading ${active.size} tracks"
        }
        val text = if (active.size == 1) {
            primary.statusText
        } else {
            "${primary.title} • ${primary.statusText}"
        }
        val pct = if (primary.progress < 0f) -1 else (primary.progress * 100f).toInt().coerceIn(0, 100)
        DownloadForegroundService.startOrUpdate(
            context = context,
            title = title,
            text = text,
            progressPercent = pct,
            force = force
        )
    }

    private fun cleanupTempFiles(tempBaseName: String) {
        context.cacheDir.listFiles { f ->
            f.isFile && f.name.startsWith(tempBaseName)
        }?.forEach { runCatching { it.delete() } }
    }

    private fun markFailedAndScheduleRemoval(taskId: String) {
        updateTaskStatus(taskId, DownloadStatus.FAILED, 0f, "Failed")
        scheduleTaskRemoval(taskId)
    }

    private fun scheduleTaskRemoval(taskId: String) {
        scope.launch {
            delay(3000L)
            _activeDownloads.update { list -> list.filterNot { it.id == taskId } }
            syncForegroundService(force = true)
        }
    }

    private fun updateTaskProgress(taskId: String, progress: Float, statusText: String) {
        _activeDownloads.update { list ->
            list.map { if (it.id == taskId) it.copy(progress = progress, statusText = statusText) else it }
        }
        syncForegroundService()
    }

    private fun updateTaskStatus(taskId: String, status: DownloadStatus, progress: Float, statusText: String) {
        _activeDownloads.update { list ->
            list.map { if (it.id == taskId) it.copy(status = status, progress = progress, statusText = statusText) else it }
        }
        syncForegroundService(force = true)
    }
}
