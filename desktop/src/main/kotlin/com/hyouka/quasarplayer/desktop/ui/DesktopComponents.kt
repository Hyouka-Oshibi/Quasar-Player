package com.hyouka.quasarplayer.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hyouka.quasarplayer.data.FailedImportEntry
import com.hyouka.quasarplayer.data.ImportTrackSlot
import com.hyouka.quasarplayer.data.Playlist
import com.hyouka.quasarplayer.data.PlaylistImportPlan
import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.hyouka.quasarplayer.data.SharedTrack
import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.desktop.ActiveQueueTrackItem
import com.hyouka.quasarplayer.desktop.CompletedPlaylistImportReport
import com.hyouka.quasarplayer.desktop.DesktopDownloadTask
import com.hyouka.quasarplayer.desktop.DesktopImportState
import com.hyouka.quasarplayer.desktop.DesktopLibraryRepository
import com.hyouka.quasarplayer.desktop.DesktopNativeFilePicker
import com.hyouka.quasarplayer.desktop.QueueTrackStatus
import com.hyouka.quasarplayer.desktop.ToolStatus
import com.hyouka.quasarplayer.ui.artwork.ArtworkAspectHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Frame
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jetbrains.skia.Bitmap as SkiaBitmap
import org.jetbrains.skia.Canvas as SkiaCanvas
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface as SkiaSurface
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.io.File
import java.util.Collections
import java.util.concurrent.TimeUnit

/**
 * Unified corner-radius scale for Quasar Desktop:
 * - Small (8.dp): compact thumbnails & inner code boxes
 * - Control (12.dp): ALL search bars, text fields, buttons, chips, cards, banners, and popups
 * - Container (16.dp): large section cards, dialogs, and hero album artwork
 */
object QuasarShapes {
    val SmallRadius = 8.dp
    val ControlRadius = 12.dp
    val ContainerRadius = 16.dp

    val Small = RoundedCornerShape(SmallRadius)
    val Control = RoundedCornerShape(ControlRadius)
    val Container = RoundedCornerShape(ContainerRadius)

    val Material = Shapes(
        extraSmall = Control,
        small = Control,
        medium = Control,
        large = Container,
        extraLarge = Container
    )
}

val LocalDesktopForeground = compositionLocalOf { true }

object DesktopImageCache {
    private const val MAX_ENTRIES = 64
    private val map = Collections.synchronizedMap(
        object : LinkedHashMap<String, ImageBitmap>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean {
                return size > MAX_ENTRIES
            }
        }
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    fun get(pathOrUrl: String, maxDimPx: Int, trimLetterbox: Boolean = false): ImageBitmap? =
        map["$maxDimPx|${if (trimLetterbox) "T" else "F"}|$pathOrUrl"]

