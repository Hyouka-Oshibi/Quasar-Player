package com.hyouka.quasarplayer.data

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.hyouka.quasarplayer.source.SearchResult
import com.hyouka.quasarplayer.source.SourceType
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.io.InputStreamReader
import java.io.BufferedReader
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.launch
import androidx.core.net.toUri
import androidx.core.content.edit

sealed class DeleteResult {
    data class Success(val deletedCount: Int) : DeleteResult()
    data class RequiresConsent(
        val intentSender: IntentSender,
        val pendingTracks: List<Track>,
        val directlyDeletedTracks: List<Track>
    ) : DeleteResult()
    data class Failed(val message: String) : DeleteResult()
}

class LibraryRepository(private val context: Context, private val settingsRepository: com.hyouka.quasarplayer.ui.settings.SettingsRepository) {
    var savedSearchQuery: String = ""
    var savedSelectedSource: SourceType = SourceType.YOUTUBE

    private val prefs = context.getSharedPreferences("library_prefs", Context.MODE_PRIVATE)

    var savedSortMode: String
        get() = prefs.getString("sort_mode", "DATE_ADDED") ?: "DATE_ADDED"
        set(value) {
            prefs.edit { putString("sort_mode", value) }
        }

    var savedSortAscending: Boolean
        get() = prefs.getBoolean("sort_ascending", false)
        set(value) {
            prefs.edit { putBoolean("sort_ascending", value) }
        }

    var savedLastAuthor: String
        get() = prefs.getString("last_share_author", "") ?: ""
        set(value) {
            prefs.edit { putString("last_share_author", value.trim()) }
        }

    private val resultsCache = java.util.concurrent.ConcurrentHashMap<Pair<SourceType, String>, List<SearchResult>>()

