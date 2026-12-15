package com.hyouka.quasarplayer.source

import android.content.Context
import com.hyouka.quasarplayer.data.LibraryRepository
import com.hyouka.quasarplayer.data.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

enum class DownloadStatus {
    DOWNLOADING, COMPLETED, FAILED
}

data class DownloadTask(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val progress: Float = -1f,
    val status: DownloadStatus = DownloadStatus.DOWNLOADING,
    val statusText: String = "",
    val fromPlaylistImport: Boolean = false
)

/**
 * Bare edition stub: contains no yt-dlp, Python, or online download functionality.
 */
class Downloader(
    private val context: Context,
    private val libraryRepository: LibraryRepository,
    private val sourceExtractor: SourceExtractor,
    private val settingsRepository: com.hyouka.quasarplayer.ui.settings.SettingsRepository
) {
    private val _activeDownloads = MutableStateFlow<List<DownloadTask>>(emptyList())
    val activeDownloads: StateFlow<List<DownloadTask>> = _activeDownloads.asStateFlow()

    fun enqueueDownload(searchResult: SearchResult, onComplete: ((Boolean) -> Unit)? = null) {
        onComplete?.invoke(false)
    }

    suspend fun download(searchResult: SearchResult): Boolean = false

    suspend fun downloadAndGetTrack(searchResult: SearchResult, fromPlaylistImport: Boolean = false): Track? = null

    suspend fun download(streamInfo: StreamInfo): Boolean = false

    fun setBatchImportNotification(title: String, text: String, progressPercent: Int) {}

    fun clearBatchImportNotification() {}
}