    suspend fun load(pathOrUrl: String, maxDimPx: Int, trimLetterbox: Boolean = false): ImageBitmap? {
        val cacheKey = "$maxDimPx|${if (trimLetterbox) "T" else "F"}|$pathOrUrl"
        map[cacheKey]?.let { return it }
        return withContext(Dispatchers.IO) {
            try {
                val bytes = if (pathOrUrl.startsWith("http://") || pathOrUrl.startsWith("https://")) {
                    val req = Request.Builder().url(pathOrUrl).build()
                    client.newCall(req).execute().use { res ->
                        if (res.isSuccessful) res.body?.bytes() else null
                    }
                } else {
                    val f = File(pathOrUrl)
                    if (f.exists() && f.isFile) f.readBytes() else null
                } ?: return@withContext null

                val bitmap = decodeDownscaled(bytes, maxDimPx, trimLetterbox) ?: return@withContext null
                map[cacheKey] = bitmap
                bitmap
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun decodeDownscaled(
        bytes: ByteArray,
        maxDimPx: Int,
        trimLetterbox: Boolean
    ): ImageBitmap? {
        val decoded = SkiaImage.makeFromEncoded(bytes)
        return try {
            val srcW = decoded.width
            val srcH = decoded.height
            if (srcW <= 0 || srcH <= 0) return null

            var cropLeft = 0f
            var cropTop = 0f
            var cropW = srcW.toFloat()
            var cropH = srcH.toFloat()

            if (trimLetterbox && srcW >= 48 && srcH >= 48) {
                val sampleScale = 192f / maxOf(srcW, srcH).toFloat()
                val sampleW = (srcW * sampleScale).toInt().coerceIn(48, srcW)
                val sampleH = (srcH * sampleScale).toInt().coerceIn(48, srcH)
                val sampleBmp = SkiaBitmap()
                try {
                    sampleBmp.allocPixels(ImageInfo.makeN32Premul(sampleW, sampleH))
                    val canvas = SkiaCanvas(sampleBmp)
                    canvas.drawImageRect(
                        image = decoded,
                        src = SkiaRect.makeWH(srcW.toFloat(), srcH.toFloat()),
                        dst = SkiaRect.makeWH(sampleW.toFloat(), sampleH.toFloat()),
                        samplingMode = SamplingMode.LINEAR,
                        paint = null,
                        strict = true
                    )
                    val bounds = ArtworkAspectHelper.detectLetterboxCrop(sampleW, sampleH) { x, y ->
                        sampleBmp.getColor(x, y)
                    }
                    if (!bounds.isFullFrame) {
                        val invX = srcW.toFloat() / sampleW.toFloat()
                        val invY = srcH.toFloat() / sampleH.toFloat()
                        cropLeft = (bounds.left * invX).coerceIn(0f, srcW.toFloat() - 1f)
                        cropTop = (bounds.top * invY).coerceIn(0f, srcH.toFloat() - 1f)
                        cropW = (bounds.width * invX).coerceIn(1f, srcW.toFloat() - cropLeft)
                        cropH = (bounds.height * invY).coerceIn(1f, srcH.toFloat() - cropTop)
                    }
                } finally {
                    sampleBmp.close()
                }
            }

            val needsCrop = cropLeft > 0.5f || cropTop > 0.5f || cropW < srcW - 0.5f || cropH < srcH - 0.5f
            if (!needsCrop && srcW <= maxDimPx && srcH <= maxDimPx) {
                decoded.toComposeImageBitmap()
            } else {
                val scale = (maxDimPx.toFloat() / maxOf(cropW, cropH)).coerceAtMost(1f)
                val dstW = (cropW * scale).toInt().coerceAtLeast(1)
                val dstH = (cropH * scale).toInt().coerceAtLeast(1)
                SkiaSurface.makeRasterN32Premul(dstW, dstH).use { surface ->
                    surface.canvas.drawImageRect(
                        image = decoded,
                        src = SkiaRect.makeXYWH(cropLeft, cropTop, cropW, cropH),
                        dst = SkiaRect.makeWH(dstW.toFloat(), dstH.toFloat()),
                        samplingMode = SamplingMode.LINEAR,
                        paint = null,
                        strict = true
                    )
                    surface.makeImageSnapshot().use { snapshot ->
                        snapshot.toComposeImageBitmap()
                    }
                }
            }
        } finally {
            decoded.close()
        }
    }
}

@Composable
fun DesktopTrackArt(
    pathOrUrl: String?,
    size: Dp,
    cornerRadius: Dp = QuasarShapes.SmallRadius,
    modifier: Modifier = Modifier
) {
    val isForeground = LocalDesktopForeground.current
    // Keep list thumbnails tiny in RAM (128px = ~64KB) while hero cover art stays crisp (512px = ~1MB)
    val maxDimPx = if (size <= 80.dp) 128 else 512
    var bitmap by remember(pathOrUrl, maxDimPx) {
        mutableStateOf(pathOrUrl?.let { DesktopImageCache.get(it, maxDimPx) })
    }

    LaunchedEffect(pathOrUrl, maxDimPx, isForeground) {
        if (!isForeground) return@LaunchedEffect
        if (!pathOrUrl.isNullOrBlank() && bitmap == null) {
            bitmap = DesktopImageCache.load(pathOrUrl, maxDimPx)
        }
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(cornerRadius))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        val img = bitmap
        if (img != null) {
            Image(
                bitmap = img,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = Icons.Default.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size((size.value * 0.48f).dp.coerceIn(18.dp, 64.dp))
            )
        }
    }
}

fun formatDurationMs(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSec = ms / 1000L
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, mins, secs)
    } else {
        "%d:%02d".format(mins, secs)
    }
}

fun formatTotalDuration(ms: Long): String {
    if (ms <= 0L) return "0m"
    val totalMin = ms / 60000L
    val hours = totalMin / 60L
    val mins = totalMin % 60L
    return when {
        hours > 0L && mins > 0L -> "${hours}h ${mins}m"
        hours > 0L -> "${hours}h"
        else -> "${mins.coerceAtLeast(1)}m"
    }
}

fun copyToClipboard(text: String) {
    try {
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        clipboard.setContents(StringSelection(text), null)
    } catch (e: Exception) {
        e.printStackTrace()
    }
}

fun readClipboardText(): String? {
    return try {
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        if (clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor)) {
            clipboard.getData(DataFlavor.stringFlavor) as? String
        } else null
    } catch (_: Exception) {
        null
    }
}

@Composable
fun DesktopCreateOrEditPlaylistDialog(
    title: String,
    initialName: String = "",
    initialAuthor: String = "",
    initialNote: String = "",
    confirmLabel: String = "Save",
    onDismiss: () -> Unit,
    onConfirm: (name: String, author: String?, note: String?) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var author by remember { mutableStateOf(initialAuthor) }
    var note by remember { mutableStateOf(initialNote) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = QuasarShapes.Container,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Playlist name") },
                    singleLine = true,
                    shape = QuasarShapes.Control,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = author,
                    onValueChange = { author = it.take(60) },
                    label = { Text("Author (optional)") },
                    singleLine = true,
                    shape = QuasarShapes.Control,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(140) },
                    label = { Text("Note (optional)") },
                    maxLines = 3,
                    shape = QuasarShapes.Control,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = name.trim()
                    if (trimmed.isNotEmpty()) {
                        onConfirm(trimmed, author.trim().ifEmpty { null }, note.trim().ifEmpty { null })
                    }
                },
                enabled = name.trim().isNotEmpty(),
                shape = QuasarShapes.Control
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = QuasarShapes.Control) { Text("Cancel") }
        }
    )
}

@Composable
fun DesktopRenameTrackDialog(
    track: Track,
    onDismiss: () -> Unit,
    onConfirm: (newTitle: String, newArtist: String?) -> Unit
) {
    var title by remember { mutableStateOf(track.title) }
    var artist by remember { mutableStateOf(track.artist.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = QuasarShapes.Container,
        title = { Text("Rename Track") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title") },
                    singleLine = true,
                    shape = QuasarShapes.Control,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = artist,
                    onValueChange = { artist = it },
                    label = { Text("Artist") },
                    singleLine = true,
                    shape = QuasarShapes.Control,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(title.trim(), artist.trim().ifEmpty { null }) },
                enabled = title.trim().isNotEmpty(),
                shape = QuasarShapes.Control
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = QuasarShapes.Control) { Text("Cancel") }
        }
    )
}

