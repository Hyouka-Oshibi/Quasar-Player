package com.hyouka.quasarplayer.data

import com.hyouka.quasarplayer.source.Downloader
import com.hyouka.quasarplayer.source.SourceExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class AndroidQueueTrackStatus {
    WAITING,
    DOWNLOADING,
    COMPLETED,
    ALREADY_LOCAL,
    FAILED
}

data class AndroidQueueTrackItem(
    val slotIndex: Int,
    val title: String,
    val status: AndroidQueueTrackStatus,
    val detail: String? = null
)

data class AndroidQueuedPlaylistImport(
    val id: String = UUID.randomUUID().toString(),
    val playlistName: String,
    val totalSlots: Int,
    val downloadCount: Int,
    val previewTrackTitles: List<String> = emptyList()
)

data class PlaylistImportProgress(
    val reportId: String = UUID.randomUUID().toString(),
    val playlistName: String,
    val author: String? = null,
    val note: String? = null,
    val downloadedCount: Int,
    val totalToDownload: Int,
    val failedCount: Int,
    val matchedCount: Int,
    val currentLabel: String,
    val isFinished: Boolean = false,
    val activeQueueTracks: List<AndroidQueueTrackItem> = emptyList(),
    val importedEntries: List<ImportedTrackEntry> = emptyList(),
    val failedEntries: List<FailedImportEntry> = emptyList(),
    val skippedLocalEntries: List<LocalOnlySkippedEntry> = emptyList(),
    val orderedTrackIds: List<String?> = emptyList()
)

