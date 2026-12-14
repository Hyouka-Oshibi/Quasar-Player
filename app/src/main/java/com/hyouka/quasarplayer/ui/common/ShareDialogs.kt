package com.hyouka.quasarplayer.ui.common

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import com.hyouka.quasarplayer.data.*
import com.hyouka.quasarplayer.playback.PlayerController
import com.hyouka.quasarplayer.source.Downloader
import com.hyouka.quasarplayer.source.SearchResult
import com.hyouka.quasarplayer.source.SourceExtractor
import com.hyouka.quasarplayer.ui.library.PreviewSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Compact action row for song/playlist hold bottom sheets so all options fit immediately
 * on screen without requiring an extra pull-up gesture.
 */
@Composable
fun CompactSheetActionRow(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
    subtitle: String? = null,
    tint: Color = LocalContentColor.current,
    titleColor: Color = Color.Unspecified
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = titleColor,
                maxLines = 1
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.basicMarquee()
                )
            }
        }
    }
}

private val EXCLUDED_NON_MESSAGING_PACKAGES = setOf(
    "com.google.android.apps.docs",
    "com.google.android.apps.docs.editors.docs",
    "com.google.android.apps.docs.editors.sheets",
    "com.google.android.apps.docs.editors.slides",
    "com.dropbox.android",
    "com.microsoft.skydrive",
    "com.box.android",
    "mega.privacy.android.app",
    "com.google.android.apps.nbu.files",
    "com.android.bluetooth",
    "com.sec.android.app.myfiles"
)

/**
 * Opens Android's native Share Sheet for plain-text sharing (with Android's built-in Copy button
 * and messaging apps) while excluding cloud-storage / file-upload targets like Google Drive.
 */
fun launchMessagingShareSheet(
    context: Context,
    previewTitle: String,
    shareText: String
) {
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, shareText)
    }

    val excludedComponents = try {
        val matches = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.queryIntentActivities(
                sendIntent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.queryIntentActivities(sendIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        matches
            .filter { info ->
                val pkg = info.activityInfo?.packageName?.lowercase().orEmpty()
                pkg in EXCLUDED_NON_MESSAGING_PACKAGES ||
                    pkg.contains("drive") ||
                    pkg.contains("filemanager") ||
                    pkg.contains("myfiles")
            }
            .map { info -> ComponentName(info.activityInfo.packageName, info.activityInfo.name) }
            .toTypedArray()
    } catch (_: Exception) {
        emptyArray()
    }

    val chooser = Intent.createChooser(sendIntent, previewTitle).apply {
        putExtra(Intent.EXTRA_TITLE, previewTitle)
        if (excludedComponents.isNotEmpty()) {
            putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, excludedComponents)
        }
    }
    context.startActivity(chooser)
}

/**
 * Encodes a single track as a QTR1 share message and opens Android's native Share Sheet.
 */
suspend fun shareTrackViaSystemSheet(
    context: Context,
    track: Track,
    libraryRepository: LibraryRepository
) {
    val encoded = withContext(Dispatchers.IO) {
        PlaylistShareCodec.encodeTrack(
            track = track,
            readPurl = { libraryRepository.readOpusPurl(it) }
        )
    }
    val msg = PlaylistShareCodec.formatTrackShareMessage(track, encoded.code)
    withContext(Dispatchers.Main) {
        launchMessagingShareSheet(
            context = context,
            previewTitle = track.title,
            shareText = msg
        )
    }
}

/**
 * Prompt shown when a QTR1 song code is pasted into the Library or Online search bar.
 * Checks library overlap first, then offers Play/Show or Preview/Download/Search Online.
 */