    fun getCachedResults(source: SourceType, query: String): List<SearchResult>? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        return resultsCache[source to trimmed]
    }

    fun setCachedResults(source: SourceType, query: String, results: List<SearchResult>) {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            resultsCache[source to trimmed] = results
        }
    }

    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    private val indexFile: File
        get() = File(context.filesDir, "library_index.json")

    var currentMusicFolder: String = "Music/QuasarPlayer"
        private set

    init {
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            settingsRepository.musicFolderFlow.collect { folder ->
                currentMusicFolder = folder
            }
        }
    }

    fun getMusicDirDocument(): DocumentFile? {
        val folderStr = currentMusicFolder
        return if (folderStr.startsWith("content://")) {
            DocumentFile.fromTreeUri(context, folderStr.toUri())
        } else {
            val file = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                "QuasarPlayer"
            )
            file.mkdirs()
            DocumentFile.fromFile(file)
        }
    }

    fun getPlaylistDirDocument(): DocumentFile? {
        val root = getMusicDirDocument() ?: return null
        var pDir = root.findFile("playlists")
        if (pDir == null) {
            pDir = root.createDirectory("playlists")
        }
        return pDir
    }

    suspend fun scanLibrary(): List<Track> = withContext(Dispatchers.IO) {
        val cachedIndex = loadCachedIndex().associateBy { it.id }.toMutableMap()
        val scannedTracksMap = mutableMapOf<String, Track>()
        
        val folderStr = currentMusicFolder
        val isSaf = folderStr.startsWith("content://")

        try {
            val root = getMusicDirDocument()
            if (root != null) {
                val mediaFiles = root.listFiles().filter { file ->
                    val ext = file.name?.substringAfterLast('.', "")?.lowercase()
                    file.isFile && (ext == "mp3" || ext == "m4a" || ext == "webm" || ext == "opus" || ext == "oga" || ext == "ogg")
                }

                for (file in mediaFiles) {
                    val fileUriStr = file.uri.toString()
                    val stableIdInput = if (isSaf) (file.name ?: fileUriStr) else (file.uri.path ?: fileUriStr)
                    val trackId = generateStableId(stableIdInput)

                    val cached = cachedIndex[trackId]

                    if (!scannedTracksMap.containsKey(trackId)) {
                        scannedTracksMap[trackId] = Track(
                            id = trackId,
                            uri = fileUriStr,
                            title = cached?.title ?: (file.name?.substringBeforeLast('.') ?: "Unknown Title"),
                            artist = cached?.artist ?: "Unknown Artist",
                            durationMs = cached?.durationMs ?: 0L,
                            hasEmbeddedArt = cached?.hasEmbeddedArt ?: false,
                            artworkPath = cached?.artworkPath,
                            lastModified = file.lastModified(),
                            sourceType = cached?.sourceType,
                            sourceId = cached?.sourceId,
                            sourceUrl = cached?.sourceUrl
                        )
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        if (!isSaf) {
            val hasRelativePath = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            val projection = if (hasRelativePath) {
                arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.DATE_MODIFIED,
                    MediaStore.Audio.Media.DATA,
                    MediaStore.Audio.Media.RELATIVE_PATH
                )
            } else {
                arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.DATE_MODIFIED,
                    MediaStore.Audio.Media.DATA
                )
            }
            val selection = if (hasRelativePath) {
                "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?"
            } else {
                "${MediaStore.Audio.Media.DATA} LIKE ?"
            }
            val selectionArgs = arrayOf("%Music/QuasarPlayer%")
            try {
                context.contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, projection, selection, selectionArgs, null
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                    val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                    val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                    val modifiedCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
                    val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)

                    while (cursor.moveToNext()) {
                        val mediaStoreId = cursor.getLong(idCol)
                        val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaStoreId).toString()
                        val rawDataPath = if (dataCol != -1) cursor.getString(dataCol) else null
                        val fileUri = if (!rawDataPath.isNullOrBlank()) Uri.fromFile(File(rawDataPath)).toString() else contentUri

                        val trackId = generateStableId(rawDataPath ?: contentUri)
                        val cached = cachedIndex[trackId] ?: cachedIndex.values.firstOrNull { it.id == trackId }
                        
                        val mediaStoreTitle = cursor.getString(titleCol)
                        val mediaStoreArtist = cursor.getString(artistCol)
                        val mediaStoreDuration = cursor.getLong(durationCol)
                        
                        val finalTitle = cached?.title ?: mediaStoreTitle ?: "Unknown Title"
                        val finalArtist = if (!cached?.artist.isNullOrBlank() && cached.artist != "<unknown>") {
                            cached.artist
                        } else if (!mediaStoreArtist.isNullOrBlank() && mediaStoreArtist != "<unknown>") {
                            mediaStoreArtist
                        } else {
                            "Unknown Artist"
                        }
                        
                        val finalDuration = if ((cached?.durationMs ?: 0L) > 0L) cached!!.durationMs else mediaStoreDuration

                        if (!scannedTracksMap.containsKey(trackId)) {
                            scannedTracksMap[trackId] = Track(
                                id = trackId, uri = fileUri, title = finalTitle, artist = finalArtist,
                                durationMs = finalDuration, hasEmbeddedArt = cached?.hasEmbeddedArt ?: false,
                                artworkPath = cached?.artworkPath, lastModified = cursor.getLong(modifiedCol),
                                sourceType = cached?.sourceType, sourceId = cached?.sourceId, sourceUrl = cached?.sourceUrl
                            )
                        } else {
                            val existing = scannedTracksMap[trackId]!!
                            scannedTracksMap[trackId] = existing.copy(
                                title = finalTitle, artist = finalArtist,
                                durationMs = if (existing.durationMs > 0) existing.durationMs else finalDuration,
                                sourceType = existing.sourceType ?: cached?.sourceType,
                                sourceId = existing.sourceId ?: cached?.sourceId,
                                sourceUrl = existing.sourceUrl ?: cached?.sourceUrl
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        for ((id, cachedTrack) in cachedIndex) {
            if (!scannedTracksMap.containsKey(id)) {
                val uri = cachedTrack.uri.toUri()
                if (uri.scheme == "content" && DocumentFile.isDocumentUri(context, uri)) {
                    if (DocumentFile.fromSingleUri(context, uri)?.exists() == true) {
                        scannedTracksMap[id] = cachedTrack
                    }
                } else {
                    val file = File(uri.path ?: cachedTrack.uri)
                    if (file.exists()) {
                        scannedTracksMap[id] = cachedTrack
                    }
                }
            }
        }

        val retriever = android.media.MediaMetadataRetriever()
        for ((id, track) in scannedTracksMap) {
            val artPath = track.artworkPath
            if (!artPath.isNullOrBlank()) {
                val artFile = File(artPath)
                if (artFile.exists()) {
                    if (artFile.length() > 0L) {
                        continue
                    } else {
                        artFile.delete()
                    }
                }
            }
            if (cachedIndex[id]?.hasEmbeddedArt == false && cachedIndex[id]?.artworkPath == null) {
                continue
            }

            try {
                retriever.setDataSource(context, track.uri.toUri())
                val picture = retriever.embeddedPicture
                if (picture != null && picture.isNotEmpty()) {
                    val artDir = File(context.filesDir, "artworks").apply { mkdirs() }
                    val artFile = File(artDir, "${track.id}.jpg")
                    artFile.writeBytes(picture)
                    scannedTracksMap[id] = track.copy(artworkPath = artFile.absolutePath, hasEmbeddedArt = true)
                } else {
                    scannedTracksMap[id] = track.copy(artworkPath = null, hasEmbeddedArt = false)
                }
            } catch (e: Exception) {
                scannedTracksMap[id] = track.copy(artworkPath = null, hasEmbeddedArt = false)
            }
        }
        try { retriever.release() } catch (_: Exception) {}

        val resultList = scannedTracksMap.values
            .associateBy { it.uri }.values
            .sortedByDescending { it.lastModified }
        saveIndex(resultList)
        resultList
    }

    fun generateStableId(rawUriOrPath: String): String = Companion.generateStableId(rawUriOrPath)

    companion object {
        fun generateStableId(rawUriOrPath: String): String {
            val path = try {
                rawUriOrPath.toUri().path ?: rawUriOrPath
            } catch (_: Exception) {
                rawUriOrPath
            }
            val filename = File(path).name.lowercase().trim()
            val digest = MessageDigest.getInstance("SHA-256").digest(filename.toByteArray())
            return digest.joinToString("") { "%02x".format(it) }.take(12)
        }
    }

    private val trackListAdapter
        get() = moshi.adapter<List<Track>>(
            Types.newParameterizedType(List::class.java, Track::class.java)
        )

    fun saveIndex(tracks: List<Track>) {
        indexFile.writeText(trackListAdapter.toJson(tracks))
    }

    fun addTrackToIndex(track: Track) {
        val current = loadCachedIndex().toMutableList()
        current.removeAll { it.id == track.id || it.uri == track.uri }
        current.add(0, track)
        saveIndex(current)
    }

    fun findMediaStoreUri(track: Track): Uri? {
        val uri = track.uri.toUri()
        if (uri.scheme == "content" && uri.authority?.contains("media") == true) {
            return uri
        }
        val path = if (uri.scheme == "file") uri.path ?: track.uri else track.uri
        val file = File(path)

        // 1. Query MediaStore by DATA
        try {
            val projection = arrayOf(MediaStore.Audio.Media._ID)
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.Audio.Media.DATA} = ?",
                arrayOf(file.absolutePath),
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID))
                    return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                }
            }
        } catch (_: Exception) {}

        // 2. Query MediaStore by DISPLAY_NAME
        try {
            val projection = arrayOf(MediaStore.Audio.Media._ID)
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.Audio.Media.DISPLAY_NAME} = ?",
                arrayOf(file.name),
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID))
                    return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                }
            }
        } catch (_: Exception) {}

        // 3. If file exists, scan it to register in MediaStore
        if (file.exists()) {
            try {
                var scannedUri: Uri? = null
                val latch = java.util.concurrent.CountDownLatch(1)
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(file.absolutePath),
                    null
                ) { _, scanned ->
                    scannedUri = scanned
                    latch.countDown()
                }
                latch.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
                if (scannedUri != null) return scannedUri
            } catch (_: Exception) {}
        }

        return null
    }

    fun deleteTracks(tracks: List<Track>): DeleteResult {
        if (tracks.isEmpty()) return DeleteResult.Success(0)

        val directlyDeleted = mutableListOf<Track>()
        val pendingConsent = mutableListOf<Track>()
        val mediaStoreUris = mutableListOf<Uri>()

        for (track in tracks) {
            val uri = track.uri.toUri()
            var deletedDirectly = false

            if (uri.scheme == "content") {
                if (DocumentFile.isDocumentUri(context, uri) || uri.toString().contains("document")) {
                    try {
                        deletedDirectly = DocumentFile.fromSingleUri(context, uri)?.delete() == true
                    } catch (_: Exception) {}
                } else if (uri.authority?.contains("media") == true) {
                    try {
                        val count = context.contentResolver.delete(uri, null, null)
                        if (count > 0) deletedDirectly = true
                    } catch (_: SecurityException) {
                        // Requires user consent via MediaStore
                    } catch (_: Exception) {}
                }
            } else if (uri.scheme == "file" || track.uri.startsWith("/")) {
                val path = uri.path ?: track.uri
                val file = File(path)
                try {
                    if (file.exists() && file.delete()) {
                        deletedDirectly = true
                        MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), null, null)
                    }
                } catch (_: SecurityException) {
                    // Requires user consent via MediaStore
                } catch (_: Exception) {}
            }

            if (deletedDirectly) {
                directlyDeleted.add(track)
            } else {
                val mediaUri = findMediaStoreUri(track)
                if (mediaUri != null) {
                    mediaStoreUris.add(mediaUri)
                    pendingConsent.add(track)
                }
            }
        }

        // Clean up tracks that were deleted directly
        if (directlyDeleted.isNotEmpty()) {
            finalizeTracksDeletion(directlyDeleted)
        }

        // If tracks require system consent
        if (pendingConsent.isNotEmpty()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pendingIntent = MediaStore.createDeleteRequest(context.contentResolver, mediaStoreUris)
                return DeleteResult.RequiresConsent(
                    intentSender = pendingIntent.intentSender,
                    pendingTracks = pendingConsent,
                    directlyDeletedTracks = directlyDeleted
                )
            } else if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
                for (mediaUri in mediaStoreUris) {
                    try {
                        val count = context.contentResolver.delete(mediaUri, null, null)
                        if (count > 0) {
                            val track = pendingConsent.firstOrNull { findMediaStoreUri(it) == mediaUri }
                            if (track != null) {
                                finalizeTracksDeletion(listOf(track))
                                directlyDeleted.add(track)
                            }
                        }
                    } catch (e: RecoverableSecurityException) {
                        return DeleteResult.RequiresConsent(
                            intentSender = e.userAction.actionIntent.intentSender,
                            pendingTracks = pendingConsent,
                            directlyDeletedTracks = directlyDeleted
                        )
                    } catch (_: Exception) {}
                }
            }
        }

        return if (directlyDeleted.isNotEmpty()) {
            DeleteResult.Success(directlyDeleted.size)
        } else {
            DeleteResult.Failed("Could not delete selected track(s) from storage")
        }
    }

    fun finalizeTracksDeletion(tracks: List<Track>) {
        if (tracks.isEmpty()) return

        val trackIds = tracks.map { it.id }.toSet()
        val trackUris = tracks.map { it.uri }.toSet()

        for (track in tracks) {
            val artPath = track.artworkPath
            if (!artPath.isNullOrEmpty()) {
                val artFile = File(artPath)
                if (artFile.exists()) artFile.delete()
            }
            val defaultArt = File(context.filesDir, "artworks/${track.id}.jpg")
            if (defaultArt.exists()) defaultArt.delete()
        }

        val current = loadCachedIndex().toMutableList()
        current.removeAll { it.id in trackIds || it.uri in trackUris }
        saveIndex(current)

        val playlists = listPlaylists()
        for (playlist in playlists) {
            val removed = playlist.trackIds.removeAll { it in trackIds }
            if (removed) {
                savePlaylist(playlist)
            }
        }
    }

    fun deleteTrack(track: Track): Boolean {
        val result = deleteTracks(listOf(track))
        return result is DeleteResult.Success
    }

    fun loadCachedIndex(): List<Track> {
        if (!indexFile.exists()) return emptyList()
        return try {
            trackListAdapter.fromJson(indexFile.readText()) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun checkIntegrity(): Int = withContext(Dispatchers.IO) {
        val tracks = loadCachedIndex().toList()
        var brokenCount = 0
        for (track in tracks) {
            val uri = track.uri.toUri()
            var isBroken = false

            if (uri.scheme == "file" || track.uri.startsWith("/")) {
                val path = uri.path ?: track.uri
                val file = File(path)
                if (!file.exists() || file.length() == 0L) {
                    isBroken = true
                }
            } else if (uri.scheme == "content") {
                if (DocumentFile.isDocumentUri(context, uri) || uri.toString().contains("document")) {
                    val doc = DocumentFile.fromSingleUri(context, uri)
                    if (doc == null || !doc.exists() || doc.length() == 0L) {
                        isBroken = true
                    }
                }
            }

            if (!isBroken) {
                try {
                    val retriever = android.media.MediaMetadataRetriever()
                    retriever.setDataSource(context, uri)
                    retriever.release()
                } catch (_: Exception) {
                    isBroken = true
                }
            }

            if (isBroken) {
                deleteTrack(track)
                brokenCount++
            }
        }
        brokenCount
    }

    private fun openPlaylistInputStream(uri: Uri): InputStream? {
        return try {
            if (uri.scheme == "file" || (uri.scheme == null && uri.path?.startsWith("/") == true)) {
                val path = uri.path ?: uri.toString()
                val f = File(path)
                if (f.exists()) FileInputStream(f) else null
            } else {
                context.contentResolver.openInputStream(uri)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    private fun openPlaylistOutputStream(uri: Uri): OutputStream? {
        return try {
            if (uri.scheme == "file" || (uri.scheme == null && uri.path?.startsWith("/") == true)) {
                val path = uri.path ?: uri.toString()
                val f = File(path)
                FileOutputStream(f, false)
            } else {
                try {
                    context.contentResolver.openOutputStream(uri, "wt")
                } catch (_: Exception) {
                    try {
                        context.contentResolver.openOutputStream(uri, "rwt")
                    } catch (_: Exception) {
                        context.contentResolver.openOutputStream(uri, "w")
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
    private val stringListAdapter
        get() = moshi.adapter<List<String>>(
            Types.newParameterizedType(List::class.java, String::class.java)
        )

    fun sanitizePlaylistName(rawName: String): String {
        val cleanName = rawName.removeSuffix(".m3u").trim()
        return cleanName.replace(Regex("[\\\\/:*?\"<>|\\x00]"), "_").trim().ifEmpty { "Playlist" }
    }

    private fun normalizePlaylistKey(name: String): String {
        return sanitizePlaylistName(name).lowercase()
    }

    fun getPinnedPlaylistKeys(): List<String> {
        val raw = prefs.getString("pinned_playlists_order", null) ?: return emptyList()
        return try {
            stringListAdapter.fromJson(raw)?.map { it.lowercase() }?.distinct() ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun savePinnedPlaylistKeys(keys: List<String>) {
        val cleaned = keys.map { it.lowercase() }.distinct()
        prefs.edit { putString("pinned_playlists_order", stringListAdapter.toJson(cleaned)) }
    }

    fun setPlaylistPinned(playlist: Playlist, pinned: Boolean) {
        val key = normalizePlaylistKey(playlist.name)
        val current = getPinnedPlaylistKeys().toMutableList()
        current.removeAll { it == key }
        if (pinned) {
            current.add(0, key)
        }
        savePinnedPlaylistKeys(current)
    }

    fun setPinnedPlaylistOrder(orderedPinnedPlaylists: List<Playlist>) {
        val keys = orderedPinnedPlaylists.map { normalizePlaylistKey(it.name) }.distinct()
        savePinnedPlaylistKeys(keys)
    }

    fun readOpusPurl(track: Track): String? {
        val lowerUri = track.uri.lowercase()
        if (!lowerUri.contains(".opus") && !lowerUri.contains(".ogg") && !lowerUri.contains(".oga")) {
            return null
        }
        return try {
            openPlaylistInputStream(track.uri.toUri())?.use { stream ->
                PlaylistShareCodec.extractPurlFromOpusStream(stream)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun generateUniquePlaylistName(baseName: String, existingPlaylists: List<Playlist> = listPlaylists()): String {
        val sanitizedBase = sanitizePlaylistName(baseName)
        val existingKeys = existingPlaylists.map { normalizePlaylistKey(it.name) }.toSet()
        if (sanitizedBase.lowercase() !in existingKeys) return sanitizedBase
        var suffix = 2
        while ("$sanitizedBase ($suffix)".lowercase() in existingKeys) {
            suffix++
        }
        return "$sanitizedBase ($suffix)"
    }

    fun listPlaylists(): List<Playlist> {
        val pDir = getPlaylistDirDocument() ?: return emptyList()
        val files = pDir.listFiles().filter { it.name?.endsWith(".m3u") == true }
        val pinnedKeys = getPinnedPlaylistKeys()
        val pinnedIndexMap = pinnedKeys.withIndex().associate { it.value to it.index }

        val parsed = files.mapNotNull { file ->
            try {
                val curName = file.name ?: ""
                val actualFile = if (curName.endsWith(".m3u.m3u")) {
                    val fixedName = curName.removeSuffix(".m3u")
                    if (file.renameTo(fixedName)) {
                        pDir.findFile(fixedName) ?: file
                    } else file
                } else {
                    file
                }

                openPlaylistInputStream(actualFile.uri)?.use { stream ->
                    val reader = BufferedReader(InputStreamReader(stream))
                    val lines = reader.readLines()
                    if (lines.size >= 2) {
                        val name = lines[0].removeSuffix(".m3u").trim().ifEmpty { "Playlist" }
                        val rawBody = if (lines.size > 2) lines.subList(2, lines.size) else emptyList()
                        var parsedAuthor: String? = null
                        var parsedNote: String? = null
                        val trackIds = mutableListOf<String>()
                        for (rawLine in rawBody) {
                            val trimmed = rawLine.trim()
                            if (trimmed.isEmpty()) continue
                            when {
                                trimmed.startsWith("#QUASAR_AUTHOR:") -> {
                                    parsedAuthor = trimmed.removePrefix("#QUASAR_AUTHOR:").trim().ifEmpty { null }
                                }
                                trimmed.startsWith("#QUASAR_NOTE:") -> {
                                    parsedNote = trimmed.removePrefix("#QUASAR_NOTE:").trim().ifEmpty { null }
                                }
                                trimmed.startsWith("#") -> {
                                    // Ignore other comment/metadata lines
                                }
                                else -> {
                                    if (!trackIds.contains(trimmed)) {
                                        trackIds.add(trimmed)
                                    }
                                }
                            }
                        }
                        Playlist(
                            name = name,
                            created = actualFile.lastModified(),
                            trackIds = trackIds,
                            uri = actualFile.uri.toString(),
                            isPinned = pinnedIndexMap.containsKey(normalizePlaylistKey(name)),
                            author = parsedAuthor,
                            note = parsedNote
                        )
                    } else if (lines.size == 1) {
                        val name = lines[0].removeSuffix(".m3u").trim().ifEmpty { "Playlist" }
                        Playlist(
                            name = name,
                            created = actualFile.lastModified(),
                            trackIds = mutableListOf(),
                            uri = actualFile.uri.toString(),
                            isPinned = pinnedIndexMap.containsKey(normalizePlaylistKey(name))
                        )
                    } else run {
                        val fallbackName = (actualFile.name ?: "Playlist").removeSuffix(".m3u").removeSuffix(".m3u").trim().ifEmpty { "Playlist" }
                        Playlist(
                            name = fallbackName,
                            created = actualFile.lastModified(),
                            trackIds = mutableListOf(),
                            uri = actualFile.uri.toString(),
                            isPinned = pinnedIndexMap.containsKey(normalizePlaylistKey(fallbackName))
                        )
                    }
                }
            } catch (_: Exception) {
                null
            }
        }

        val pinned = parsed
            .filter { it.isPinned }
            .sortedBy { pinnedIndexMap[normalizePlaylistKey(it.name)] ?: Int.MAX_VALUE }
        val unpinned = parsed
            .filterNot { it.isPinned }
            .sortedByDescending { it.created }

        return pinned + unpinned
    }

    fun renamePlaylist(playlist: Playlist, newName: String): Boolean {
        return updatePlaylistDetails(
            playlist = playlist,
            newName = newName,
            newAuthor = playlist.author,
            newNote = playlist.note
        )
    }

    fun updatePlaylistDetails(
        playlist: Playlist,
        newName: String,
        newAuthor: String?,
        newNote: String?
    ): Boolean {
        val sanitizedNew = sanitizePlaylistName(newName)
        val oldKey = normalizePlaylistKey(playlist.name)
        val newKey = sanitizedNew.lowercase()
        if (sanitizedNew.isBlank()) return false

        // Prevent overwriting a different playlist with the same name
        val existing = listPlaylists()
        val conflict = existing.any {
            normalizePlaylistKey(it.name) == newKey &&
                (it.uri != playlist.uri && normalizePlaylistKey(it.name) != oldKey)
        }
        if (conflict) return false

        val pDir = getPlaylistDirDocument() ?: return false
        val targetFileName = "$sanitizedNew.m3u"
        var renamedDoc: DocumentFile? = null

        val oldSanitized = sanitizePlaylistName(playlist.name)

        if (!currentMusicFolder.startsWith("content://")) {
            val pDirFile = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                "QuasarPlayer/playlists"
            ).apply { mkdirs() }
            val playlistUriStr = playlist.uri
            val oldFile = when {
                !playlistUriStr.isNullOrEmpty() && (playlistUriStr.startsWith("file://") || playlistUriStr.startsWith("/")) -> {
                    File(playlistUriStr.toUri().path ?: playlistUriStr)
                }
                else -> File(pDirFile, "$oldSanitized.m3u")
            }
            val newFile = File(pDirFile, targetFileName)
            if (oldFile.exists() && !oldFile.absolutePath.equals(newFile.absolutePath, ignoreCase = true)) {
                if (oldFile.renameTo(newFile)) {
                    renamedDoc = DocumentFile.fromFile(newFile)
                } else {
                    if (!newFile.exists()) newFile.createNewFile()
                    renamedDoc = DocumentFile.fromFile(newFile)
                    oldFile.delete()
                }
            } else {
                if (oldFile.exists() && oldFile.absolutePath != newFile.absolutePath) {
                    oldFile.renameTo(newFile)
                }
                if (!newFile.exists()) newFile.createNewFile()
                renamedDoc = DocumentFile.fromFile(newFile)
            }
        } else {
            var oldDoc: DocumentFile? = null
            val existingPlaylistUri = playlist.uri
            if (!existingPlaylistUri.isNullOrEmpty()) {
                val uri = existingPlaylistUri.toUri()
                if (uri.scheme == "content") {
                    val doc = DocumentFile.fromSingleUri(context, uri)
                    if (doc != null && doc.exists()) oldDoc = doc
                }
            }
            if (oldDoc == null) {
                oldDoc = pDir.findFile("$oldSanitized.m3u") ?: pDir.findFile("$oldSanitized.m3u.m3u")
            }

            if (oldDoc != null && oldKey != newKey) {
                if (oldDoc.renameTo(targetFileName)) {
                    renamedDoc = pDir.findFile(targetFileName) ?: oldDoc
                    if (renamedDoc.name?.endsWith(".m3u.m3u") == true) {
                        if (renamedDoc.renameTo(targetFileName)) {
                            renamedDoc = pDir.findFile(targetFileName) ?: renamedDoc
                        }
                    }
                } else {
                    // Fallback: create new file and delete old one
                    val created = pDir.createFile("audio/x-mpegurl", sanitizedNew)
                    renamedDoc = if (created != null && created.name?.endsWith(".m3u.m3u") == true) {
                        if (created.renameTo(targetFileName)) pDir.findFile(targetFileName) ?: created else created
                    } else created
                    if (renamedDoc != null) {
                        oldDoc.delete()
                    }
                }
            } else {
                renamedDoc = oldDoc
            }
        }

        val cleanAuthor = newAuthor?.trim()?.replace(Regex("[\\r\\n]+"), " ")?.take(60)?.ifEmpty { null }
        val cleanNote = newNote?.trim()?.replace(Regex("[\\r\\n]+"), " ")?.take(140)?.ifEmpty { null }
        val updatedPlaylist = playlist.copy(
            name = sanitizedNew,
            uri = renamedDoc?.uri?.toString() ?: playlist.uri,
            author = cleanAuthor,
            note = cleanNote
        )
        savePlaylist(updatedPlaylist)

        // Preserve original file mtime on regular files so unpinned playlist order doesn't jump
        if (!currentMusicFolder.startsWith("content://") && playlist.created > 0L) {
            val newFile = File(
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "QuasarPlayer/playlists"),
                targetFileName
            )
            if (newFile.exists()) {
                try { newFile.setLastModified(playlist.created) } catch (_: Exception) {}
            }
        }

        // Preserve pinned position if pinned
        val pinnedKeys = getPinnedPlaylistKeys().toMutableList()
        val idx = pinnedKeys.indexOf(oldKey)
        if (idx != -1) {
            pinnedKeys[idx] = newKey
            savePinnedPlaylistKeys(pinnedKeys)
        }
        return true
    }

    fun addTrackToPlaylist(playlist: Playlist, trackId: String): Boolean {
        if (playlist.trackIds.contains(trackId)) {
            return false
        }
        playlist.trackIds.add(trackId)
        savePlaylist(playlist)
        return true
    }

    fun addTracksToPlaylist(playlist: Playlist, trackIds: Collection<String>): Int {
        val toAdd = trackIds.filterNot { playlist.trackIds.contains(it) }.distinct()
        if (toAdd.isEmpty()) return 0
        playlist.trackIds.addAll(toAdd)
        savePlaylist(playlist)
        return toAdd.size
    }

    fun removeTrackFromPlaylist(playlist: Playlist, trackId: String): Boolean {
        val removed = playlist.trackIds.removeAll { it == trackId }
        if (removed) {
            savePlaylist(playlist)
        }
        return removed
    }

    fun savePlaylist(playlist: Playlist) {
        val pDir = getPlaylistDirDocument() ?: return
        val cleanName = playlist.name.removeSuffix(".m3u").trim()
        val sanitizedName = cleanName.replace(Regex("[\\\\/:*?\"<>|\\x00]"), "_").trim().ifEmpty { "Playlist" }
        val targetFileName = "$sanitizedName.m3u"
        
        var file = pDir.findFile(targetFileName)
        val savePlaylistUri = playlist.uri
        if (file == null && !savePlaylistUri.isNullOrEmpty()) {
            val uri = savePlaylistUri.toUri()
            if (uri.scheme == "file" || savePlaylistUri.startsWith("/")) {
                val f = File(uri.path ?: savePlaylistUri)
                if (f.exists()) file = DocumentFile.fromFile(f)
            } else if (uri.scheme == "content") {
                val doc = DocumentFile.fromSingleUri(context, uri)
                if (doc != null && doc.exists()) file = doc
            }
        }

        if (file == null) {
            file = pDir.findFile("$targetFileName.m3u")
            if (file != null) {
                if (file.renameTo(targetFileName)) {
                    file = pDir.findFile(targetFileName) ?: file
                }
            }
        }

        if (file == null) {
            file = if (!currentMusicFolder.startsWith("content://")) {
                val pFile = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                    "QuasarPlayer/playlists"
                ).apply { mkdirs() }
                val targetFile = File(pFile, targetFileName)
                if (!targetFile.exists()) {
                    targetFile.createNewFile()
                }
                DocumentFile.fromFile(targetFile)
            } else {
                val created = pDir.createFile("audio/x-mpegurl", sanitizedName)
                if (created != null && created.name?.endsWith(".m3u.m3u") == true) {
                    if (created.renameTo(targetFileName)) {
                        pDir.findFile(targetFileName) ?: created
                    } else created
                } else created
            }
        }
        if (file == null) return
        
        // Ensure track IDs are deduplicated and clean before saving
        val distinctTrackIds = playlist.trackIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toMutableList()
        playlist.trackIds.clear()
        playlist.trackIds.addAll(distinctTrackIds)

        val allTracks = loadCachedIndex().associateBy { it.id }
        val totalSeconds = playlist.trackIds.sumOf { allTracks[it]?.durationMs ?: 0L } / 1000L

        val cleanAuthor = playlist.author?.trim()?.replace(Regex("[\\r\\n]+"), " ")?.take(60)?.ifEmpty { null }
        val cleanNote = playlist.note?.trim()?.replace(Regex("[\\r\\n]+"), " ")?.take(140)?.ifEmpty { null }

        try {
            openPlaylistOutputStream(file.uri)?.use { stream ->
                stream.bufferedWriter().use { out ->
                    out.write(sanitizedName + "\n")
                    out.write(totalSeconds.toString() + "\n")
                    if (cleanAuthor != null) {
                        out.write("#QUASAR_AUTHOR:$cleanAuthor\n")
                    }
                    if (cleanNote != null) {
                        out.write("#QUASAR_NOTE:$cleanNote\n")
                    }
                    playlist.trackIds.forEach { trackId ->
                        out.write(trackId + "\n")
                    }
                    out.flush()
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun deletePlaylist(playlist: Playlist) {
        val delUri = playlist.uri
        if (!delUri.isNullOrEmpty()) {
            val uri = delUri.toUri()
            try {
                if (uri.scheme == "file" || delUri.startsWith("/")) {
                    val path = uri.path ?: delUri
                    val f = File(path)
                    if (f.exists()) f.delete()
                } else if (uri.scheme == "content") {
                    if (DocumentFile.isDocumentUri(context, uri) || delUri.contains("document")) {
                        DocumentFile.fromSingleUri(context, uri)?.delete()
                    } else {
                        context.contentResolver.delete(uri, null, null)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        deletePlaylist(playlist.name)
    }

    fun deletePlaylist(name: String) {
        val key = normalizePlaylistKey(name)
        val pinnedKeys = getPinnedPlaylistKeys().toMutableList()
        if (pinnedKeys.removeAll { it == key }) {
            savePinnedPlaylistKeys(pinnedKeys)
        }

        val cleanName = name.removeSuffix(".m3u").trim()
        val sanitizedName = cleanName.replace(Regex("[\\\\/:*?\"<>|\\x00]"), "_").trim()
        val pDir = getPlaylistDirDocument() ?: return

        if (!currentMusicFolder.startsWith("content://")) {
            val pDirFile = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                "QuasarPlayer/playlists"
            )
            File(pDirFile, "$sanitizedName.m3u").delete()
            File(pDirFile, "$sanitizedName.m3u.m3u").delete()
            File(pDirFile, name).delete()
        }

        try {
            pDir.listFiles().forEach { file ->
                val fname = file.name ?: ""
                val fnameClean = fname.removeSuffix(".m3u").removeSuffix(".m3u").trim()
                if (fname.equals("$sanitizedName.m3u", ignoreCase = true) ||
                    fname.equals("$sanitizedName.m3u.m3u", ignoreCase = true) ||
                    fname.equals(name, ignoreCase = true) ||
                    fnameClean.equals(sanitizedName, ignoreCase = true)
                ) {
                    file.delete()
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
