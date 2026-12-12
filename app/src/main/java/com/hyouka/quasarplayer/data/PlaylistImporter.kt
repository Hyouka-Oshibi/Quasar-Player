package com.hyouka.quasarplayer.data

import com.hyouka.quasarplayer.source.Downloader
import com.hyouka.quasarplayer.source.SourceExtractor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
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
    val isFinished: Boolean = false,
    val importedEntries: List<ImportedTrackEntry> = emptyList(),
    val failedEntries: List<FailedImportEntry> = emptyList(),
    val skippedLocalEntries: List<LocalOnlySkippedEntry> = emptyList()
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

    // Preserved context so retrying failed items restores exact original playlist positions
    private var lastCleanName: String = ""
    private var lastAuthor: String? = null
    private var lastNote: String? = null
    private var lastOrderedIds: Array<String?> = emptyArray()

    fun cancelImport() {
        activeJob?.cancel()
        activeJob = null
        downloader.clearBatchImportNotification()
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

        val orderedIds = arrayOfNulls<String>(plan.slots.size)
        val imported = mutableListOf<ImportedTrackEntry>()
        val skippedLocal = mutableListOf<LocalOnlySkippedEntry>()

        plan.slots.forEachIndexed { index, slot ->
            when (slot) {
                is ImportTrackSlot.Matched -> {
                    orderedIds[index] = slot.existingTrack.id
                    imported.add(
                        ImportedTrackEntry(
                            slotIndex = index,
                            trackId = slot.existingTrack.id,
                            title = slot.existingTrack.title,
                            artist = slot.existingTrack.artist,
                            wasAlreadyLocal = true
                        )
                    )
                }
                is ImportTrackSlot.MissingLocalOnly -> {
                    skippedLocal.add(
                        LocalOnlySkippedEntry(
                            slotIndex = index,
                            title = slot.item.title,
                            artist = slot.item.artist
                        )
                    )
                }
                is ImportTrackSlot.MissingDownloadable -> {}
            }
        }

        lastCleanName = cleanName
        lastAuthor = plan.author
        lastNote = plan.note
        lastOrderedIds = orderedIds

        val targets = plan.slots.mapIndexedNotNull { idx, slot ->
            if (slot is ImportTrackSlot.MissingDownloadable) idx to slot.item else null
        }

        if (totalToDownload == 0) {
            scope.launch {
                saveCurrentOrderedPlaylist()
                val done = PlaylistImportProgress(
                    playlistName = cleanName,
                    downloadedCount = 0,
                    totalToDownload = 0,
                    failedCount = 0,
                    matchedCount = matchedCount,
                    currentLabel = "Imported ${imported.size} track(s) • Tap to view",
                    isFinished = true,
                    importedEntries = imported.sortedBy { it.slotIndex },
                    failedEntries = emptyList(),
                    skippedLocalEntries = skippedLocal
                )
                _progress.value = done
                onComplete?.invoke(done)
            }
            return
        }

        runDownloadBatch(
            targets = targets,
            existingImported = imported,
            remainingFailedOutsideBatch = emptyList(),
            skippedLocal = skippedLocal,
            matchedCount = matchedCount,
            onComplete = onComplete
        )
    }

    fun retryAllFailed() {
        val cur = _progress.value ?: return
        if (!cur.isFinished || cur.failedEntries.isEmpty()) return
        val targets = cur.failedEntries.map { it.slotIndex to it.item }
        runDownloadBatch(
            targets = targets,
            existingImported = cur.importedEntries,
            remainingFailedOutsideBatch = emptyList(),
            skippedLocal = cur.skippedLocalEntries,
            matchedCount = cur.matchedCount,
            onComplete = null
        )
    }

    fun retrySingleFailed(entry: FailedImportEntry) {
        val cur = _progress.value ?: return
        if (!cur.isFinished) return
        val others = cur.failedEntries.filterNot { it.slotIndex == entry.slotIndex }
        runDownloadBatch(
            targets = listOf(entry.slotIndex to entry.item),
            existingImported = cur.importedEntries,
            remainingFailedOutsideBatch = others,
            skippedLocal = cur.skippedLocalEntries,
            matchedCount = cur.matchedCount,
            onComplete = null
        )
    }

    private fun runDownloadBatch(
        targets: List<Pair<Int, SharedTrackItem>>,
        existingImported: List<ImportedTrackEntry>,
        remainingFailedOutsideBatch: List<FailedImportEntry>,
        skippedLocal: List<LocalOnlySkippedEntry>,
        matchedCount: Int,
        onComplete: ((PlaylistImportProgress) -> Unit)?
    ) {
        activeJob?.cancel()
        val cleanName = lastCleanName

        activeJob = scope.launch {
            try {
                saveCurrentOrderedPlaylist()

                val imported = existingImported.toMutableList()
                val failed = remainingFailedOutsideBatch.toMutableList()
                var downloaded = 0
                var attempted = 0

                for ((index, item) in targets) {
                    attempted++
                    val label = describeItem(item)
                    val batchPct = if (targets.isNotEmpty()) ((attempted - 1) * 100 / targets.size).coerceIn(0, 99) else -1
                    downloader.setBatchImportNotification(
                        title = "Importing '$cleanName' ($attempted/${targets.size})",
                        text = "Fetching: $label",
                        progressPercent = batchPct
                    )

                    _progress.value = PlaylistImportProgress(
                        playlistName = cleanName,
                        downloadedCount = downloaded,
                        totalToDownload = targets.size,
                        failedCount = failed.size,
                        matchedCount = matchedCount,
                        currentLabel = "Fetching $attempted/${targets.size}: $label",
                        isFinished = false,
                        importedEntries = imported.sortedBy { it.slotIndex },
                        failedEntries = failed.sortedBy { it.slotIndex },
                        skippedLocalEntries = skippedLocal
                    )

                    val searchResult = try {
                        when (item) {
                            is SharedTrackItem.YouTube -> sourceExtractor.resolveYouTubeTrackById(item.videoId)
                            is SharedTrackItem.SoundCloudId -> sourceExtractor.resolveSoundCloudTrackById(item.trackId)
                            is SharedTrackItem.DirectUrl -> sourceExtractor.parseDirectUrl(item.url)
                            is SharedTrackItem.SearchQuery -> sourceExtractor.resolveSearchQuery(item.title, item.artist, item.durationSec)
                            is SharedTrackItem.LocalFallback -> null
                        }
                    } catch (_: Exception) {
                        null
                    }

                    if (searchResult == null) {
                        failed.add(
                            FailedImportEntry(
                                slotIndex = index,
                                item = item,
                                displayTitle = label,
                                reason = "Could not resolve track info"
                            )
                        )
                        continue
                    }

                    downloader.setBatchImportNotification(
                        title = "Importing '$cleanName' ($attempted/${targets.size})",
                        text = searchResult.title,
                        progressPercent = batchPct
                    )

                    _progress.value = PlaylistImportProgress(
                        playlistName = cleanName,
                        downloadedCount = downloaded,
                        totalToDownload = targets.size,
                        failedCount = failed.size,
                        matchedCount = matchedCount,
                        currentLabel = "Downloading $attempted/${targets.size}: ${searchResult.title}",
                        isFinished = false,
                        importedEntries = imported.sortedBy { it.slotIndex },
                        failedEntries = failed.sortedBy { it.slotIndex },
                        skippedLocalEntries = skippedLocal
                    )

                    val downloadedTrack = try {
                        downloader.downloadAndGetTrack(searchResult)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (downloadedTrack != null) {
                        if (index in lastOrderedIds.indices) {
                            lastOrderedIds[index] = downloadedTrack.id
                        }
                        imported.removeAll { it.slotIndex == index }
                        imported.add(
                            ImportedTrackEntry(
                                slotIndex = index,
                                trackId = downloadedTrack.id,
                                title = downloadedTrack.title,
                                artist = downloadedTrack.artist,
                                wasAlreadyLocal = false
                            )
                        )
                        downloaded++
                        saveCurrentOrderedPlaylist()
                    } else {
                        failed.add(
                            FailedImportEntry(
                                slotIndex = index,
                                item = item,
                                displayTitle = searchResult.title,
                                reason = "Download failed"
                            )
                        )
                    }

                    // Gentle pacing between tracks to avoid burst rate-limiting on large playlists
                    if (attempted < targets.size) {
                        delay(300L)
                    }
                }

                val sortedImported = imported.sortedBy { it.slotIndex }
                val sortedFailed = failed.sortedBy { it.slotIndex }
                val summary = buildString {
                    append("${sortedImported.size} ready")
                    if (sortedFailed.isNotEmpty()) append(", ${sortedFailed.size} failed")
                    if (skippedLocal.isNotEmpty()) append(", ${skippedLocal.size} local-only")
                    append(" • Tap for details")
                }

                val finalProgress = PlaylistImportProgress(
                    playlistName = cleanName,
                    downloadedCount = downloaded,
                    totalToDownload = targets.size,
                    failedCount = sortedFailed.size,
                    matchedCount = matchedCount,
                    currentLabel = summary,
                    isFinished = true,
                    importedEntries = sortedImported,
                    failedEntries = sortedFailed,
                    skippedLocalEntries = skippedLocal
                )
                _progress.value = finalProgress
                onComplete?.invoke(finalProgress)
            } finally {
                downloader.clearBatchImportNotification()
            }
        }
    }

    private fun saveCurrentOrderedPlaylist() {
        val currentIds = lastOrderedIds.filterNotNull().distinct().toMutableList()
        libraryRepository.savePlaylist(
            Playlist(
                name = lastCleanName,
                created = System.currentTimeMillis(),
                trackIds = currentIds,
                author = lastAuthor,
                note = lastNote
            )
        )
        _libraryVersion.value++
    }

    private fun describeItem(item: SharedTrackItem): String = when (item) {
        is SharedTrackItem.YouTube -> "YouTube (${item.videoId})"
        is SharedTrackItem.SoundCloudId -> "SoundCloud (#${item.trackId})"
        is SharedTrackItem.DirectUrl -> item.url.substringAfter("://").take(38)
        is SharedTrackItem.SearchQuery -> if (!item.artist.isNullOrBlank()) "${item.title} — ${item.artist}" else item.title
        is SharedTrackItem.LocalFallback -> item.title
    }
}