@Composable
fun SharedSongDetectedDialog(
    sharedTrack: SharedTrack,
    libraryRepository: LibraryRepository,
    sourceExtractor: SourceExtractor,
    downloader: Downloader,
    playerController: PlayerController,
    onShowInLibrary: (trackId: String) -> Unit,
    onSearchOnline: (query: String) -> Unit,
    onLibraryUpdated: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val playerState by playerController.state.collectAsState()

    var matchSlot by remember(sharedTrack) { mutableStateOf<ImportTrackSlot?>(null) }
    var onlineResult by remember(sharedTrack) { mutableStateOf<SearchResult?>(null) }
    var isResolvingOnline by remember(sharedTrack) { mutableStateOf(false) }
    var previewTarget by remember { mutableStateOf<SearchResult?>(null) }

    LaunchedEffect(sharedTrack) {
        val slot = withContext(Dispatchers.IO) {
            val cached = libraryRepository.loadCachedIndex()
            PlaylistShareCodec.matchSingleTrack(
                shared = sharedTrack,
                libraryTracks = cached,
                readPurl = { libraryRepository.readOpusPurl(it) }
            )
        }
        matchSlot = slot

        if (slot is ImportTrackSlot.MissingDownloadable) {
            isResolvingOnline = true
            val resolved = withContext(Dispatchers.IO) {
                try {
                    when (val item = slot.item) {
                        is SharedTrackItem.YouTube -> sourceExtractor.resolveYouTubeTrackById(item.videoId)
                        is SharedTrackItem.SoundCloudId -> sourceExtractor.resolveSoundCloudTrackById(item.trackId)
                        is SharedTrackItem.DirectUrl -> sourceExtractor.parseDirectUrl(item.url)
                        is SharedTrackItem.SearchQuery -> sourceExtractor.resolveSearchQuery(item.title, item.artist, item.durationSec)
                        is SharedTrackItem.LocalFallback -> null
                    }
                } catch (_: Exception) {
                    null
                }
            }
            onlineResult = resolved
            isResolvingOnline = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Shared Song") },
        text = {
            when (val slot = matchSlot) {
                null -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Checking your library...")
                    }
                }

                is ImportTrackSlot.Matched -> {
                    val existing = slot.existingTrack
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Already in your library",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            TrackArt(
                                track = existing,
                                modifier = Modifier.size(52.dp),
                                iconSize = 24.dp
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = existing.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    modifier = Modifier.basicMarquee()
                                )
                                val durStr = if (existing.durationMs > 0L) " • ${formatTrackMs(existing.durationMs)}" else ""
                                Text(
                                    text = "${existing.artist ?: "Unknown Artist"}$durStr",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }

                        if (playerState.currentTrack != null && playerState.currentTrack?.id != existing.id) {
                            OutlinedButton(
                                onClick = {
                                    onDismiss()
                                    playerController.queueTrackNext(existing) { handled, moved, _ ->
                                        val msg = when {
                                            !handled -> "Could not add to queue"
                                            moved -> "Moved '${existing.title}' to play next"
                                            else -> "Added '${existing.title}' to play next"
                                        }
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.QueuePlayNext, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Play Next")
                            }
                        }

                        OutlinedButton(
                            onClick = {
                                onDismiss()
                                onShowInLibrary(existing.id)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Show in Library")
                        }
                    }
                }

                is ImportTrackSlot.MissingDownloadable -> {
                    val ytFallbackThumb = (slot.item as? SharedTrackItem.YouTube)?.let {
                        "https://i.ytimg.com/vi/${it.videoId}/hqdefault.jpg"
                    }
                    val thumbUrl = onlineResult?.thumbnailUrl ?: ytFallbackThumb
                    val displayTitle = onlineResult?.title ?: sharedTrack.title
                    val displayArtist = onlineResult?.uploader ?: if (isResolvingOnline) "Fetching details..." else "Online Track"
                    val durMs = onlineResult?.durationMs ?: 0L

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Not in your library yet",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            NetworkImage(
                                url = thumbUrl,
                                modifier = Modifier.size(52.dp),
                                iconSize = 24.dp
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = displayTitle,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    modifier = Modifier.basicMarquee()
                                )
                                val durStr = if (durMs > 0L) " • ${formatTrackMs(durMs)}" else ""
                                Text(
                                    text = "$displayArtist$durStr",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }

                        if (!com.hyouka.quasarplayer.EditionConfig.HAS_DOWNLOADER) {
                            Text(
                                text = "Install the Full edition in Settings → Online Downloader to download missing tracks.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else if (onlineResult != null) {
                            OutlinedButton(
                                onClick = { previewTarget = onlineResult },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Preview")
                            }
                        }
                    }
                }

                is ImportTrackSlot.MissingLocalOnly -> {
                    val local = slot.item
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Not in your library (local-only track)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(text = local.title, style = MaterialTheme.typography.titleSmall)
                        val localArtist = local.artist
                        if (!localArtist.isNullOrBlank()) {
                            Text(
                                text = localArtist,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            when (val slot = matchSlot) {
                is ImportTrackSlot.Matched -> {
                    Button(
                        onClick = {
                            onDismiss()
                            playerController.playTrackList(listOf(slot.existingTrack), 0)
                        }
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Play Now")
                    }
                }
                is ImportTrackSlot.MissingDownloadable -> {
                    if (com.hyouka.quasarplayer.EditionConfig.HAS_DOWNLOADER) {
                        Button(
                            onClick = {
                                val target = onlineResult
                                if (target != null) {
                                    onDismiss()
                                    Toast.makeText(context, "Downloading '${target.title}'...", Toast.LENGTH_SHORT).show()
                                    downloader.enqueueDownload(target) { success ->
                                        if (success) {
                                            Toast.makeText(context, "Downloaded '${target.title}'", Toast.LENGTH_SHORT).show()
                                            onLibraryUpdated()
                                        } else {
                                            Toast.makeText(context, "Download failed", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            },
                            enabled = onlineResult != null
                        ) {
                            if (isResolvingOnline) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Loading...")
                            } else {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Download")
                            }
                        }
                    }
                }
                is ImportTrackSlot.MissingLocalOnly -> {
                    if (com.hyouka.quasarplayer.EditionConfig.HAS_DOWNLOADER) {
                        Button(
                            onClick = {
                                val q = listOfNotNull(slot.item.title, slot.item.artist).joinToString(" ").trim()
                                onDismiss()
                                onSearchOnline(q)
                            }
                        ) {
                            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Search Online")
                        }
                    }
                }
                null -> {}
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )

    previewTarget?.let { result ->
        PreviewSheet(
            searchResult = result,
            sourceExtractor = sourceExtractor,
            playerController = playerController,
            onDismiss = { previewTarget = null },
            onDownloadRequested = { searchRes ->
                previewTarget = null
                onDismiss()
                Toast.makeText(context, "Downloading '${searchRes.title}'...", Toast.LENGTH_SHORT).show()
                downloader.enqueueDownload(searchRes) { success ->
                    if (success) {
                        Toast.makeText(context, "Downloaded '${searchRes.title}'", Toast.LENGTH_SHORT).show()
                        onLibraryUpdated()
                    } else {
                        Toast.makeText(context, "Download failed", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }
}

/**
 * Rich Playlist Import Preview Dialog showing first-song thumbnail, editable playlist name,
 * track count, duration, author/note (if specified), and overlap summary.
 */
@Composable
fun ImportPlaylistPreviewDialog(
    plan: PlaylistImportPlan,
    initialName: String,
    existingPlaylists: List<Playlist>,
    libraryRepository: LibraryRepository,
    sourceExtractor: SourceExtractor,
    playlistImporter: PlaylistImporter,
    onDismiss: () -> Unit,
    onImportStarted: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var editableImportName by remember(plan) { mutableStateOf(initialName) }
    val normalizedTarget = libraryRepository.sanitizePlaylistName(editableImportName.ifBlank { plan.playlistName }).lowercase()
    val willOverwriteExisting = existingPlaylists.any {
        libraryRepository.sanitizePlaylistName(it.name).lowercase() == normalizedTarget
    }

    // Resolve first track artwork (local TrackArt if matched, instant YouTube thumb, or async SoundCloud art)
    val firstSlot = plan.slots.firstOrNull()
    val firstMatchedTrack = (firstSlot as? ImportTrackSlot.Matched)?.existingTrack
    val initialRemoteThumb = remember(firstSlot) {
        when (val item = (firstSlot as? ImportTrackSlot.MissingDownloadable)?.item) {
            is SharedTrackItem.YouTube -> "https://i.ytimg.com/vi/${item.videoId}/hqdefault.jpg"
            is SharedTrackItem.DirectUrl -> PlaylistShareCodec.extractYouTubeIdFromUrl(item.url)
                ?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }
            else -> null
        }
    }
    var remoteFirstThumb by remember(firstSlot) { mutableStateOf(initialRemoteThumb) }

    LaunchedEffect(firstSlot) {
        if (firstMatchedTrack == null && remoteFirstThumb == null && firstSlot is ImportTrackSlot.MissingDownloadable) {
            val resolved = withContext(Dispatchers.IO) {
                try {
                    when (val item = firstSlot.item) {
                        is SharedTrackItem.SoundCloudId -> sourceExtractor.resolveSoundCloudTrackById(item.trackId)?.thumbnailUrl
                        is SharedTrackItem.DirectUrl -> sourceExtractor.parseDirectUrl(item.url)?.thumbnailUrl
                        else -> null
                    }
                } catch (_: Exception) {
                    null
                }
            }
            if (!resolved.isNullOrBlank()) {
                remoteFirstThumb = resolved
            }
        }
    }

    val totalDurationMs = plan.estimatedTotalDurationMs
    val metaLine = buildString {
        append("${plan.slots.size} track${if (plan.slots.size == 1) "" else "s"}")
        if (totalDurationMs > 0L) {
            append(" • ")
            append(formatPlaylistDurationLabel(totalDurationMs))
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import Playlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Playlist visual preview header (first song thumbnail + count + duration + author)
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (firstMatchedTrack != null) {
                            TrackArt(
                                track = firstMatchedTrack,
                                modifier = Modifier.size(56.dp),
                                iconSize = 26.dp
                            )
                        } else {
                            NetworkImage(
                                url = remoteFirstThumb,
                                modifier = Modifier.size(56.dp),
                                iconSize = 26.dp
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = editableImportName.ifBlank { plan.playlistName },
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                modifier = Modifier.basicMarquee()
                            )
                            Text(
                                text = metaLine,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (!plan.author.isNullOrBlank()) {
                                Text(
                                    text = "by ${plan.author}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    modifier = Modifier.basicMarquee()
                                )
                            }
                            if (!plan.note.isNullOrBlank()) {
                                Text(
                                    text = "\"${plan.note}\"",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontStyle = FontStyle.Italic,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = editableImportName,
                    onValueChange = { editableImportName = it },
                    label = { Text("Playlist Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (willOverwriteExisting) {
                    Text(
                        text = "Note: A playlist with this name already exists and will be updated.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "• ${plan.matchedCount} already in your library (will skip download)",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (plan.missingDownloadableCount > 0) {
                        Text(
                            text = if (com.hyouka.quasarplayer.EditionConfig.HAS_DOWNLOADER) {
                                "• ${plan.missingDownloadableCount} missing (will download automatically)"
                            } else {
                                "• ${plan.missingDownloadableCount} missing (requires Full edition in Settings to download)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (com.hyouka.quasarplayer.EditionConfig.HAS_DOWNLOADER) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (plan.localOnlyCount > 0) {
                        Text(
                            text = "• ${plan.localOnlyCount} local-only (unavailable without audio files)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (com.hyouka.quasarplayer.EditionConfig.HAS_DOWNLOADER && plan.missingDownloadableCount > 0 && plan.matchedCount > 0) {
                    OutlinedButton(
                        onClick = {
                            val targetName = editableImportName.trim().ifEmpty { plan.playlistName }
                            onDismiss()
                            onImportStarted()
                            playlistImporter.importExistingOnly(targetName, plan) { count ->
                                scope.launch(Dispatchers.Main) {
                                    Toast.makeText(context, "Imported '$targetName' ($count existing tracks)", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Import Existing Only (${plan.matchedCount})")
                    }
                }
            }
        },
        confirmButton = {
            if (!com.hyouka.quasarplayer.EditionConfig.HAS_DOWNLOADER) {
                Button(
                    onClick = {
                        val targetName = editableImportName.trim().ifEmpty { plan.playlistName }
                        onDismiss()
                        onImportStarted()
                        playlistImporter.importExistingOnly(targetName, plan) { count ->
                            scope.launch(Dispatchers.Main) {
                                Toast.makeText(context, "Imported '$targetName' ($count existing tracks)", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    enabled = plan.matchedCount > 0
                ) {
                    Text("Import Existing (${plan.matchedCount})")
                }
            } else {
                Button(
                    onClick = {
                        val targetName = editableImportName.trim().ifEmpty { plan.playlistName }
                        onDismiss()
                        onImportStarted()
                        playlistImporter.startImport(targetName, plan) { result ->
                            scope.launch(Dispatchers.Main) {
                                Toast.makeText(
                                    context,
                                    "Imported '${result.playlistName}' (${result.matchedCount + result.downloadedCount} tracks)",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                        if (plan.missingDownloadableCount > 0) {
                            Toast.makeText(
                                context,
                                "Importing '$targetName' (${plan.missingDownloadableCount} downloading)...",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    enabled = plan.matchedCount > 0 || plan.missingDownloadableCount > 0
                ) {
                    Text(
                        if (plan.missingDownloadableCount > 0) "Import & Download (${plan.missingDownloadableCount})"
                        else "Import"
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

/**
 * Clickable report shown after a playlist import finishes: lists imported songs and failed tracks
 * with one-tap retry (individual or Retry All Failed).
 */
@Composable
fun ImportReportDialog(
    progress: PlaylistImportProgress,
    onRetryAllFailed: () -> Unit,
    onRetrySingle: (FailedImportEntry) -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("Import Summary")
                Text(
                    text = "\"${progress.playlistName}\"",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    modifier = Modifier.basicMarquee()
                )
            }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistChip(
                        onClick = {},
                        label = { Text("Imported (${progress.importedEntries.size})") },
                        leadingIcon = {
                            Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    )
                    if (progress.failedEntries.isNotEmpty()) {
                        AssistChip(
                            onClick = {},
                            label = {
                                Text(
                                    "Failed (${progress.failedEntries.size})",
                                    color = MaterialTheme.colorScheme.error
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        )
                    }
                }

                androidx.compose.foundation.lazy.LazyColumn(
                    modifier = Modifier.heightIn(max = 340.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (progress.failedEntries.isNotEmpty()) {
                        item(key = "header_failed") {
                            Text(
                                text = "Failed to import (${progress.failedEntries.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        items(
                            count = progress.failedEntries.size,
                            key = { idx -> "fail_${progress.failedEntries[idx].slotIndex}" }
                        ) { idx ->
                            val entry = progress.failedEntries[idx]
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        Icons.Default.ErrorOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = entry.displayTitle,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            modifier = Modifier.basicMarquee()
                                        )
                                        Text(
                                            text = entry.reason,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                                            maxLines = 1
                                        )
                                    }
                                    IconButton(
                                        onClick = { onRetrySingle(entry); onDismiss() },
                                        modifier = Modifier.size(36.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Refresh,
                                            contentDescription = "Retry",
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (progress.importedEntries.isNotEmpty()) {
                        item(key = "header_ok") {
                            Text(
                                text = "Imported (${progress.importedEntries.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = if (progress.failedEntries.isNotEmpty()) 6.dp else 0.dp)
                            )
                        }
                        items(
                            count = progress.importedEntries.size,
                            key = { idx -> "ok_${progress.importedEntries[idx].slotIndex}_${progress.importedEntries[idx].trackId}" }
                        ) { idx ->
                            val entry = progress.importedEntries[idx]
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = entry.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            modifier = Modifier.basicMarquee()
                                        )
                                        Text(
                                            text = "${entry.artist ?: "Unknown Artist"} • ${if (entry.wasAlreadyLocal) "Already in library" else "Downloaded"}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (progress.skippedLocalEntries.isNotEmpty()) {
                        item(key = "header_skip") {
                            Text(
                                text = "Local-only skipped (${progress.skippedLocalEntries.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp)
                            )
                        }
                        items(
                            count = progress.skippedLocalEntries.size,
                            key = { idx -> "skip_${progress.skippedLocalEntries[idx].slotIndex}" }
                        ) { idx ->
                            val entry = progress.skippedLocalEntries[idx]
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                    Text(entry.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                                    Text(
                                        text = "${entry.artist ?: "Unknown Artist"} • No online download link",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (progress.playlistName.isNotBlank()) {
                    OutlinedButton(onClick = { onOpenPlaylist(progress.playlistName); onDismiss() }) {
                        Text("Open")
                    }
                }
                if (progress.failedEntries.isNotEmpty()) {
                    Button(onClick = { onRetryAllFailed(); onDismiss() }) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Retry (${progress.failedEntries.size})")
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

private fun formatTrackMs(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "%d:%02d".format(minutes, seconds)
}

private fun formatPlaylistDurationLabel(totalMs: Long): String {
    if (totalMs <= 0L) return "0:00"
    val totalSeconds = totalMs / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return when {
        hours > 0L -> "%d hr %d min".format(hours, minutes)
        minutes > 0L -> "%d:%02d".format(minutes, seconds)
        else -> "%d sec".format(seconds)
    }
}