@Composable
fun DesktopAddToPlaylistDialog(
    playlists: List<Playlist>,
    trackCount: Int,
    onDismiss: () -> Unit,
    onSelectPlaylist: (Playlist) -> Unit,
    onCreateNewPlaylist: (String) -> Unit
) {
    var newName by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = QuasarShapes.Container,
        title = { Text("Add $trackCount ${if (trackCount == 1) "track" else "tracks"} to playlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.widthIn(min = 320.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("New playlist") },
                        singleLine = true,
                        shape = QuasarShapes.Control,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalIconButton(
                        onClick = {
                            val trimmed = newName.trim()
                            if (trimmed.isNotEmpty()) {
                                onCreateNewPlaylist(trimmed)
                            }
                        },
                        enabled = newName.trim().isNotEmpty(),
                        shape = QuasarShapes.Control,
                        modifier = Modifier.padding(top = 6.dp).size(52.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Create")
                    }
                }
                HorizontalDivider()
                if (playlists.isEmpty()) {
                    Text(
                        "No playlists yet. Create one above.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 260.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(playlists, key = { it.name }) { playlist ->
                            val count = playlist.trackIds.size
                            ListItem(
                                headlineContent = { Text(playlist.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                supportingContent = { Text("$count ${if (count == 1) "track" else "tracks"}") },
                                leadingContent = { Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null) },
                                colors = ListItemDefaults.colors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f)
                                ),
                                modifier = Modifier
                                    .clip(QuasarShapes.Control)
                                    .clickable { onSelectPlaylist(playlist) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss, shape = QuasarShapes.Control) { Text("Close") }
        }
    )
}


@Composable
fun DesktopPickSongsForPlaylistDialog(
    playlistName: String,
    allTracks: List<Track>,
    existingTrackIds: Set<String>,
    onDismiss: () -> Unit,
    onConfirmAdd: (List<Track>) -> Unit
) {
    var filter by remember { mutableStateOf("") }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }

    val availableTracks = remember(allTracks, existingTrackIds, filter) {
        val q = filter.trim().lowercase()
        allTracks.filter { track ->
            track.id !in existingTrackIds && (
                q.isEmpty() ||
                    track.title.lowercase().contains(q) ||
                    (track.artist?.lowercase()?.contains(q) == true)
                )
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = QuasarShapes.Container,
        title = { Text("Add songs to \"$playlistName\"", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.widthIn(min = 380.dp, max = 460.dp)
            ) {
                OutlinedTextField(
                    value = filter,
                    onValueChange = { filter = it },
                    placeholder = { Text("Filter library tracks...") },
                    singleLine = true,
                    shape = QuasarShapes.Control,
                    modifier = Modifier.fillMaxWidth()
                )

                if (availableTracks.isEmpty()) {
                    Text(
                        text = if (allTracks.all { it.id in existingTrackIds }) {
                            "Every track in your library is already in this playlist."
                        } else {
                            "No matching tracks found."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(availableTracks, key = { it.id }) { track ->
                            val checked = track.id in selectedIds
                            Surface(
                                shape = QuasarShapes.Control,
                                color = if (checked) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                                else MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(QuasarShapes.Control)
                                    .clickable {
                                        selectedIds = if (checked) selectedIds - track.id else selectedIds + track.id
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = {
                                            selectedIds = if (checked) selectedIds - track.id else selectedIds + track.id
                                        }
                                    )
                                    DesktopTrackArt(
                                        pathOrUrl = track.artworkPath,
                                        size = 40.dp,
                                        cornerRadius = QuasarShapes.SmallRadius
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            track.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            track.artist ?: "Unknown Artist",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                shape = QuasarShapes.Control,
                enabled = selectedIds.isNotEmpty(),
                onClick = {
                    val chosen = allTracks.filter { it.id in selectedIds }
                    onConfirmAdd(chosen)
                    onDismiss()
                }
            ) {
                Text(if (selectedIds.isEmpty()) "Add" else "Add (${selectedIds.size})")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = QuasarShapes.Control) { Text("Cancel") }
        }
    )
}

@Composable
fun DesktopFindInPlaylistsDialog(
    track: Track,
    matchingPlaylists: List<Playlist>,
    onDismiss: () -> Unit,
    onOpenPlaylist: (Playlist) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = QuasarShapes.Container,
        title = { Text("Playlists containing \"${track.title}\"", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            if (matchingPlaylists.isEmpty()) {
                Text(
                    "This track is not in any playlist yet.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 280.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(matchingPlaylists, key = { it.name }) { pl ->
                        val count = pl.trackIds.size
                        ListItem(
                            headlineContent = { Text(pl.name) },
                            supportingContent = { Text("$count ${if (count == 1) "track" else "tracks"}") },
                            leadingContent = { Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null) },
                            colors = ListItemDefaults.colors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f)
                            ),
                            modifier = Modifier
                                .clip(QuasarShapes.Control)
                                .clickable { onOpenPlaylist(pl) }
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss, shape = QuasarShapes.Control) { Text("Close") }
        }
    )
}


@Composable
fun DesktopSharePlaylistDialog(
    playlist: Playlist,
    tracks: List<Track>,
    defaultAuthor: String,
    libraryRepository: DesktopLibraryRepository,
    onAuthorUsed: (String) -> Unit,
    onCopied: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var author by remember { mutableStateOf(playlist.author ?: defaultAuthor) }
    var note by remember { mutableStateOf(playlist.note.orEmpty()) }

    val encoded = remember(playlist, tracks, author, note) {
        PlaylistShareCodec.encode(
            playlistName = playlist.name,
            tracks = tracks,
            author = author.trim().ifEmpty { null },
            note = note.trim().ifEmpty { null },
            readPurl = { libraryRepository.readPurlFromTrack(it) }
        )
    }

    val shareMessage = remember(playlist.name, author, note, encoded.code) {
        PlaylistShareCodec.formatShareMessage(
            playlistName = playlist.name,
            author = author.trim().ifEmpty { null },
            note = note.trim().ifEmpty { null },
            code = encoded.code
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = QuasarShapes.Container,
        title = { Text("Share \"${playlist.name}\"") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.widthIn(min = 380.dp)) {
                Text(
                    "${encoded.totalCount} tracks (${encoded.downloadableCount} online-linked, ${encoded.localOnlyCount} local-only)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = author,
                    onValueChange = { author = it.take(60) },
                    label = { Text("Author (optional)") },
                    singleLine = true,
                    shape = QuasarShapes.Control,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(140) },
                    label = { Text("Note (optional)") },
                    maxLines = 2,
                    shape = QuasarShapes.Control,
                    modifier = Modifier.fillMaxWidth()
                )
                Surface(
                    shape = QuasarShapes.Small,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = encoded.code.take(160) + if (encoded.code.length > 160) "..." else "",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    shape = QuasarShapes.Control,
                    onClick = {
                        if (author.isNotBlank()) onAuthorUsed(author.trim())
                        copyToClipboard(encoded.code)
                        onCopied("Playlist code copied")
                        onDismiss()
                    }
                ) {
                    Text("Code Only")
                }
                Button(
                    shape = QuasarShapes.Control,
                    onClick = {
                        if (author.isNotBlank()) onAuthorUsed(author.trim())
                        copyToClipboard(shareMessage)
                        onCopied("Share message copied to clipboard")
                        onDismiss()
                    }
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy Message")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = QuasarShapes.Control) { Text("Close") }
        }
    )
}


@Composable
fun DesktopImportPlaylistDialog(
    initialText: String = "",
    libraryTracks: List<Track>,
    libraryRepository: DesktopLibraryRepository,
    sourceExtractor: com.hyouka.quasarplayer.desktop.DesktopSourceExtractor,
    toolStatus: ToolStatus = ToolStatus(),
    parentWindow: Frame? = null,
    lastImportDirectory: String = "",
    isCurrentlyImporting: Boolean = false,
    queuedCount: Int = 0,
    onRememberImportDirectory: (String) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onDismiss: () -> Unit,
    onConfirmImports: (items: List<Triple<PlaylistImportPlan, String, Boolean>>) -> Unit
) {
    val scope = rememberCoroutineScope()
    var rawInput by remember { mutableStateOf(initialText) }
    val decodedCode = remember(rawInput) { PlaylistShareCodec.decode(rawInput) }
    val externalLink = remember(rawInput, decodedCode) {
        if (decodedCode == null) com.hyouka.quasarplayer.data.ExternalPlaylistParser.detectPlaylistUrl(rawInput) else null
    }
    var externalSharedList by remember { mutableStateOf<List<com.hyouka.quasarplayer.data.SharedPlaylist>>(emptyList()) }
    var externalLoading by remember { mutableStateOf(false) }
    var externalError by remember { mutableStateOf<String?>(null) }
    var isPickingFiles by remember { mutableStateOf(false) }

    val missingTools = remember(toolStatus) {
        buildList {
            if (!toolStatus.hasYtDlp) add("yt-dlp")
            if (!toolStatus.hasFfmpeg) add("ffmpeg")
        }
    }

    LaunchedEffect(externalLink, toolStatus.hasYtDlp) {
        if (externalLink == null) {
            externalLoading = false
            externalError = null
            if (decodedCode != null) externalSharedList = emptyList()
            return@LaunchedEffect
        }
        val needsYtDlp = externalLink.platform != com.hyouka.quasarplayer.data.ExternalPlaylistPlatform.SPOTIFY
        if (needsYtDlp && !toolStatus.hasYtDlp) {
            externalSharedList = emptyList()
            externalLoading = false
            externalError = "yt-dlp is not installed. Install yt-dlp in Settings to load online playlist links."
            return@LaunchedEffect
        }
        externalSharedList = emptyList()
        externalError = null
        externalLoading = true
        val res = sourceExtractor.extractExternalPlaylist(externalLink)
        externalLoading = false
        res.onSuccess { externalSharedList = listOf(it) }
            .onFailure { externalError = it.message ?: "Failed to load playlist" }
    }

    val effectiveSharedList = remember(decodedCode, externalSharedList) {
        if (decodedCode != null) listOf(decodedCode) else externalSharedList
    }
    val plans = remember(effectiveSharedList, libraryTracks) {
        effectiveSharedList.map { shared ->
            PlaylistShareCodec.buildImportPlan(
                shared = shared,
                libraryTracks = libraryTracks,
                readPurl = { track -> libraryRepository.readPurlFromTrack(track) }
            )
        }
    }
    val singlePlan = plans.singleOrNull()
    var customName by remember(singlePlan?.playlistName) { mutableStateOf(singlePlan?.playlistName.orEmpty()) }

    val totalMissingDownloads = remember(plans) { plans.sumOf { it.missingDownloadableCount } }
    val totalMatched = remember(plans) { plans.sumOf { it.matchedCount } }
    val blockedByMissingTools = totalMissingDownloads > 0 && missingTools.isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = QuasarShapes.Container,
        title = {
            Column {
                Text("Import Playlist")
                if (isCurrentlyImporting || queuedCount > 0) {
                    Text(
                        if (queuedCount > 0) "An import is active ($queuedCount queued) — new imports will stack in queue."
                        else "An import is active — new imports will queue right after it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.widthIn(min = 400.dp, max = 500.dp)) {
                if (missingTools.isNotEmpty()) {
                    Surface(
                        shape = QuasarShapes.Control,
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Default.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Missing ${missingTools.joinToString(" and ")}",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    "Downloading missing songs requires both yt-dlp and ffmpeg. You can still match local tracks or install them in Settings.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                            FilledTonalButton(
                                shape = QuasarShapes.Control,
                                onClick = {
                                    onDismiss()
                                    onOpenSettings()
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.handCursor()
                            ) {
                                Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Settings")
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = rawInput,
                    onValueChange = {
                        rawInput = it
                        if (it.isBlank()) {
                            externalSharedList = emptyList()
                            externalError = null
                        }
                    },
                    label = { Text("Paste QPL share code or playlist link") },
                    maxLines = 4,
                    shape = QuasarShapes.Control,
                    trailingIcon = {
                        IconButton(onClick = {
                            readClipboardText()?.let { rawInput = it }
                        }) {
                            Icon(Icons.Default.ContentPaste, contentDescription = "Paste")
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedButton(
                    enabled = !isPickingFiles,
                    onClick = {
                        isPickingFiles = true
                        scope.launch {
                            val startDir = DesktopNativeFilePicker.resolveStartDirectory(
                                lastImportDirectory,
                                libraryRepository.musicDir.absolutePath
                            )
                            val files = withContext(Dispatchers.IO) {
                                DesktopNativeFilePicker.pickFiles(
                                    parent = parentWindow,
                                    title = "Select CSV Playlist(s)",
                                    initialDirectory = startDir,
                                    extensions = listOf("csv"),
                                    filterDescription = "CSV Playlist Files (*.csv)",
                                    allowMultiple = true
                                )
                            }
                            isPickingFiles = false
                            if (files.isNotEmpty()) {
                                files.first().parentFile?.absolutePath?.let(onRememberImportDirectory)
                                val parsedList = mutableListOf<com.hyouka.quasarplayer.data.SharedPlaylist>()
                                val failedNames = mutableListOf<String>()
                                withContext(Dispatchers.IO) {
                                    for (file in files) {
                                        try {
                                            val parsed = com.hyouka.quasarplayer.data.ExternalPlaylistParser.parseCsvPlaylist(
                                                csvContent = file.readText(Charsets.UTF_8),
                                                fallbackName = file.name
                                            )
                                            if (parsed != null) parsedList.add(parsed)
                                            else failedNames.add(file.name)
                                        } catch (_: Exception) {
                                            failedNames.add(file.name)
                                        }
                                    }
                                }
                                if (parsedList.isNotEmpty()) {
                                    rawInput = ""
                                    externalSharedList = parsedList
                                    externalError = if (failedNames.isNotEmpty()) {
                                        "Skipped unreadable CSV(s): ${failedNames.joinToString(", ")}"
                                    } else {
                                        null
                                    }
                                } else {
                                    externalSharedList = emptyList()
                                    externalError = "Could not find track columns in ${failedNames.joinToString(", ")}"
                                }
                            }
                        }
                    },
                    shape = QuasarShapes.Control,
                    modifier = Modifier.fillMaxWidth().handCursor()
                ) {
                    Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (isPickingFiles) "Opening file browser..." else "Import from CSV (1 or more)")
                }

                if (externalLoading) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            "Fetching playlist...",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                } else if (singlePlan != null) {
                    OutlinedTextField(
                        value = customName,
                        onValueChange = { customName = it },
                        label = { Text("Playlist name") },
                        singleLine = true,
                        shape = QuasarShapes.Control,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Surface(
                        shape = QuasarShapes.Control,
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (!singlePlan.author.isNullOrBlank()) {
                                Text("By ${singlePlan.author}", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            }
                            if (!singlePlan.note.isNullOrBlank()) {
                                Text("\"${singlePlan.note}\"", style = MaterialTheme.typography.bodySmall)
                            }
                            Text(
                                "${singlePlan.slots.size} tracks • ${singlePlan.matchedCount} already in library • ${singlePlan.missingDownloadableCount} to download" +
                                    if (singlePlan.localOnlyCount > 0) " • ${singlePlan.localOnlyCount} local-only" else "",
                                style = MaterialTheme.typography.bodySmall
                            )
                            if (singlePlan.estimatedTotalDurationMs > 0L) {
                                Text(
                                    "Approx. ${formatTotalDuration(singlePlan.estimatedTotalDurationMs)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                                )
                            }
                        }
                    }
                } else if (plans.size > 1) {
                    Surface(
                        shape = QuasarShapes.Control,
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "${plans.size} CSV playlists selected • $totalMatched already in library • $totalMissingDownloads to download",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            LazyColumn(
                                modifier = Modifier.heightIn(max = 170.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                items(plans.indices.toList()) { i ->
                                    val p = plans[i]
                                    Text(
                                        "${i + 1}. ${p.playlistName} (${p.slots.size} tracks, ${p.missingDownloadableCount} to download)",
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                if (!externalError.isNullOrBlank()) {
                    Text(
                        externalError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                } else if (plans.isEmpty() && rawInput.isNotBlank() && !externalLoading) {
                    Text(
                        "No valid Quasar share code (QPL1 / QPL2) or playlist link found.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (blockedByMissingTools && totalMatched > 0) {
                    OutlinedButton(
                        shape = QuasarShapes.Control,
                        onClick = {
                            val items = if (singlePlan != null) {
                                listOf(Triple(singlePlan, customName.trim().ifEmpty { singlePlan.playlistName }, true))
                            } else {
                                plans.map { Triple(it, it.playlistName, true) }
                            }
                            onConfirmImports(items)
                            onDismiss()
                        },
                        modifier = Modifier.handCursor()
                    ) {
                        Text("Import Local Only ($totalMatched)")
                    }
                }

                val actionVerb = if (isCurrentlyImporting || queuedCount > 0) "Queue" else "Import"
                Button(
                    shape = QuasarShapes.Control,
                    onClick = {
                        if (blockedByMissingTools) {
                            onDismiss()
                            onOpenSettings()
                        } else if (plans.isNotEmpty()) {
                            val items = if (singlePlan != null) {
                                listOf(Triple(singlePlan, customName.trim().ifEmpty { singlePlan.playlistName }, false))
                            } else {
                                plans.map { Triple(it, it.playlistName, false) }
                            }
                            onConfirmImports(items)
                            onDismiss()
                        }
                    },
                    enabled = plans.isNotEmpty() && (!blockedByMissingTools || missingTools.isNotEmpty()),
                    modifier = Modifier.handCursor()
                ) {
                    Text(
                        when {
                            blockedByMissingTools -> "Install ${missingTools.joinToString(" & ")}"
                            plans.size > 1 -> "$actionVerb All (${plans.size})"
                            else -> actionVerb
                        }
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = QuasarShapes.Control) { Text("Cancel") }
        }
    )
}

@Composable
fun DesktopSharedTrackDialog(
    sharedTrack: SharedTrack,
    slot: ImportTrackSlot,
    onDismiss: () -> Unit,
    onPlayExisting: (Track) -> Unit,
    onDownloadMissing: (SharedTrack) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = QuasarShapes.Container,
        title = { Text("Shared Song Detected") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(sharedTrack.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                when (slot) {
                    is ImportTrackSlot.Matched -> {
                        Text(
                            "Already in your library as \"${slot.existingTrack.title}\".",
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    is ImportTrackSlot.MissingDownloadable -> {
                        Text(
                            "Not in your library yet. Download it now to add it locally.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    is ImportTrackSlot.MissingLocalOnly -> {
                        Text(
                            "This shared track was local-only and has no online download link.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        },
        confirmButton = {
            when (slot) {
                is ImportTrackSlot.Matched -> {
                    Button(shape = QuasarShapes.Control, onClick = { onPlayExisting(slot.existingTrack); onDismiss() }) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Play Now")
                    }
                }
                is ImportTrackSlot.MissingDownloadable -> {
                    Button(shape = QuasarShapes.Control, onClick = { onDownloadMissing(sharedTrack); onDismiss() }) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Download")
                    }
                }
                is ImportTrackSlot.MissingLocalOnly -> {}
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = QuasarShapes.Control) { Text("Close") }
        }
    )
}

@Composable
fun DesktopImportReportDialog(
    state: DesktopImportState,
    onRetryAllFailed: (reportId: String) -> Unit,
    onRetrySingle: (reportId: String, entry: FailedImportEntry) -> Unit,
    onDismissReport: (reportId: String) -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val reports = state.completedReports.ifEmpty {
        if (state.playlistName.isNotBlank() || state.importedEntries.isNotEmpty() || state.failedEntries.isNotEmpty()) {
            listOf(
                CompletedPlaylistImportReport(
                    id = "legacy",
                    playlistName = state.playlistName,
                    totalSlots = state.totalSlots,
                    summaryMessage = state.summaryMessage.orEmpty(),
                    importedEntries = state.importedEntries,
                    failedEntries = state.failedEntries,
                    skippedLocalEntries = state.skippedLocalEntries
                )
            )
        } else emptyList()
    }

    var selectedReportId by remember(reports.map { it.id }) {
        mutableStateOf(
            reports.firstOrNull { it.id == reports.lastOrNull()?.id }?.id
                ?: reports.lastOrNull()?.id
        )
    }
    val activeReport = reports.firstOrNull { it.id == selectedReportId } ?: reports.lastOrNull()

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = QuasarShapes.Container,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    if (reports.size > 1) "Import Summary (${reports.size} playlists)" else "Import Summary",
                    fontWeight = FontWeight.Bold
                )
                if (activeReport != null) {
                    Text(
                        "\"${activeReport.playlistName}\"",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.widthIn(min = 430.dp, max = 540.dp)
            ) {
                if (reports.size > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        reports.takeLast(5).forEach { rep ->
                            val isSelected = rep.id == activeReport?.id
                            FilterChip(
                                selected = isSelected,
                                onClick = { selectedReportId = rep.id },
                                shape = QuasarShapes.Control,
                                label = {
                                    Text(
                                        if (rep.failedEntries.isNotEmpty()) "${rep.playlistName} (${rep.failedEntries.size} err)"
                                        else rep.playlistName,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.weight(1f, fill = false).handCursor()
                            )
                        }
                    }
                }

                if (activeReport != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        AssistChip(
                            onClick = {},
                            shape = QuasarShapes.Control,
                            label = { Text("Imported (${activeReport.importedEntries.size})") },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        )
                        if (activeReport.failedEntries.isNotEmpty()) {
                            AssistChip(
                                onClick = {},
                                shape = QuasarShapes.Control,
                                label = { Text("Failed (${activeReport.failedEntries.size})", color = MaterialTheme.colorScheme.error) },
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
                        Spacer(Modifier.weight(1f))
                        if (reports.size > 1) {
                            IconButton(
                                onClick = { onDismissReport(activeReport.id) },
                                modifier = Modifier.size(28.dp).handCursor()
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Dismiss this report", modifier = Modifier.size(16.dp))
                            }
                        }
                    }

                    LazyColumn(
                        modifier = Modifier.heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (activeReport.failedEntries.isNotEmpty()) {
                            item(key = "header_failed_${activeReport.id}") {
                                Text(
                                    "Failed to import (${activeReport.failedEntries.size})",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.error,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(top = 2.dp)
                                )
                            }
                            items(activeReport.failedEntries, key = { "fail_${activeReport.id}_${it.slotIndex}" }) { entry ->
                                Surface(
                                    shape = QuasarShapes.Control,
                                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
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
                                                entry.displayTitle,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                entry.reason,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        FilledTonalIconButton(
                                            onClick = { onRetrySingle(activeReport.id, entry); onDismiss() },
                                            shape = QuasarShapes.Control,
                                            modifier = Modifier.size(34.dp).handCursor()
                                        ) {
                                            Icon(Icons.Default.Refresh, contentDescription = "Retry", modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                        }

                        if (activeReport.importedEntries.isNotEmpty()) {
                            item(key = "header_imported_${activeReport.id}") {
                                Text(
                                    "Imported (${activeReport.importedEntries.size})",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(top = if (activeReport.failedEntries.isNotEmpty()) 8.dp else 2.dp)
                                )
                            }
                            items(activeReport.importedEntries, key = { "ok_${activeReport.id}_${it.slotIndex}_${it.trackId}" }) { entry ->
                                Surface(
                                    shape = QuasarShapes.Control,
                                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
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
                                                entry.title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                buildString {
                                                    append(entry.artist ?: "Unknown Artist")
                                                    append(if (entry.wasAlreadyLocal) " • Already in library" else " • Downloaded")
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (activeReport.skippedLocalEntries.isNotEmpty()) {
                            item(key = "header_skipped_${activeReport.id}") {
                                Text(
                                    "Skipped (${activeReport.skippedLocalEntries.size})",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(top = 8.dp)
                                )
                            }
                            items(activeReport.skippedLocalEntries, key = { "skip_${activeReport.id}_${it.slotIndex}" }) { entry ->
                                Surface(
                                    shape = QuasarShapes.Control,
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                        Text(entry.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "${entry.artist ?: "Unknown Artist"} • Not downloaded",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (activeReport != null && activeReport.playlistName.isNotBlank()) {
                    OutlinedButton(
                        shape = QuasarShapes.Control,
                        onClick = { onOpenPlaylist(activeReport.playlistName); onDismiss() },
                        modifier = Modifier.handCursor()
                    ) { Text("Open Playlist") }
                }
                if (activeReport != null && activeReport.failedEntries.isNotEmpty()) {
                    Button(
                        shape = QuasarShapes.Control,
                        onClick = { onRetryAllFailed(activeReport.id); onDismiss() },
                        modifier = Modifier.handCursor()
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Retry Failed (${activeReport.failedEntries.size})")
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = QuasarShapes.Control, modifier = Modifier.handCursor()) { Text("Close") }
        }
    )
}

@Composable
fun DesktopActiveQueueDialog(
    importState: DesktopImportState,
    activeDownloads: List<DesktopDownloadTask>,
    onRemoveQueuedImport: (queueId: String) -> Unit,
    onCancelAll: () -> Unit,
    onDismiss: () -> Unit
) {
    val standaloneDownloads = remember(activeDownloads) { activeDownloads.filterNot { it.fromPlaylistImport } }
    val activePlaylistDownloadTask = remember(activeDownloads) { activeDownloads.firstOrNull { it.fromPlaylistImport } }
    val hasSingleSection = standaloneDownloads.isNotEmpty()
    val hasActivePlaylistSection = importState.isImporting
    val hasStackedSection = importState.queuedImports.isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = QuasarShapes.Container,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Download & Import Queue", fontWeight = FontWeight.Bold)
                val subtitle = buildList {
                    if (standaloneDownloads.isNotEmpty()) {
                        add("${standaloneDownloads.size} single ${if (standaloneDownloads.size == 1) "song" else "songs"}")
                    }
                    if (importState.isImporting) {
                        add("Importing \"${importState.playlistName}\" (${importState.completedDownloads}/${importState.totalDownloads})")
                    }
                    if (importState.queuedImports.isNotEmpty()) {
                        add("${importState.queuedImports.size} playlist${if (importState.queuedImports.size == 1) "" else "s"} queued")
                    }
                }.joinToString(" • ").ifEmpty { "No active downloads" }
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            LazyColumn(
                modifier = Modifier.widthIn(min = 440.dp, max = 560.dp).heightIn(max = 430.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!hasSingleSection && !hasActivePlaylistSection && !hasStackedSection) {
                    item(key = "empty_queue") {
                        Text(
                            "All downloads and playlist imports have finished.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Section 1: Single Song Downloads
                if (hasSingleSection) {
                    item(key = "header_single") {
                        Text(
                            "Single Song Downloads (${standaloneDownloads.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    items(standaloneDownloads, key = { "single_${it.id}" }) { task ->
                        Surface(
                            shape = QuasarShapes.Control,
                            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Download,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        task.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        task.status,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (task.progress >= 0f) {
                                    LinearProgressIndicator(
                                        progress = { task.progress.coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                } else {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }
                }

                if (hasSingleSection && (hasActivePlaylistSection || hasStackedSection)) {
                    item(key = "sep_single_playlist") {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    }
                }

                // Section 2: Current Playlist Import & its live song queue
                if (hasActivePlaylistSection) {
                    item(key = "header_active_pl") {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "Playlist: \"${importState.playlistName}\" (${importState.completedDownloads}/${importState.totalDownloads})",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val batchProgress = if (importState.totalDownloads > 0) {
                                importState.completedDownloads.toFloat() / importState.totalDownloads.toFloat()
                            } else 0f
                            LinearProgressIndicator(progress = { batchProgress }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                    items(importState.activeQueueTracks, key = { "aq_${it.slotIndex}_${it.title}" }) { item: ActiveQueueTrackItem ->
                        val bgColor = when (item.status) {
                            QueueTrackStatus.DOWNLOADING -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            QueueTrackStatus.FAILED -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                            QueueTrackStatus.COMPLETED, QueueTrackStatus.ALREADY_LOCAL ->
                                MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.45f)
                            QueueTrackStatus.WAITING -> MaterialTheme.colorScheme.surfaceContainerLow
                        }
                        Surface(
                            shape = QuasarShapes.Control,
                            color = bgColor,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    when (item.status) {
                                        QueueTrackStatus.DOWNLOADING -> CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp
                                        )
                                        QueueTrackStatus.WAITING -> Icon(
                                            Icons.Default.Schedule,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        QueueTrackStatus.COMPLETED, QueueTrackStatus.ALREADY_LOCAL -> Icon(
                                            Icons.Default.CheckCircle,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        QueueTrackStatus.FAILED -> Icon(
                                            Icons.Default.ErrorOutline,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            item.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (item.status == QueueTrackStatus.DOWNLOADING) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val statusLine = when (item.status) {
                                            QueueTrackStatus.DOWNLOADING -> activePlaylistDownloadTask?.status ?: item.detail ?: "Downloading..."
                                            QueueTrackStatus.WAITING -> "Waiting in queue"
                                            QueueTrackStatus.COMPLETED -> item.detail ?: "Downloaded"
                                            QueueTrackStatus.ALREADY_LOCAL -> item.detail ?: "Already in library (skipped)"
                                            QueueTrackStatus.FAILED -> item.detail ?: "Failed"
                                        }
                                        Text(
                                            statusLine,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (item.status == QueueTrackStatus.FAILED) {
                                                MaterialTheme.colorScheme.error
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (item.status == QueueTrackStatus.DOWNLOADING && activePlaylistDownloadTask != null) {
                                    if (activePlaylistDownloadTask.progress >= 0f) {
                                        LinearProgressIndicator(
                                            progress = { activePlaylistDownloadTask.progress.coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    } else {
                                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                    }
                                }
                            }
                        }
                    }
                }

                if (hasActivePlaylistSection && hasStackedSection) {
                    item(key = "sep_active_stacked") {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    }
                }

                // Section 3: Queued Playlists Up Next
                if (hasStackedSection) {
                    item(key = "header_queued_pl") {
                        Text(
                            "Queued Playlists Up Next (${importState.queuedImports.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    items(importState.queuedImports, key = { "qpl_${it.id}" }) { queued ->
                        Surface(
                            shape = QuasarShapes.Control,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.PlaylistPlay,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            queued.targetPlaylistName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            "${queued.totalSlots} tracks • ${queued.downloadCount} to check/download",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(
                                        onClick = { onRemoveQueuedImport(queued.id) },
                                        modifier = Modifier.size(28.dp).handCursor()
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "Remove from queue", modifier = Modifier.size(16.dp))
                                    }
                                }
                                if (queued.previewTrackTitles.isNotEmpty()) {
                                    val preview = queued.previewTrackTitles.take(4).joinToString(" • ")
                                    val extra = if (queued.previewTrackTitles.size > 4) " (+${queued.previewTrackTitles.size - 4} more)" else ""
                                    Text(
                                        preview + extra,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (hasActivePlaylistSection || hasStackedSection) {
                OutlinedButton(
                    shape = QuasarShapes.Control,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = { onCancelAll(); onDismiss() },
                    modifier = Modifier.handCursor()
                ) {
                    Text("Stop Playlist Queue")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = QuasarShapes.Control, modifier = Modifier.handCursor()) {
                Text("Close")
            }
        }
    )
}
