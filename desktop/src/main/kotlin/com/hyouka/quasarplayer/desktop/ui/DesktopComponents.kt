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
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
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
import com.hyouka.quasarplayer.desktop.DesktopImportState
import com.hyouka.quasarplayer.desktop.DesktopLibraryRepository
import com.hyouka.quasarplayer.ui.artwork.ArtworkAspectHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    onDismiss: () -> Unit,
    onConfirmImport: (plan: PlaylistImportPlan, playlistName: String) -> Unit
) {
    var rawInput by remember { mutableStateOf(initialText) }
    val decodedCode = remember(rawInput) { PlaylistShareCodec.decode(rawInput) }
    val externalLink = remember(rawInput, decodedCode) {
        if (decodedCode == null) com.hyouka.quasarplayer.data.ExternalPlaylistParser.detectPlaylistUrl(rawInput) else null
    }
    var externalShared by remember { mutableStateOf<com.hyouka.quasarplayer.data.SharedPlaylist?>(null) }
    var externalLoading by remember { mutableStateOf(false) }
    var externalError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(externalLink) {
        if (externalLink == null) {
            externalLoading = false
            externalError = null
            if (decodedCode != null) externalShared = null
            return@LaunchedEffect
        }
        externalShared = null
        externalError = null
        externalLoading = true
        val res = sourceExtractor.extractExternalPlaylist(externalLink)
        externalLoading = false
        res.onSuccess { externalShared = it }
            .onFailure { externalError = it.message ?: "Failed to load playlist" }
    }

    val effectiveShared = decodedCode ?: externalShared
    val plan = remember(effectiveShared, libraryTracks) {
        effectiveShared?.let {
            PlaylistShareCodec.buildImportPlan(
                shared = it,
                libraryTracks = libraryTracks,
                readPurl = { track -> libraryRepository.readPurlFromTrack(track) }
            )
        }
    }
    var customName by remember(effectiveShared?.name) { mutableStateOf(effectiveShared?.name.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = QuasarShapes.Container,
        title = { Text("Import Playlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.widthIn(min = 380.dp)) {
                OutlinedTextField(
                    value = rawInput,
                    onValueChange = {
                        rawInput = it
                        if (it.isBlank()) {
                            externalShared = null
                            externalError = null
                        }
                    },
                    label = { Text("Paste QPL code or YouTube / SoundCloud / Spotify playlist URL") },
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
                    onClick = {
                        val chooser = javax.swing.JFileChooser().apply {
                            dialogTitle = "Select CSV Playlist"
                            fileFilter = javax.swing.filechooser.FileNameExtensionFilter("CSV Playlist Files (*.csv)", "csv")
                        }
                        if (chooser.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
                            val file = chooser.selectedFile
                            try {
                                val parsed = com.hyouka.quasarplayer.data.ExternalPlaylistParser.parseCsvPlaylist(
                                    csvContent = file.readText(Charsets.UTF_8),
                                    fallbackName = file.name
                                )
                                if (parsed != null) {
                                    rawInput = ""
                                    externalError = null
                                    externalShared = parsed
                                } else {
                                    externalError = "Could not find track columns in ${file.name}"
                                }
                            } catch (e: Exception) {
                                externalError = "Failed to read CSV: ${e.message}"
                            }
                        }
                    },
                    shape = QuasarShapes.Control,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Import from CSV")
                }

                if (externalLoading) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            "Fetching ${externalLink?.platform?.name?.lowercase()?.replaceFirstChar { it.uppercase() } ?: ""} playlist...",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                } else if (plan != null) {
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
                            if (!plan.author.isNullOrBlank()) {
                                Text("By ${plan.author}", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            }
                            if (!plan.note.isNullOrBlank()) {
                                Text("\"${plan.note}\"", style = MaterialTheme.typography.bodySmall)
                            }
                            Text(
                                "${plan.slots.size} tracks • ${plan.matchedCount} already in library • ${plan.missingDownloadableCount} to download" +
                                    if (plan.localOnlyCount > 0) " • ${plan.localOnlyCount} local-only" else "",
                                style = MaterialTheme.typography.bodySmall
                            )
                            if (plan.estimatedTotalDurationMs > 0L) {
                                Text(
                                    "Approx. ${formatTotalDuration(plan.estimatedTotalDurationMs)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                                )
                            }
                        }
                    }
                } else if (!externalError.isNullOrBlank()) {
                    Text(
                        externalError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                } else if (rawInput.isNotBlank()) {
                    Text(
                        "No valid Quasar code (QPL1 / QPL2) or YouTube / SoundCloud / Spotify playlist URL found.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            Button(
                shape = QuasarShapes.Control,
                onClick = {
                    if (plan != null) {
                        onConfirmImport(plan, customName.trim().ifEmpty { plan.playlistName })
                        onDismiss()
                    }
                },
                enabled = plan != null
            ) {
                Text("Import")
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
    onRetryAllFailed: () -> Unit,
    onRetrySingle: (FailedImportEntry) -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = QuasarShapes.Container,
        title = {
            Column {
                Text("Import Summary", fontWeight = FontWeight.Bold)
                Text(
                    "\"${state.playlistName}\"",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.widthIn(min = 420.dp, max = 500.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistChip(
                        onClick = {},
                        shape = QuasarShapes.Control,
                        label = { Text("Imported (${state.importedEntries.size})") },
                        leadingIcon = {
                            Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    )
                    if (state.failedEntries.isNotEmpty()) {
                        AssistChip(
                            onClick = {},
                            shape = QuasarShapes.Control,
                            label = { Text("Failed (${state.failedEntries.size})", color = MaterialTheme.colorScheme.error) },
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

                LazyColumn(
                    modifier = Modifier.heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (state.failedEntries.isNotEmpty()) {
                        item(key = "header_failed") {
                            Text(
                                "Failed to import (${state.failedEntries.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.error,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                        items(state.failedEntries, key = { "fail_${it.slotIndex}" }) { entry ->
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
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    FilledTonalIconButton(
                                        onClick = { onRetrySingle(entry); onDismiss() },
                                        shape = QuasarShapes.Control,
                                        modifier = Modifier.size(34.dp).handCursor()
                                    ) {
                                        Icon(Icons.Default.Refresh, contentDescription = "Retry", modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }

                    if (state.importedEntries.isNotEmpty()) {
                        item(key = "header_imported") {
                            Text(
                                "Imported (${state.importedEntries.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = if (state.failedEntries.isNotEmpty()) 8.dp else 2.dp)
                            )
                        }
                        items(state.importedEntries, key = { "ok_${it.slotIndex}_${it.trackId}" }) { entry ->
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

                    if (state.skippedLocalEntries.isNotEmpty()) {
                        item(key = "header_skipped") {
                            Text(
                                "Local-only skipped (${state.skippedLocalEntries.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = 8.dp)
                            )
                        }
                        items(state.skippedLocalEntries, key = { "skip_${it.slotIndex}" }) { entry ->
                            Surface(
                                shape = QuasarShapes.Control,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                    Text(entry.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        "${entry.artist ?: "Unknown Artist"} • No online download link",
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
                if (state.playlistName.isNotBlank()) {
                    OutlinedButton(
                        shape = QuasarShapes.Control,
                        onClick = { onOpenPlaylist(state.playlistName); onDismiss() },
                        modifier = Modifier.handCursor()
                    ) { Text("Open Playlist") }
                }
                if (state.failedEntries.isNotEmpty()) {
                    Button(
                        shape = QuasarShapes.Control,
                        onClick = { onRetryAllFailed(); onDismiss() },
                        modifier = Modifier.handCursor()
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Retry Failed (${state.failedEntries.size})")
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = QuasarShapes.Control, modifier = Modifier.handCursor()) { Text("Close") }
        }
    )
}
