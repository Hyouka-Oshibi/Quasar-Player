package com.hyouka.quasarplayer.desktop

import com.hyouka.quasarplayer.data.FailedImportEntry
import com.hyouka.quasarplayer.data.ImportTrackSlot
import com.hyouka.quasarplayer.data.ImportedTrackEntry
import com.hyouka.quasarplayer.data.LocalOnlySkippedEntry
import com.hyouka.quasarplayer.data.Playlist
import com.hyouka.quasarplayer.data.PlaylistImportPlan
import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.hyouka.quasarplayer.data.SharedTrack
import com.hyouka.quasarplayer.data.SharedTrackItem
import com.hyouka.quasarplayer.data.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class QueueTrackStatus {
    WAITING,
    DOWNLOADING,
    COMPLETED,
    ALREADY_LOCAL,
    FAILED
}

data class ActiveQueueTrackItem(
    val slotIndex: Int,
    val title: String,
    val status: QueueTrackStatus,
    val detail: String? = null
)

data class QueuedPlaylistImport(
    val id: String = UUID.randomUUID().toString(),
    val targetPlaylistName: String,
    val totalSlots: Int,
    val downloadCount: Int,
    val previewTrackTitles: List<String> = emptyList()
)

data class CompletedPlaylistImportReport(
    val id: String = UUID.randomUUID().toString(),
    val playlistName: String,
    val author: String? = null,
    val note: String? = null,
    val totalSlots: Int,
    val summaryMessage: String,
    val importedEntries: List<ImportedTrackEntry> = emptyList(),
    val failedEntries: List<FailedImportEntry> = emptyList(),
    val skippedLocalEntries: List<LocalOnlySkippedEntry> = emptyList(),
    val orderedTrackIds: List<String?> = emptyList()
)

data class DesktopImportState(
    val isImporting: Boolean = false,
    val playlistName: String = "",
    val totalSlots: Int = 0,
    val completedDownloads: Int = 0,
    val totalDownloads: Int = 0,
    val failedDownloads: Int = 0,
    val currentTitle: String? = null,
    val activeQueueTracks: List<ActiveQueueTrackItem> = emptyList(),
    val queuedImports: List<QueuedPlaylistImport> = emptyList(),
    val completedReports: List<CompletedPlaylistImportReport> = emptyList(),
    val summaryMessage: String? = null,
    val importedEntries: List<ImportedTrackEntry> = emptyList(),
    val failedEntries: List<FailedImportEntry> = emptyList(),
    val skippedLocalEntries: List<LocalOnlySkippedEntry> = emptyList()
) {
    val totalFailedInReports: Int
        get() = completedReports.sumOf { it.failedEntries.size }

    val hasBanner: Boolean
        get() = isImporting || queuedImports.isNotEmpty() || completedReports.isNotEmpty() || !summaryMessage.isNullOrBlank()

    val hasReport: Boolean
        get() = completedReports.isNotEmpty() || (!isImporting && (!summaryMessage.isNullOrBlank() || importedEntries.isNotEmpty() || failedEntries.isNotEmpty()))
}

