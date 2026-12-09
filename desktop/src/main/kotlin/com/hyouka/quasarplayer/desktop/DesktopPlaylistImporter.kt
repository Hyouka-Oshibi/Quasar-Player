package com.hyouka.quasarplayer.desktop

import com.hyouka.quasarplayer.data.FailedImportEntry
import com.hyouka.quasarplayer.data.ImportTrackSlot
import com.hyouka.quasarplayer.data.ImportedTrackEntry
import com.hyouka.quasarplayer.data.LocalOnlySkippedEntry
import com.hyouka.quasarplayer.data.Playlist
import com.hyouka.quasarplayer.data.PlaylistImportPlan
import com.hyouka.quasarplayer.data.SharedTrackItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class DesktopImportState(
    val isImporting: Boolean = false,
    val playlistName: String = "",
    val totalSlots: Int = 0,
    val completedDownloads: Int = 0,
    val totalDownloads: Int = 0,
    val failedDownloads: Int = 0,
    val currentTitle: String? = null,
    val summaryMessage: String? = null,
    val importedEntries: List<ImportedTrackEntry> = emptyList(),
    val failedEntries: List<FailedImportEntry> = emptyList(),
    val skippedLocalEntries: List<LocalOnlySkippedEntry> = emptyList()
) {
    val hasReport: Boolean
        get() = !isImporting && (!summaryMessage.isNullOrBlank() || importedEntries.isNotEmpty() || failedEntries.isNotEmpty())
}

