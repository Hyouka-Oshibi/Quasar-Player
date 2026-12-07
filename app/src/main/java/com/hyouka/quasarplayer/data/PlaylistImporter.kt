package com.hyouka.quasarplayer.data

import com.hyouka.quasarplayer.source.Downloader
import com.hyouka.quasarplayer.source.SourceExtractor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class PlaylistImportProgress(
    val playlistName: String,
    val downloadedCount: Int,
    val totalToDownload: Int,
    val failedCount: Int,
    val matchedCount: Int,
    val currentLabel: String,
    val isFinished: Boolean = false
)

class PlaylistImporter(
    private val libraryRepository: LibraryRepository,
    private val sourceExtractor: SourceExtractor,
    private val downloader: Downloader
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    private val _progress = MutableStateFlow<PlaylistImportProgress?>(null)
    val progress: StateFlow<PlaylistImportProgress?> = _progress.asStateFlow()

    private val _libraryVersion = MutableStateFlow(0L)
    val libraryVersion: StateFlow<Long> = _libraryVersion.asStateFlow()

    fun cancelImport() {
        activeJob?.cancel()
        activeJob = null
        _progress.value = null
    }

    fun dismissProgress() {
        if (_progress.value?.isFinished == true) {
            _progress.value = null
        }
    }

    fun importExistingOnly(playlistName: String, plan: PlaylistImportPlan, onSaved: (Int) -> Unit) {
        scope.launch {
            val cleanName = libraryRepository.sanitizePlaylistName(playlistName)
            val matchedIds = plan.slots
                .filterIsInstance<ImportTrackSlot.Matched>()
                .map { it.existingTrack.id }
                .distinct()
                .toMutableList()
            libraryRepository.savePlaylist(
                Playlist(
                    name = cleanName,
                    created = System.currentTimeMillis(),
                    trackIds = matchedIds,
                    author = plan.author,
                    note = plan.note
                )
            )
            _libraryVersion.value++
            onSaved(matchedIds.size)
        }
    }

    fun startImport(
        playlistName: String,
        plan: PlaylistImportPlan,
        onComplete: ((PlaylistImportProgress) -> Unit)? = null
    ) {
        activeJob?.cancel()
        val cleanName = libraryRepository.sanitizePlaylistName(playlistName)
        val totalToDownload = plan.missingDownloadableCount
        val matchedCount = plan.matchedCount

        activeJob = scope.launch {
            // Track ordered IDs across all slots so original playlist ordering is preserved
            val orderedIds = arrayOfNulls<String>(plan.slots.size)
            plan.slots.forEachIndexed { index, slot ->
                if (slot is ImportTrackSlot.Matched) {
                    orderedIds[index] = slot.existingTrack.id
                }
            }

            fun saveCurrentOrderedPlaylist() {
                val currentIds = orderedIds.filterNotNull().distinct().toMutableList()
                libraryRepository.savePlaylist(
                    Playlist(
                        name = cleanName,
                        created = System.currentTimeMillis(),
                        trackIds = currentIds,
                        author = plan.author,
                        note = plan.note
                    )
                )
                _libraryVersion.value++
            }

            // Save initial playlist immediately with matched tracks
            saveCurrentOrderedPlaylist()

            if (totalToDownload == 0) {
                val done = PlaylistImportProgress(
                    playlistName = cleanName,
                    downloadedCount = 0,
                    totalToDownload = 0,
                    failedCount = 0,
                    matchedCount = matchedCount,
                    currentLabel = "Imported $matchedCount track(s)",
                    isFinished = true
                )
                _progress.value = done
                onComplete?.invoke(done)
                return@launch
            }

            var downloaded = 0
            var failed = 0
            var attempted = 0

            for ((index, slot) in plan.slots.withIndex()) {
                if (slot !is ImportTrackSlot.MissingDownloadable) continue
                attempted++

                val label = when (val item = slot.item) {
                    is SharedTrackItem.YouTube -> "YouTube (${item.videoId})"
                    is SharedTrackItem.SoundCloudId -> "SoundCloud (#${item.trackId})"
                    is SharedTrackItem.DirectUrl -> item.url.substringAfter("://").take(32)
                    is SharedTrackItem.LocalFallback -> item.title
                }

                _progress.value = PlaylistImportProgress(
                    playlistName = cleanName,
                    downloadedCount = downloaded,
                    totalToDownload = totalToDownload,
                    failedCount = failed,
                    matchedCount = matchedCount,
                    currentLabel = "Fetching $attempted/$totalToDownload: $label"
                )

                val searchResult = try {
                    when (val item = slot.item) {
                        is SharedTrackItem.YouTube -> sourceExtractor.resolveYouTubeTrackById(item.videoId)
                        is SharedTrackItem.SoundCloudId -> sourceExtractor.resolveSoundCloudTrackById(item.trackId)
                        is SharedTrackItem.DirectUrl -> sourceExtractor.parseDirectUrl(item.url)
                        is SharedTrackItem.LocalFallback -> null
                    }
                } catch (_: Exception) {
                    null
                }

                if (searchResult == null) {
                    failed++
                    continue
                }

                _progress.value = PlaylistImportProgress(
                    playlistName = cleanName,
                    downloadedCount = downloaded,
                    totalToDownload = totalToDownload,
                    failedCount = failed,
                    matchedCount = matchedCount,
                    currentLabel = "Downloading $attempted/$totalToDownload: ${searchResult.title}"
                )

                val downloadedTrack = try {
                    downloader.downloadAndGetTrack(searchResult)
                } catch (_: Exception) {
                    null
                }

                if (downloadedTrack != null) {
                    orderedIds[index] = downloadedTrack.id
                    downloaded++
                    saveCurrentOrderedPlaylist()
                } else {
                    failed++
                }
            }

            val finalState = PlaylistImportProgress(
                playlistName = cleanName,
                downloadedCount = downloaded,
                totalToDownload = totalToDownload,
                failedCount = failed,
                matchedCount = matchedCount,
                currentLabel = buildString {
                    append("Done: ${matchedCount + downloaded} track(s)")
                    if (failed > 0) append(" ($failed failed)")
                },
                isFinished = true
            )
            _progress.value = finalState
            onComplete?.invoke(finalState)
        }
    }
}