class DesktopPlaylistImporter(
    private val libraryRepository: DesktopLibraryRepository,
    private val sourceExtractor: DesktopSourceExtractor,
    private val downloader: DesktopDownloader,
    private val toolManager: DesktopToolManager? = null,
    private val onLibraryChanged: () -> Unit
) {
    private sealed class PendingWork {
        abstract val id: String
        abstract val label: String
        abstract val totalSlots: Int
        abstract val downloadCount: Int
        abstract val previewTitles: List<String>

        data class NewImport(
            override val id: String = UUID.randomUUID().toString(),
            val plan: PlaylistImportPlan,
            val targetPlaylistName: String,
            val skipDownloads: Boolean = false
        ) : PendingWork() {
            override val label: String get() = targetPlaylistName
            override val totalSlots: Int get() = plan.slots.size
            override val downloadCount: Int get() = if (skipDownloads) 0 else plan.missingDownloadableCount
            override val previewTitles: List<String>
                get() = plan.slots.mapNotNull { slot ->
                    when (slot) {
                        is ImportTrackSlot.MissingDownloadable -> describeSharedItem(slot.item)
                        is ImportTrackSlot.Matched -> null
                        is ImportTrackSlot.MissingLocalOnly -> null
                    }
                }
        }

        data class RetryImport(
            override val id: String = UUID.randomUUID().toString(),
            val reportId: String,
            val targets: List<Pair<Int, SharedTrackItem>>
        ) : PendingWork() {
            override val label: String get() = "Retry (${targets.size})"
            override val totalSlots: Int get() = targets.size
            override val downloadCount: Int get() = targets.size
            override val previewTitles: List<String>
                get() = targets.map { (_, item) -> describeSharedItem(item) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queueLock = Any()
    private val pendingQueue = ArrayDeque<PendingWork>()
    private var workerJob: Job? = null

    /**
     * Session-level deduplication cache mapping canonical track keys (videoId, trackId, URL, or
     * normalized title+artist) to an already-downloaded Track so stacked playlists sharing songs
     * never re-download the same audio twice.
     */
    private val downloadedTrackCache = ConcurrentHashMap<String, Track>()

    private val _state = MutableStateFlow(DesktopImportState())
    val state: StateFlow<DesktopImportState> = _state.asStateFlow()

    /**
     * Dismisses completed/error reports without interrupting any active or queued imports.
     */
    fun dismissSummary() {
        _state.update { cur ->
            cur.copy(
                completedReports = emptyList(),
                summaryMessage = null,
                importedEntries = if (cur.isImporting) cur.importedEntries else emptyList(),
                failedEntries = if (cur.isImporting) cur.failedEntries else emptyList(),
                skippedLocalEntries = if (cur.isImporting) cur.skippedLocalEntries else emptyList()
            )
        }
    }

    fun dismissCompletedReport(reportId: String) {
        _state.update { cur ->
            val remaining = cur.completedReports.filterNot { it.id == reportId }
            val latest = remaining.lastOrNull()
            cur.copy(
                completedReports = remaining,
                summaryMessage = if (cur.isImporting) cur.summaryMessage else latest?.summaryMessage,
                importedEntries = if (cur.isImporting) cur.importedEntries else latest?.importedEntries.orEmpty(),
                failedEntries = if (cur.isImporting) cur.failedEntries else latest?.failedEntries.orEmpty(),
                skippedLocalEntries = if (cur.isImporting) cur.skippedLocalEntries else latest?.skippedLocalEntries.orEmpty()
            )
        }
    }

    fun removeQueuedImport(queueId: String) {
        synchronized(queueLock) {
            pendingQueue.removeAll { it.id == queueId }
            publishQueueSnapshotLocked()
        }
    }

    fun cancelActiveAndQueue() {
        synchronized(queueLock) {
            pendingQueue.clear()
            workerJob?.cancel()
            workerJob = null
            publishQueueSnapshotLocked()
        }
        _state.update { cur ->
            val latest = cur.completedReports.lastOrNull()
            cur.copy(
                isImporting = false,
                currentTitle = null,
                activeQueueTracks = emptyList(),
                queuedImports = emptyList(),
                summaryMessage = latest?.summaryMessage,
                importedEntries = latest?.importedEntries.orEmpty(),
                failedEntries = latest?.failedEntries.orEmpty(),
                skippedLocalEntries = latest?.skippedLocalEntries.orEmpty()
            )
        }
    }

    /**
     * Enqueues a playlist import. If another import is already running, this stacks cleanly
     * behind it instead of canceling the active download or clearing existing reports.
     */
    fun startImport(
        plan: PlaylistImportPlan,
        targetPlaylistName: String,
        skipDownloads: Boolean = false
    ) {
        enqueueImports(listOf(Triple(plan, targetPlaylistName, skipDownloads)))
    }

    fun enqueueImports(items: List<Triple<PlaylistImportPlan, String, Boolean>>) {
        if (items.isEmpty()) return
        synchronized(queueLock) {
            items.forEach { (plan, name, skipDownloads) ->
                pendingQueue.addLast(
                    PendingWork.NewImport(
                        plan = plan,
                        targetPlaylistName = name,
                        skipDownloads = skipDownloads
                    )
                )
            }
            publishQueueSnapshotLocked()
            ensureWorkerStartedLocked()
        }
    }

    fun retryAllFailed(reportId: String? = null) {
        val report = resolveReport(reportId) ?: return
        if (report.failedEntries.isEmpty()) return
        val targets = report.failedEntries.map { it.slotIndex to it.item }
        enqueueRetry(report.id, targets)
    }

    fun retrySingleFailed(entry: FailedImportEntry, reportId: String? = null) {
        val report = resolveReport(reportId) ?: return
        enqueueRetry(report.id, listOf(entry.slotIndex to entry.item))
    }

    private fun resolveReport(reportId: String?): CompletedPlaylistImportReport? {
        val reports = _state.value.completedReports
        return if (reportId != null) reports.firstOrNull { it.id == reportId }
        else reports.lastOrNull { it.failedEntries.isNotEmpty() } ?: reports.lastOrNull()
    }

    private fun enqueueRetry(reportId: String, targets: List<Pair<Int, SharedTrackItem>>) {
        if (targets.isEmpty()) return
        synchronized(queueLock) {
            pendingQueue.addLast(PendingWork.RetryImport(reportId = reportId, targets = targets))
            publishQueueSnapshotLocked()
            ensureWorkerStartedLocked()
        }
    }

    private fun publishQueueSnapshotLocked() {
        val snapshot = pendingQueue.map { work ->
            val label = when (work) {
                is PendingWork.NewImport -> work.targetPlaylistName
                is PendingWork.RetryImport -> {
                    val name = _state.value.completedReports.firstOrNull { it.id == work.reportId }?.playlistName
                    if (!name.isNullOrBlank()) "Retry \"$name\"" else work.label
                }
            }
            QueuedPlaylistImport(
                id = work.id,
                targetPlaylistName = label,
                totalSlots = work.totalSlots,
                downloadCount = work.downloadCount,
                previewTrackTitles = work.previewTitles
            )
        }
        _state.update { it.copy(queuedImports = snapshot) }
    }

    private fun ensureWorkerStartedLocked() {
        if (workerJob?.isActive == true) return
        workerJob = scope.launch {
            try {
                while (true) {
                    val nextWork = synchronized(queueLock) {
                        if (pendingQueue.isEmpty()) {
                            workerJob = null
                            publishQueueSnapshotLocked()
                            null
                        } else {
                            val item = pendingQueue.removeFirst()
                            publishQueueSnapshotLocked()
                            item
                        }
                    } ?: break

                    when (nextWork) {
                        is PendingWork.NewImport -> processNewImport(nextWork)
                        is PendingWork.RetryImport -> processRetryImport(nextWork)
                    }
                }
            } catch (_: CancellationException) {
                // Clean cancellation via cancelActiveAndQueue
            } finally {
                synchronized(queueLock) {
                    if (pendingQueue.isEmpty()) {
                        workerJob = null
                    }
                }
                val latest = _state.value.completedReports.lastOrNull()
                _state.update { cur ->
                    cur.copy(
                        isImporting = false,
                        currentTitle = null,
                        activeQueueTracks = emptyList(),
                        summaryMessage = latest?.summaryMessage,
                        importedEntries = latest?.importedEntries.orEmpty(),
                        failedEntries = latest?.failedEntries.orEmpty(),
                        skippedLocalEntries = latest?.skippedLocalEntries.orEmpty()
                    )
                }
            }
        }
    }

    private fun findAlreadyDownloadedTrack(
        item: SharedTrackItem,
        latestLibrary: List<Track>
    ): Track? {
        val canonicalKey = canonicalItemKey(item)
        downloadedTrackCache[canonicalKey]?.let { cached ->
            if (File(cached.uri).let { !it.exists() || it.length() > 0L }) {
                return cached
            }
        }
        val matched = PlaylistShareCodec.matchSingleTrack(
            shared = SharedTrack(title = describeSharedItem(item), item = item),
            libraryTracks = latestLibrary,
            readPurl = { libraryRepository.readPurlFromTrack(it) }
        )
        return (matched as? ImportTrackSlot.Matched)?.existingTrack?.also {
            downloadedTrackCache[canonicalKey] = it
        }
    }

    private suspend fun processNewImport(work: PendingWork.NewImport) {
        val finalName = libraryRepository.generateUniquePlaylistName(work.targetPlaylistName)
        val latestLibrary = libraryRepository.loadCachedIndex()

        val resolvedIds = arrayOfNulls<String>(work.plan.slots.size)
        val imported = mutableListOf<ImportedTrackEntry>()
        val skippedLocal = mutableListOf<LocalOnlySkippedEntry>()
        val toFetch = mutableListOf<Pair<Int, SharedTrackItem>>()

        work.plan.slots.forEachIndexed { idx, slot ->
            when (slot) {
                is ImportTrackSlot.Matched -> {
                    resolvedIds[idx] = slot.existingTrack.id
                    downloadedTrackCache[canonicalItemKey(slot.item)] = slot.existingTrack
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
                is ImportTrackSlot.MissingDownloadable -> {
                    // Deduplicate against session downloads & latest library before queuing a download
                    val existing = findAlreadyDownloadedTrack(slot.item, latestLibrary)
                    if (existing != null) {
                        resolvedIds[idx] = existing.id
                        imported.add(
                            ImportedTrackEntry(
                                slotIndex = idx,
                                trackId = existing.id,
                                title = existing.title,
                                artist = existing.artist,
                                wasAlreadyLocal = true
                            )
                        )
                    } else if (!work.skipDownloads) {
                        toFetch.add(idx to slot.item)
                    } else {
                        skippedLocal.add(
                            LocalOnlySkippedEntry(
                                slotIndex = idx,
                                title = describeSharedItem(slot.item),
                                artist = null
                            )
                        )
                    }
                }
            }
        }

        saveOrderedPlaylist(
            name = finalName,
            author = work.plan.author,
            note = work.plan.note,
            orderedIds = resolvedIds
        )

        if (toFetch.isEmpty()) {
            val report = CompletedPlaylistImportReport(
                playlistName = finalName,
                author = work.plan.author,
                note = work.plan.note,
                totalSlots = work.plan.slots.size,
                summaryMessage = buildSummary(finalName, imported.size, 0, skippedLocal.size),
                importedEntries = imported.sortedBy { it.slotIndex },
                failedEntries = emptyList(),
                skippedLocalEntries = skippedLocal,
                orderedTrackIds = resolvedIds.toList()
            )
            upsertCompletedReport(report)
            return
        }

        // Fail fast with a clear tool notice if yt-dlp or ffmpeg is missing instead of failing every song one by one
        val missingToolError = checkMissingToolsMessage()
        if (missingToolError != null) {
            val failed = toFetch.map { (idx, item) ->
                FailedImportEntry(
                    slotIndex = idx,
                    item = item,
                    displayTitle = describeSharedItem(item),
                    reason = missingToolError
                )
            }
            val report = CompletedPlaylistImportReport(
                playlistName = finalName,
                author = work.plan.author,
                note = work.plan.note,
                totalSlots = work.plan.slots.size,
                summaryMessage = "Skipped downloads for \"$finalName\": $missingToolError",
                importedEntries = imported.sortedBy { it.slotIndex },
                failedEntries = failed.sortedBy { it.slotIndex },
                skippedLocalEntries = skippedLocal,
                orderedTrackIds = resolvedIds.toList()
            )
            upsertCompletedReport(report)
            return
        }

        runDownloadBatch(
            reportId = UUID.randomUUID().toString(),
            playlistName = finalName,
            author = work.plan.author,
            note = work.plan.note,
            orderedIds = resolvedIds,
            targets = toFetch,
            existingImported = imported,
            remainingFailedOutsideBatch = emptyList(),
            skippedLocal = skippedLocal,
            totalSlots = work.plan.slots.size
        )
    }

    private suspend fun processRetryImport(work: PendingWork.RetryImport) {
        val existingReport = _state.value.completedReports.firstOrNull { it.id == work.reportId } ?: return
        val retryIndices = work.targets.map { it.first }.toSet()
        val remainingFailed = existingReport.failedEntries.filterNot { it.slotIndex in retryIndices }
        val orderedIds = existingReport.orderedTrackIds.toTypedArray()

        val missingToolError = checkMissingToolsMessage()
        if (missingToolError != null) {
            val updatedFailed = remainingFailed + work.targets.map { (idx, item) ->
                FailedImportEntry(
                    slotIndex = idx,
                    item = item,
                    displayTitle = describeSharedItem(item),
                    reason = missingToolError
                )
            }
            upsertCompletedReport(
                existingReport.copy(
                    summaryMessage = "Cannot retry \"${existingReport.playlistName}\": $missingToolError",
                    failedEntries = updatedFailed.sortedBy { it.slotIndex }
                )
            )
            return
        }

        runDownloadBatch(
            reportId = existingReport.id,
            playlistName = existingReport.playlistName,
            author = existingReport.author,
            note = existingReport.note,
            orderedIds = orderedIds,
            targets = work.targets,
            existingImported = existingReport.importedEntries,
            remainingFailedOutsideBatch = remainingFailed,
            skippedLocal = existingReport.skippedLocalEntries,
            totalSlots = existingReport.totalSlots
        )
    }

    private fun checkMissingToolsMessage(): String? {
        val tm = toolManager ?: return null
        return missingToolsReason(hasYtDlp = tm.findYtDlp() != null, hasFfmpeg = tm.findFfmpeg() != null)
    }

    private suspend fun runDownloadBatch(
        reportId: String,
        playlistName: String,
        author: String?,
        note: String?,
        orderedIds: Array<String?>,
        targets: List<Pair<Int, SharedTrackItem>>,
        existingImported: List<ImportedTrackEntry>,
        remainingFailedOutsideBatch: List<FailedImportEntry>,
        skippedLocal: List<LocalOnlySkippedEntry>,
        totalSlots: Int
    ) {
        val imported = existingImported.toMutableList()
        val failed = remainingFailedOutsideBatch.toMutableList()
        val liveQueue = targets.map { (idx, item) ->
            ActiveQueueTrackItem(
                slotIndex = idx,
                title = describeSharedItem(item),
                status = QueueTrackStatus.WAITING
            )
        }.toMutableList()

        fun updateQueueSlot(pos: Int, title: String, status: QueueTrackStatus, detail: String? = null) {
            if (pos in liveQueue.indices) {
                liveQueue[pos] = liveQueue[pos].copy(title = title, status = status, detail = detail)
            }
        }

        _state.update { cur ->
            cur.copy(
                isImporting = true,
                playlistName = playlistName,
                totalSlots = totalSlots,
                completedDownloads = 0,
                totalDownloads = targets.size,
                failedDownloads = failed.size,
                currentTitle = "Preparing downloads...",
                activeQueueTracks = liveQueue.toList(),
                importedEntries = imported.sortedBy { it.slotIndex },
                failedEntries = failed.sortedBy { it.slotIndex },
                skippedLocalEntries = skippedLocal
            )
        }

        var completed = 0

        for ((pos, pair) in targets.withIndex()) {
            val (idx, item) = pair
            val fallbackLabel = describeSharedItem(item)
            val canonicalKey = canonicalItemKey(item)

            // 1. Pre-resolve duplicate check (catches duplicates inside the same playlist or downloaded by another task)
            val preExisting = findAlreadyDownloadedTrack(item, libraryRepository.loadCachedIndex())
            if (preExisting != null) {
                if (idx in orderedIds.indices) orderedIds[idx] = preExisting.id
                imported.removeAll { it.slotIndex == idx }
                imported.add(
                    ImportedTrackEntry(
                        slotIndex = idx,
                        trackId = preExisting.id,
                        title = preExisting.title,
                        artist = preExisting.artist,
                        wasAlreadyLocal = true
                    )
                )
                saveOrderedPlaylist(playlistName, author, note, orderedIds)
                updateQueueSlot(pos, preExisting.title, QueueTrackStatus.ALREADY_LOCAL, "Already in library (skipped)")
                completed++
                _state.update {
                    it.copy(
                        completedDownloads = completed,
                        currentTitle = "Skipped duplicate: ${preExisting.title}",
                        activeQueueTracks = liveQueue.toList(),
                        importedEntries = imported.sortedBy { e -> e.slotIndex }
                    )
                }
                continue
            }

            updateQueueSlot(pos, fallbackLabel, QueueTrackStatus.DOWNLOADING, "Resolving...")
            _state.update {
                it.copy(
                    currentTitle = "Resolving $fallbackLabel...",
                    activeQueueTracks = liveQueue.toList()
                )
            }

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
                updateQueueSlot(pos, fallbackLabel, QueueTrackStatus.FAILED, "Could not resolve track info")
                completed++
                _state.update {
                    it.copy(
                        completedDownloads = completed,
                        failedDownloads = failed.size,
                        activeQueueTracks = liveQueue.toList(),
                        failedEntries = failed.sortedBy { f -> f.slotIndex }
                    )
                }
                continue
            }

            // 2. Post-resolve duplicate check (catches two playlists whose search queries resolved to the same source ID)
            val resolvedKey = "res:${searchResult.source.name}:${searchResult.id.lowercase()}"
            val postExisting = downloadedTrackCache[resolvedKey]
                ?: libraryRepository.loadCachedIndex().firstOrNull { track ->
                    val matchesId = track.sourceId.equals(searchResult.id, ignoreCase = true) ||
                        track.uri.contains("[${searchResult.id}]", ignoreCase = true)
                    matchesId && File(track.uri).let { it.isFile && it.length() > 0L }
                }
            if (postExisting != null) {
                downloadedTrackCache[canonicalKey] = postExisting
                downloadedTrackCache[resolvedKey] = postExisting
                if (idx in orderedIds.indices) orderedIds[idx] = postExisting.id
                imported.removeAll { it.slotIndex == idx }
                imported.add(
                    ImportedTrackEntry(
                        slotIndex = idx,
                        trackId = postExisting.id,
                        title = postExisting.title,
                        artist = postExisting.artist,
                        wasAlreadyLocal = true
                    )
                )
                saveOrderedPlaylist(playlistName, author, note, orderedIds)
                updateQueueSlot(pos, postExisting.title, QueueTrackStatus.ALREADY_LOCAL, "Already in library (skipped)")
                completed++
                _state.update {
                    it.copy(
                        completedDownloads = completed,
                        currentTitle = "Skipped duplicate: ${postExisting.title}",
                        activeQueueTracks = liveQueue.toList(),
                        importedEntries = imported.sortedBy { e -> e.slotIndex }
                    )
                }
                continue
            }

            updateQueueSlot(pos, searchResult.title, QueueTrackStatus.DOWNLOADING, "Downloading...")
            _state.update {
                it.copy(
                    currentTitle = searchResult.title,
                    activeQueueTracks = liveQueue.toList()
                )
            }
            val downloadRes = downloader.downloadAudio(searchResult, fromPlaylistImport = true)
            if (downloadRes.isSuccess) {
                val track = downloadRes.getOrThrow()
                downloadedTrackCache[canonicalKey] = track
                downloadedTrackCache[resolvedKey] = track
                if (idx in orderedIds.indices) {
                    orderedIds[idx] = track.id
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
                saveOrderedPlaylist(playlistName, author, note, orderedIds)
                updateQueueSlot(pos, track.title, QueueTrackStatus.COMPLETED, "Downloaded")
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
                updateQueueSlot(pos, searchResult.title, QueueTrackStatus.FAILED, errMsg)
            }

            completed++
            _state.update {
                it.copy(
                    completedDownloads = completed,
                    failedDownloads = failed.size,
                    activeQueueTracks = liveQueue.toList(),
                    importedEntries = imported.sortedBy { e -> e.slotIndex },
                    failedEntries = failed.sortedBy { f -> f.slotIndex }
                )
            }
        }

        val sortedImported = imported.sortedBy { it.slotIndex }
        val sortedFailed = failed.sortedBy { it.slotIndex }
        val report = CompletedPlaylistImportReport(
            id = reportId,
            playlistName = playlistName,
            author = author,
            note = note,
            totalSlots = totalSlots,
            summaryMessage = buildSummary(playlistName, sortedImported.size, sortedFailed.size, skippedLocal.size),
            importedEntries = sortedImported,
            failedEntries = sortedFailed,
            skippedLocalEntries = skippedLocal,
            orderedTrackIds = orderedIds.toList()
        )
        upsertCompletedReport(report)
    }

    private fun upsertCompletedReport(report: CompletedPlaylistImportReport) {
        _state.update { cur ->
            val updatedReports = cur.completedReports.toMutableList()
            val existingIdx = updatedReports.indexOfFirst { it.id == report.id }
            if (existingIdx >= 0) {
                updatedReports[existingIdx] = report
            } else {
                updatedReports.add(report)
            }
            cur.copy(
                completedReports = updatedReports,
                summaryMessage = report.summaryMessage,
                importedEntries = report.importedEntries,
                failedEntries = report.failedEntries,
                skippedLocalEntries = report.skippedLocalEntries
            )
        }
    }

    private fun saveOrderedPlaylist(
        name: String,
        author: String?,
        note: String?,
        orderedIds: Array<String?>
    ) {
        val validIds = orderedIds.filterNotNull().distinct().toMutableList()
        val playlist = Playlist(
            name = name,
            created = System.currentTimeMillis(),
            trackIds = validIds,
            author = author,
            note = note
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

    companion object {
        fun missingToolsReason(hasYtDlp: Boolean, hasFfmpeg: Boolean): String? = when {
            !hasYtDlp && !hasFfmpeg -> "yt-dlp and ffmpeg are not installed (install them in Settings)"
            !hasYtDlp -> "yt-dlp is not installed (install it in Settings)"
            !hasFfmpeg -> "ffmpeg is not installed (install it in Settings)"
            else -> null
        }

        fun canonicalItemKey(item: SharedTrackItem): String = when (item) {
            is SharedTrackItem.YouTube -> "yt:${item.videoId.trim().lowercase()}"
            is SharedTrackItem.SoundCloudId -> "sc:${item.trackId.trim().lowercase()}"
            is SharedTrackItem.DirectUrl -> "url:${item.url.trim().lowercase().removeSuffix("/")}"
            is SharedTrackItem.SearchQuery -> "q:${normalizeKeyPart(item.title)}|${normalizeKeyPart(item.artist.orEmpty())}"
            is SharedTrackItem.LocalFallback -> "local:${normalizeKeyPart(item.title)}|${normalizeKeyPart(item.artist.orEmpty())}"
        }

        private fun normalizeKeyPart(text: String): String =
            text.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

        fun describeSharedItem(item: SharedTrackItem): String = when (item) {
            is SharedTrackItem.YouTube -> "YouTube (${item.videoId})"
            is SharedTrackItem.SoundCloudId -> "SoundCloud (#${item.trackId})"
            is SharedTrackItem.DirectUrl -> item.url.substringAfter("://").take(42)
            is SharedTrackItem.SearchQuery -> if (!item.artist.isNullOrBlank()) "${item.title} — ${item.artist}" else item.title
            is SharedTrackItem.LocalFallback -> item.title
        }
    }
}