class DesktopPlaylistImporter(
    private val libraryRepository: DesktopLibraryRepository,
    private val sourceExtractor: DesktopSourceExtractor,
    private val downloader: DesktopDownloader,
    private val onLibraryChanged: () -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var currentJob: Job? = null

    private val _state = MutableStateFlow(DesktopImportState())
    val state: StateFlow<DesktopImportState> = _state.asStateFlow()

    // Preserved context for in-place ordered retries
    private var lastPlaylistName: String = ""
    private var lastAuthor: String? = null
    private var lastNote: String? = null
    private var lastOrderedIds: Array<String?> = emptyArray()

    fun dismissSummary() {
        if (!_state.value.isImporting) {
            _state.value = DesktopImportState()
        }
    }

    fun startImport(plan: PlaylistImportPlan, targetPlaylistName: String) {
        currentJob?.cancel()
        val finalName = libraryRepository.generateUniquePlaylistName(targetPlaylistName)
        val totalDownloads = plan.missingDownloadableCount

        val resolvedIds = arrayOfNulls<String>(plan.slots.size)
        val imported = mutableListOf<ImportedTrackEntry>()
        val skippedLocal = mutableListOf<LocalOnlySkippedEntry>()

        plan.slots.forEachIndexed { idx, slot ->
            when (slot) {
                is ImportTrackSlot.Matched -> {
                    resolvedIds[idx] = slot.existingTrack.id
                    imported.add(
                        ImportedTrackEntry(
                            slotIndex = idx,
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
                            slotIndex = idx,
                            title = slot.item.title,
                            artist = slot.item.artist
                        )
                    )
                }
                is ImportTrackSlot.MissingDownloadable -> {}
            }
        }

        lastPlaylistName = finalName
        lastAuthor = plan.author
        lastNote = plan.note
        lastOrderedIds = resolvedIds

        saveOrderedPlaylist()

        if (totalDownloads == 0) {
            _state.value = DesktopImportState(
                isImporting = false,
                playlistName = finalName,
                totalSlots = plan.slots.size,
                summaryMessage = buildSummary(finalName, imported.size, 0, skippedLocal.size),
                importedEntries = imported.sortedBy { it.slotIndex },
                failedEntries = emptyList(),
                skippedLocalEntries = skippedLocal
            )
            return
        }

        val toFetch = plan.slots.mapIndexedNotNull { idx, slot ->
            if (slot is ImportTrackSlot.MissingDownloadable) idx to slot.item else null
        }

        runDownloadBatch(
            targets = toFetch,
            existingImported = imported,
            remainingFailedOutsideBatch = emptyList(),
            skippedLocal = skippedLocal,
            totalSlots = plan.slots.size
        )
    }

    fun retryAllFailed() {
        val cur = _state.value
        if (cur.isImporting || cur.failedEntries.isEmpty()) return
        val targets = cur.failedEntries.map { it.slotIndex to it.item }
        runDownloadBatch(
            targets = targets,
            existingImported = cur.importedEntries,
            remainingFailedOutsideBatch = emptyList(),
            skippedLocal = cur.skippedLocalEntries,
            totalSlots = cur.totalSlots
        )
    }

    fun retrySingleFailed(entry: FailedImportEntry) {
        val cur = _state.value
        if (cur.isImporting) return
        val others = cur.failedEntries.filterNot { it.slotIndex == entry.slotIndex }
        runDownloadBatch(
            targets = listOf(entry.slotIndex to entry.item),
            existingImported = cur.importedEntries,
            remainingFailedOutsideBatch = others,
            skippedLocal = cur.skippedLocalEntries,
            totalSlots = cur.totalSlots
        )
    }

    private fun runDownloadBatch(
        targets: List<Pair<Int, SharedTrackItem>>,
        existingImported: List<ImportedTrackEntry>,
        remainingFailedOutsideBatch: List<FailedImportEntry>,
        skippedLocal: List<LocalOnlySkippedEntry>,
        totalSlots: Int
    ) {
        currentJob?.cancel()
        val playlistName = lastPlaylistName
        val imported = existingImported.toMutableList()
        val failed = remainingFailedOutsideBatch.toMutableList()

        _state.value = DesktopImportState(
            isImporting = true,
            playlistName = playlistName,
            totalSlots = totalSlots,
            completedDownloads = 0,
            totalDownloads = targets.size,
            failedDownloads = failed.size,
            currentTitle = "Preparing downloads...",
            importedEntries = imported.sortedBy { it.slotIndex },
            failedEntries = failed.sortedBy { it.slotIndex },
            skippedLocalEntries = skippedLocal
        )

        currentJob = scope.launch {
            var completed = 0

            for ((idx, item) in targets) {
                val fallbackLabel = describeSharedItem(item)
                _state.value = _state.value.copy(currentTitle = "Resolving $fallbackLabel...")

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
                            slotIndex = idx,
                            item = item,
                            displayTitle = fallbackLabel,
                            reason = "Could not resolve track info"
                        )
                    )
                    completed++
                    _state.value = _state.value.copy(
                        completedDownloads = completed,
                        failedDownloads = failed.size,
                        failedEntries = failed.sortedBy { it.slotIndex }
                    )
                    continue
                }

                _state.value = _state.value.copy(currentTitle = searchResult.title)
                val downloadRes = downloader.downloadAudio(searchResult)
                if (downloadRes.isSuccess) {
                    val track = downloadRes.getOrThrow()
                    if (idx in lastOrderedIds.indices) {
                        lastOrderedIds[idx] = track.id
                    }
                    imported.removeAll { it.slotIndex == idx }
                    imported.add(
                        ImportedTrackEntry(
                            slotIndex = idx,
                            trackId = track.id,
                            title = track.title,
                            artist = track.artist,
                            wasAlreadyLocal = false
                        )
                    )
                    saveOrderedPlaylist()
                } else {
                    val errMsg = downloadRes.exceptionOrNull()?.message?.take(120) ?: "Download failed"
                    failed.add(
                        FailedImportEntry(
                            slotIndex = idx,
                            item = item,
                            displayTitle = searchResult.title,
                            reason = errMsg
                        )
                    )
                }

                completed++
                _state.value = _state.value.copy(
                    completedDownloads = completed,
                    failedDownloads = failed.size,
                    importedEntries = imported.sortedBy { it.slotIndex },
                    failedEntries = failed.sortedBy { it.slotIndex }
                )
            }

            val sortedImported = imported.sortedBy { it.slotIndex }
            val sortedFailed = failed.sortedBy { it.slotIndex }
            _state.value = DesktopImportState(
                isImporting = false,
                playlistName = playlistName,
                totalSlots = totalSlots,
                completedDownloads = completed,
                totalDownloads = targets.size,
                failedDownloads = sortedFailed.size,
                summaryMessage = buildSummary(playlistName, sortedImported.size, sortedFailed.size, skippedLocal.size),
                importedEntries = sortedImported,
                failedEntries = sortedFailed,
                skippedLocalEntries = skippedLocal
            )
        }
    }

    private fun saveOrderedPlaylist() {
        val orderedIds = lastOrderedIds.filterNotNull().distinct().toMutableList()
        val playlist = Playlist(
            name = lastPlaylistName,
            created = System.currentTimeMillis(),
            trackIds = orderedIds,
            author = lastAuthor,
            note = lastNote
        )
        libraryRepository.savePlaylist(playlist)
        onLibraryChanged()
    }

    private fun buildSummary(name: String, importedCount: Int, failedCount: Int, skippedLocalCount: Int): String {
        return buildString {
            append("Imported \"$name\" ($importedCount ")
            append(if (importedCount == 1) "track" else "tracks")
            if (failedCount > 0) append(", $failedCount failed")
            if (skippedLocalCount > 0) append(", $skippedLocalCount local-only")
            append(")")
        }
    }

    private fun describeSharedItem(item: SharedTrackItem): String = when (item) {
        is SharedTrackItem.YouTube -> "YouTube (${item.videoId})"
        is SharedTrackItem.SoundCloudId -> "SoundCloud (#${item.trackId})"
        is SharedTrackItem.DirectUrl -> item.url.substringAfter("://").take(42)
        is SharedTrackItem.SearchQuery -> if (!item.artist.isNullOrBlank()) "${item.title} — ${item.artist}" else item.title
        is SharedTrackItem.LocalFallback -> item.title
    }
}