class PlaylistImporter(
    private val libraryRepository: LibraryRepository,
    private val sourceExtractor: SourceExtractor,
    private val downloader: Downloader
) {
    private sealed class PendingWork {
        abstract val id: String
        abstract val label: String
        abstract val totalSlots: Int
        abstract val downloadCount: Int
        abstract val previewTitles: List<String>

        data class NewImport(
            override val id: String = UUID.randomUUID().toString(),
            val playlistName: String,
            val plan: PlaylistImportPlan,
            val onComplete: ((PlaylistImportProgress) -> Unit)? = null
        ) : PendingWork() {
            override val label: String get() = playlistName
            override val totalSlots: Int get() = plan.slots.size
            override val downloadCount: Int get() = plan.missingDownloadableCount
            override val previewTitles: List<String>
                get() = plan.slots.mapNotNull { slot ->
                    if (slot is ImportTrackSlot.MissingDownloadable) describeItem(slot.item) else null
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
                get() = targets.map { (_, item) -> describeItem(item) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queueLock = Any()
    private val pendingQueue = ArrayDeque<PendingWork>()
    private var workerJob: Job? = null

    /**
     * Session deduplication cache mapping canonical track keys & resolved source IDs to already
     * downloaded Tracks so stacked playlists sharing songs skip redundant re-downloads.
     */
    private val downloadedTrackCache = ConcurrentHashMap<String, Track>()

    private val _progress = MutableStateFlow<PlaylistImportProgress?>(null)
    val progress: StateFlow<PlaylistImportProgress?> = _progress.asStateFlow()

    private val _queuedImports = MutableStateFlow<List<AndroidQueuedPlaylistImport>>(emptyList())
    val queuedImports: StateFlow<List<AndroidQueuedPlaylistImport>> = _queuedImports.asStateFlow()

    private val _completedReports = MutableStateFlow<List<PlaylistImportProgress>>(emptyList())
    val completedReports: StateFlow<List<PlaylistImportProgress>> = _completedReports.asStateFlow()

    private val _libraryVersion = MutableStateFlow(0L)
    val libraryVersion: StateFlow<Long> = _libraryVersion.asStateFlow()

    fun cancelImport() {
        synchronized(queueLock) {
            pendingQueue.clear()
            workerJob?.cancel()
            workerJob = null
            publishQueueSnapshotLocked()
        }
        downloader.clearBatchImportNotification()
        _progress.value = null
    }

    fun removeQueuedImport(queueId: String) {
        synchronized(queueLock) {
            pendingQueue.removeAll { it.id == queueId }
            publishQueueSnapshotLocked()
        }
    }

    fun dismissProgress() {
        _completedReports.value = emptyList()
        if (_progress.value?.isFinished == true) {
            _progress.value = null
        }
    }

    fun dismissCompletedReport(reportId: String) {
        _completedReports.update { list -> list.filterNot { it.reportId == reportId } }
        if (_progress.value?.isFinished == true && _progress.value?.reportId == reportId) {
            _progress.value = _completedReports.value.lastOrNull()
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

    /**
     * Enqueues a playlist import. If another import is already running, this stacks cleanly behind
     * it without canceling the active download or wiping completed/failed reports.
     */
    fun startImport(
        playlistName: String,
        plan: PlaylistImportPlan,
        onComplete: ((PlaylistImportProgress) -> Unit)? = null
    ) {
        enqueueImports(listOf(Triple(playlistName, plan, onComplete)))
    }

    fun enqueueImports(
        items: List<Triple<String, PlaylistImportPlan, ((PlaylistImportProgress) -> Unit)?>>
    ) {
        if (items.isEmpty()) return
        synchronized(queueLock) {
            items.forEach { (name, plan, cb) ->
                pendingQueue.addLast(
                    PendingWork.NewImport(
                        playlistName = name,
                        plan = plan,
                        onComplete = cb
                    )
                )
            }
            publishQueueSnapshotLocked()
            ensureWorkerStartedLocked()
        }
    }

    fun retryAllFailed(reportId: String? = null) {
        val targetReport = resolveReport(reportId) ?: return
        if (targetReport.failedEntries.isEmpty()) return
        val targets = targetReport.failedEntries.map { it.slotIndex to it.item }
        enqueueRetry(targetReport.reportId, targets)
    }

    fun retrySingleFailed(entry: FailedImportEntry, reportId: String? = null) {
        val targetReport = resolveReport(reportId) ?: return
        enqueueRetry(targetReport.reportId, listOf(entry.slotIndex to entry.item))
    }

    private fun resolveReport(reportId: String?): PlaylistImportProgress? {
        val reports = _completedReports.value
        return when {
            reportId != null -> reports.firstOrNull { it.reportId == reportId }
            reports.isNotEmpty() -> reports.lastOrNull { it.failedEntries.isNotEmpty() } ?: reports.lastOrNull()
            else -> _progress.value?.takeIf { it.isFinished }
        }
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
        _queuedImports.value = pendingQueue.map { work ->
            val label = when (work) {
                is PendingWork.NewImport -> work.playlistName
                is PendingWork.RetryImport -> {
                    val name = _completedReports.value.firstOrNull { it.reportId == work.reportId }?.playlistName
                    if (!name.isNullOrBlank()) "Retry \"$name\"" else work.label
                }
            }
            AndroidQueuedPlaylistImport(
                id = work.id,
                playlistName = label,
                totalSlots = work.totalSlots,
                downloadCount = work.downloadCount,
                previewTrackTitles = work.previewTitles
            )
        }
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
                // Clean cancel
            } finally {
                synchronized(queueLock) {
                    if (pendingQueue.isEmpty()) {
                        workerJob = null
                    }
                }
                downloader.clearBatchImportNotification()
                _progress.value = _completedReports.value.lastOrNull()
            }
        }
    }

    private fun findAlreadyDownloadedTrack(item: SharedTrackItem, latestLibrary: List<Track>): Track? {
        val canonicalKey = canonicalItemKey(item)
        downloadedTrackCache[canonicalKey]?.let { return it }
        val matched = PlaylistShareCodec.matchSingleTrack(
            shared = SharedTrack(title = describeItem(item), item = item),
            libraryTracks = latestLibrary,
            readPurl = { libraryRepository.readOpusPurl(it) }
        )
        return (matched as? ImportTrackSlot.Matched)?.existingTrack?.also {
            downloadedTrackCache[canonicalKey] = it
        }
    }

    private suspend fun processNewImport(work: PendingWork.NewImport) {
        val cleanName = libraryRepository.sanitizePlaylistName(work.playlistName)
        val latestLibrary = libraryRepository.loadCachedIndex()

        val orderedIds = arrayOfNulls<String>(work.plan.slots.size)
        val imported = mutableListOf<ImportedTrackEntry>()
        val skippedLocal = mutableListOf<LocalOnlySkippedEntry>()
        val targets = mutableListOf<Pair<Int, SharedTrackItem>>()

        work.plan.slots.forEachIndexed { index, slot ->
            when (slot) {
                is ImportTrackSlot.Matched -> {
                    orderedIds[index] = slot.existingTrack.id
                    downloadedTrackCache[canonicalItemKey(slot.item)] = slot.existingTrack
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
                is ImportTrackSlot.MissingDownloadable -> {
                    val existing = findAlreadyDownloadedTrack(slot.item, latestLibrary)
                    if (existing != null) {
                        orderedIds[index] = existing.id
                        imported.add(
                            ImportedTrackEntry(
                                slotIndex = index,
                                trackId = existing.id,
                                title = existing.title,
                                artist = existing.artist,
                                wasAlreadyLocal = true
                            )
                        )
                    } else {
                        targets.add(index to slot.item)
                    }
                }
            }
        }

        val matchedCount = imported.size
        saveOrderedPlaylist(cleanName, work.plan.author, work.plan.note, orderedIds)

        if (targets.isEmpty()) {
            val done = PlaylistImportProgress(
                playlistName = cleanName,
                author = work.plan.author,
                note = work.plan.note,
                downloadedCount = 0,
                totalToDownload = 0,
                failedCount = 0,
                matchedCount = matchedCount,
                currentLabel = "Imported ${imported.size} track(s) • Tap to view",
                isFinished = true,
                importedEntries = imported.sortedBy { it.slotIndex },
                failedEntries = emptyList(),
                skippedLocalEntries = skippedLocal,
                orderedTrackIds = orderedIds.toList()
            )
            upsertCompletedReport(done)
            work.onComplete?.invoke(done)
            return
        }

        runDownloadBatch(
            reportId = UUID.randomUUID().toString(),
            cleanName = cleanName,
            author = work.plan.author,
            note = work.plan.note,
            orderedIds = orderedIds,
            targets = targets,
            existingImported = imported,
            remainingFailedOutsideBatch = emptyList(),
            skippedLocal = skippedLocal,
            matchedCount = matchedCount,
            onComplete = work.onComplete
        )
    }

    private suspend fun processRetryImport(work: PendingWork.RetryImport) {
        val existingReport = _completedReports.value.firstOrNull { it.reportId == work.reportId } ?: return
        val retryIndices = work.targets.map { it.first }.toSet()
        val remainingFailed = existingReport.failedEntries.filterNot { it.slotIndex in retryIndices }
        val orderedIds = existingReport.orderedTrackIds.toTypedArray()

        runDownloadBatch(
            reportId = existingReport.reportId,
            cleanName = existingReport.playlistName,
            author = existingReport.author,
            note = existingReport.note,
            orderedIds = orderedIds,
            targets = work.targets,
            existingImported = existingReport.importedEntries,
            remainingFailedOutsideBatch = remainingFailed,
            skippedLocal = existingReport.skippedLocalEntries,
            matchedCount = existingReport.matchedCount,
            onComplete = null
        )
    }

    private suspend fun runDownloadBatch(
        reportId: String,
        cleanName: String,
        author: String?,
        note: String?,
        orderedIds: Array<String?>,
        targets: List<Pair<Int, SharedTrackItem>>,
        existingImported: List<ImportedTrackEntry>,
        remainingFailedOutsideBatch: List<FailedImportEntry>,
        skippedLocal: List<LocalOnlySkippedEntry>,
        matchedCount: Int,
        onComplete: ((PlaylistImportProgress) -> Unit)?
    ) {
        saveOrderedPlaylist(cleanName, author, note, orderedIds)

        val imported = existingImported.toMutableList()
        val failed = remainingFailedOutsideBatch.toMutableList()
        val liveQueue = targets.map { (slotIdx, item) ->
            AndroidQueueTrackItem(
                slotIndex = slotIdx,
                title = describeItem(item),
                status = AndroidQueueTrackStatus.WAITING
            )
        }.toMutableList()

        fun updateSlot(pos: Int, title: String, status: AndroidQueueTrackStatus, detail: String? = null) {
            if (pos in liveQueue.indices) {
                liveQueue[pos] = liveQueue[pos].copy(title = title, status = status, detail = detail)
            }
        }

        var downloaded = 0
        var attempted = 0

        for ((pos, pair) in targets.withIndex()) {
            val (index, item) = pair
            attempted++
            val label = describeItem(item)
            val canonicalKey = canonicalItemKey(item)
            val batchPct = if (targets.isNotEmpty()) ((attempted - 1) * 100 / targets.size).coerceIn(0, 99) else -1

            // 1. Pre-resolve duplicate check
            val preExisting = findAlreadyDownloadedTrack(item, libraryRepository.loadCachedIndex())
            if (preExisting != null) {
                if (index in orderedIds.indices) orderedIds[index] = preExisting.id
                imported.removeAll { it.slotIndex == index }
                imported.add(
                    ImportedTrackEntry(
                        slotIndex = index,
                        trackId = preExisting.id,
                        title = preExisting.title,
                        artist = preExisting.artist,
                        wasAlreadyLocal = true
                    )
                )
                saveOrderedPlaylist(cleanName, author, note, orderedIds)
                downloaded++
                updateSlot(pos, preExisting.title, AndroidQueueTrackStatus.ALREADY_LOCAL, "Already in library (skipped)")
                _progress.value = PlaylistImportProgress(
                    reportId = reportId,
                    playlistName = cleanName,
                    author = author,
                    note = note,
                    downloadedCount = downloaded,
                    totalToDownload = targets.size,
                    failedCount = failed.size,
                    matchedCount = matchedCount,
                    currentLabel = "Skipped duplicate $attempted/${targets.size}: ${preExisting.title}",
                    isFinished = false,
                    activeQueueTracks = liveQueue.toList(),
                    importedEntries = imported.sortedBy { it.slotIndex },
                    failedEntries = failed.sortedBy { it.slotIndex },
                    skippedLocalEntries = skippedLocal,
                    orderedTrackIds = orderedIds.toList()
                )
                continue
            }

            updateSlot(pos, label, AndroidQueueTrackStatus.DOWNLOADING, "Resolving...")
            downloader.setBatchImportNotification(
                title = "Importing '$cleanName' ($attempted/${targets.size})",
                text = "Fetching: $label",
                progressPercent = batchPct
            )

            _progress.value = PlaylistImportProgress(
                reportId = reportId,
                playlistName = cleanName,
                author = author,
                note = note,
                downloadedCount = downloaded,
                totalToDownload = targets.size,
                failedCount = failed.size,
                matchedCount = matchedCount,
                currentLabel = "Fetching $attempted/${targets.size}: $label",
                isFinished = false,
                activeQueueTracks = liveQueue.toList(),
                importedEntries = imported.sortedBy { it.slotIndex },
                failedEntries = failed.sortedBy { it.slotIndex },
                skippedLocalEntries = skippedLocal,
                orderedTrackIds = orderedIds.toList()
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
                updateSlot(pos, label, AndroidQueueTrackStatus.FAILED, "Could not resolve track info")
                continue
            }

            // 2. Post-resolve duplicate check by source ID
            val resolvedKey = "res:${searchResult.source.name}:${searchResult.id.lowercase()}"
            val postExisting = downloadedTrackCache[resolvedKey]
                ?: libraryRepository.loadCachedIndex().firstOrNull { track ->
                    track.sourceId.equals(searchResult.id, ignoreCase = true) ||
                        track.uri.contains("[${searchResult.id}]", ignoreCase = true)
                }
            if (postExisting != null) {
                downloadedTrackCache[canonicalKey] = postExisting
                downloadedTrackCache[resolvedKey] = postExisting
                if (index in orderedIds.indices) orderedIds[index] = postExisting.id
                imported.removeAll { it.slotIndex == index }
                imported.add(
                    ImportedTrackEntry(
                        slotIndex = index,
                        trackId = postExisting.id,
                        title = postExisting.title,
                        artist = postExisting.artist,
                        wasAlreadyLocal = true
                    )
                )
                saveOrderedPlaylist(cleanName, author, note, orderedIds)
                downloaded++
                updateSlot(pos, postExisting.title, AndroidQueueTrackStatus.ALREADY_LOCAL, "Already in library (skipped)")
                continue
            }

            updateSlot(pos, searchResult.title, AndroidQueueTrackStatus.DOWNLOADING, "Downloading...")
            downloader.setBatchImportNotification(
                title = "Importing '$cleanName' ($attempted/${targets.size})",
                text = searchResult.title,
                progressPercent = batchPct
            )

            _progress.value = PlaylistImportProgress(
                reportId = reportId,
                playlistName = cleanName,
                author = author,
                note = note,
                downloadedCount = downloaded,
                totalToDownload = targets.size,
                failedCount = failed.size,
                matchedCount = matchedCount,
                currentLabel = "Downloading $attempted/${targets.size}: ${searchResult.title}",
                isFinished = false,
                activeQueueTracks = liveQueue.toList(),
                importedEntries = imported.sortedBy { it.slotIndex },
                failedEntries = failed.sortedBy { it.slotIndex },
                skippedLocalEntries = skippedLocal,
                orderedTrackIds = orderedIds.toList()
            )

            val downloadedTrack = try {
                downloader.downloadAndGetTrack(searchResult, fromPlaylistImport = true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (downloadedTrack != null) {
                downloadedTrackCache[canonicalKey] = downloadedTrack
                downloadedTrackCache[resolvedKey] = downloadedTrack
                if (index in orderedIds.indices) {
                    orderedIds[index] = downloadedTrack.id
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
                saveOrderedPlaylist(cleanName, author, note, orderedIds)
                updateSlot(pos, downloadedTrack.title, AndroidQueueTrackStatus.COMPLETED, "Downloaded")
            } else {
                failed.add(
                    FailedImportEntry(
                        slotIndex = index,
                        item = item,
                        displayTitle = searchResult.title,
                        reason = "Download failed"
                    )
                )
                updateSlot(pos, searchResult.title, AndroidQueueTrackStatus.FAILED, "Download failed")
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
            reportId = reportId,
            playlistName = cleanName,
            author = author,
            note = note,
            downloadedCount = downloaded,
            totalToDownload = targets.size,
            failedCount = sortedFailed.size,
            matchedCount = matchedCount,
            currentLabel = summary,
            isFinished = true,
            activeQueueTracks = emptyList(),
            importedEntries = sortedImported,
            failedEntries = sortedFailed,
            skippedLocalEntries = skippedLocal,
            orderedTrackIds = orderedIds.toList()
        )
        upsertCompletedReport(finalProgress)
        onComplete?.invoke(finalProgress)
    }

    private fun upsertCompletedReport(report: PlaylistImportProgress) {
        _completedReports.update { current ->
            val list = current.toMutableList()
            val idx = list.indexOfFirst { it.reportId == report.reportId }
            if (idx >= 0) list[idx] = report else list.add(report)
            list
        }
    }

    private fun saveOrderedPlaylist(
        cleanName: String,
        author: String?,
        note: String?,
        orderedIds: Array<String?>
    ) {
        val currentIds = orderedIds.filterNotNull().distinct().toMutableList()
        libraryRepository.savePlaylist(
            Playlist(
                name = cleanName,
                created = System.currentTimeMillis(),
                trackIds = currentIds,
                author = author,
                note = note
            )
        )
        _libraryVersion.value++
    }

    companion object {
        fun canonicalItemKey(item: SharedTrackItem): String = when (item) {
            is SharedTrackItem.YouTube -> "yt:${item.videoId.trim().lowercase()}"
            is SharedTrackItem.SoundCloudId -> "sc:${item.trackId.trim().lowercase()}"
            is SharedTrackItem.DirectUrl -> "url:${item.url.trim().lowercase().removeSuffix("/")}"
            is SharedTrackItem.SearchQuery -> "q:${normalizePart(item.title)}|${normalizePart(item.artist.orEmpty())}"
            is SharedTrackItem.LocalFallback -> "local:${normalizePart(item.title)}|${normalizePart(item.artist.orEmpty())}"
        }

        private fun normalizePart(text: String): String =
            text.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

        fun describeItem(item: SharedTrackItem): String = when (item) {
            is SharedTrackItem.YouTube -> "YouTube (${item.videoId})"
            is SharedTrackItem.SoundCloudId -> "SoundCloud (#${item.trackId})"
            is SharedTrackItem.DirectUrl -> item.url.substringAfter("://").take(38)
            is SharedTrackItem.SearchQuery -> if (!item.artist.isNullOrBlank()) "${item.title} — ${item.artist}" else item.title
            is SharedTrackItem.LocalFallback -> item.title
        }
    }
}
