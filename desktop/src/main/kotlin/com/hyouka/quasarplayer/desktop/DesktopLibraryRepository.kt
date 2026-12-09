package com.hyouka.quasarplayer.desktop

import com.hyouka.quasarplayer.data.Playlist
import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.data.extractPurlFromOpusStream
import com.hyouka.quasarplayer.source.SearchResult
import com.hyouka.quasarplayer.source.SourceType
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.logging.Level
import java.util.logging.Logger

data class IntegrityReport(
    val totalTracks: Int,
    val missingFilesRemoved: Int,
    val playlistEntriesCleaned: Int
)

class DesktopLibraryRepository(
    private val settings: DesktopSettingsRepository,
    private val toolManager: DesktopToolManager
) {
    init {
        // Silence verbose JAudioTagger JUL output
        Logger.getLogger("org.jaudiotagger").level = Level.OFF
    }

    var savedSearchQuery: String = ""
    var savedSelectedSource: SourceType = SourceType.YOUTUBE

    private val resultsCache = ConcurrentHashMap<Pair<SourceType, String>, List<SearchResult>>()
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val trackListAdapter = moshi.adapter<List<Track>>(
        Types.newParameterizedType(List::class.java, Track::class.java)
    )

    private val indexFile: File
        get() = File(quasarDataDir(), "library_index.json")

    val artworksDir: File
        get() = File(quasarDataDir(), "artworks").apply { mkdirs() }

    val musicDir: File
        get() = File(settings.current.musicFolder).apply { mkdirs() }

    val playlistDir: File
        get() = File(musicDir, "playlists").apply { mkdirs() }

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

    companion object {
        private val SUPPORTED_EXTENSIONS = setOf("mp3", "m4a", "webm", "opus", "oga", "ogg", "flac", "wav")

        fun generateStableId(file: File): String = generateStableIdFromName(file.name)

        fun generateStableIdFromName(fileName: String): String {
            val normalized = fileName.lowercase().trim()
            val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray())
            return digest.joinToString("") { "%02x".format(it) }.take(12)
        }

        fun normalizePlaylistKey(name: String): String {
            return sanitizePlaylistName(name).lowercase()
        }

        fun sanitizePlaylistName(name: String): String {
            val clean = name.removeSuffix(".m3u").trim()
            return clean.replace(Regex("[\\\\/:*?\"<>|\\x00]"), "_").trim().ifEmpty { "Playlist" }
        }
    }

    fun loadCachedIndex(): List<Track> {
        return try {
            if (!indexFile.exists()) return emptyList()
            trackListAdapter.fromJson(indexFile.readText()) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun saveIndex(tracks: List<Track>) {
        try {
            indexFile.parentFile?.mkdirs()
            indexFile.writeText(trackListAdapter.toJson(tracks))
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @Synchronized
    fun addTrackToIndex(track: Track) {
        val current = loadCachedIndex().toMutableList()
        current.removeAll { it.id == track.id || it.uri == track.uri }
        current.add(0, track)
        saveIndex(current)
    }

    fun readPurlFromTrack(track: Track): String? {
        val file = resolveTrackFile(track) ?: return null
        val ext = file.extension.lowercase()
        if (ext != "opus" && ext != "ogg" && ext != "oga") return null
        return try {
            FileInputStream(file).use { PlaylistShareCodec.extractPurlFromOpusStream(it) }
        } catch (_: Exception) {
            null
        }
    }

    fun resolveTrackFile(track: Track): File? {
        val raw = track.uri
        val file = if (raw.startsWith("file://")) {
            try {
                File(java.net.URI(raw))
            } catch (_: Exception) {
                File(raw.removePrefix("file://"))
            }
        } else {
            File(raw)
        }
        return if (file.exists() && file.isFile) file else null
    }

    suspend fun scanLibrary(): List<Track> = withContext(Dispatchers.IO) {
        val root = musicDir
        val cachedById = loadCachedIndex().associateBy { it.id }
        val mediaFiles = root.listFiles()?.filter { f ->
            f.isFile && f.extension.lowercase() in SUPPORTED_EXTENSIONS
        } ?: emptyList()

        val result = mutableListOf<Track>()
        val seenIds = mutableSetOf<String>()

        for (file in mediaFiles) {
            val id = generateStableId(file)
            if (!seenIds.add(id)) continue

            val cached = cachedById[id]
            val artValid = cached?.artworkPath?.let { File(it).exists() } == true
            val isCacheFresh = cached != null &&
                cached.lastModified == file.lastModified() &&
                cached.uri == file.absolutePath &&
                cached.durationMs > 0L &&
                (!cached.hasEmbeddedArt || artValid)

            if (isCacheFresh) {
                result.add(cached)
            } else {
                val scanned = extractMetadataForFile(file, id, cached)
                result.add(scanned)
            }
        }

        val sorted = result.sortedByDescending { it.lastModified }
        saveIndex(sorted)
        sorted
    }

    fun extractMetadataForFile(file: File, id: String = generateStableId(file), existing: Track? = null): Track {
        var title = existing?.title?.takeIf { it.isNotBlank() } ?: file.nameWithoutExtension
        var artist = existing?.artist?.takeIf { it.isNotBlank() } ?: "Unknown Artist"
        var durationMs = existing?.durationMs ?: 0L
        var artworkPath = existing?.artworkPath?.takeIf { File(it).exists() }
        var hasArt = artworkPath != null

        // 1. Try JAudioTagger first (fast, pure JVM for mp3/m4a/flac/ogg/wav)
        try {
            val audioFile = AudioFileIO.read(file)
            val headerLen = audioFile.audioHeader?.trackLength ?: 0
            if (headerLen > 0) durationMs = headerLen * 1000L

            val tag = audioFile.tag
            if (tag != null) {
                val t = tag.getFirst(FieldKey.TITLE)?.trim()
                if (!t.isNullOrBlank()) title = t
                val a = tag.getFirst(FieldKey.ARTIST)?.trim()
                if (!a.isNullOrBlank()) artist = a

                if (artworkPath == null) {
                    val artwork = tag.firstArtwork
                    val bytes = artwork?.binaryData
                    if (bytes != null && bytes.isNotEmpty()) {
                        val outFile = File(artworksDir, "$id.jpg")
                        outFile.writeBytes(bytes)
                        artworkPath = outFile.absolutePath
                        hasArt = true
                    }
                }
            }
        } catch (_: Exception) {
            // Opus / WebM aren't supported by JAudioTagger 3.0.1; fall back to ffprobe/ffmpeg
        }

        // 2. Fallback to ffprobe for duration & tags (especially .opus / .webm)
        if (durationMs <= 0L || artist == "Unknown Artist") {
            val probed = probeWithFfprobe(file)
            if (probed != null) {
                if (durationMs <= 0L && probed.durationMs > 0L) durationMs = probed.durationMs
                if (!probed.title.isNullOrBlank() && title == file.nameWithoutExtension) {
                    title = probed.title
                }
                if (!probed.artist.isNullOrBlank() && artist == "Unknown Artist") {
                    artist = probed.artist
                }
            }
        }

        // 3. Fallback to ffmpeg for embedded artwork extraction on .opus/.webm/.m4a
        if (artworkPath == null) {
            val extracted = extractArtworkWithFfmpeg(file, id)
            if (extracted != null) {
                artworkPath = extracted.absolutePath
                hasArt = true
            }
        }

        // 4. Preserve or extract source info from filename/Opus purl
        val fromFile = PlaylistShareCodec.extractSourceFromFilename(file.name)
        var sourceType = existing?.sourceType ?: fromFile.sourceType?.name
        var sourceId = existing?.sourceId ?: fromFile.sourceId
        var sourceUrl = existing?.sourceUrl ?: fromFile.sourceUrl

        if (sourceUrl == null && file.extension.lowercase() in setOf("opus", "ogg", "oga")) {
            val purl = try {
                FileInputStream(file).use { PlaylistShareCodec.extractPurlFromOpusStream(it) }
            } catch (_: Exception) {
                null
            }
            if (!purl.isNullOrBlank()) {
                sourceUrl = purl
                val ytId = PlaylistShareCodec.extractYouTubeIdFromUrl(purl)
                if (ytId != null) {
                    sourceType = SourceType.YOUTUBE.name
                    sourceId = ytId
                } else if (purl.contains("soundcloud.com", ignoreCase = true)) {
                    sourceType = SourceType.SOUNDCLOUD.name
                }
            }
        }

        return Track(
            id = id,
            uri = file.absolutePath,
            title = title,
            artist = artist,
            durationMs = durationMs,
            hasEmbeddedArt = hasArt,
            artworkPath = artworkPath,
            lastModified = file.lastModified(),
            sourceType = sourceType,
            sourceId = sourceId,
            sourceUrl = sourceUrl
        )
    }

    private data class ProbeInfo(val title: String?, val artist: String?, val durationMs: Long)

    private fun probeWithFfprobe(file: File): ProbeInfo? {
        val ffprobe = toolManager.findFfprobe() ?: return null
        return try {
            val proc = ProcessBuilder(
                ffprobe.absolutePath,
                "-v", "quiet",
                "-print_format", "json",
                "-show_format",
                file.absolutePath
            ).redirectErrorStream(true).start()

            val output = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor(8, TimeUnit.SECONDS)

            val map = moshi.adapter(Map::class.java).fromJson(output) as? Map<*, *> ?: return null
            val format = map["format"] as? Map<*, *> ?: return null
            val durSec = format["duration"]?.toString()?.toDoubleOrNull() ?: 0.0
            val tags = format["tags"] as? Map<*, *>
            val title = tags?.entries?.firstOrNull { it.key.toString().equals("title", ignoreCase = true) }?.value?.toString()?.trim()
            val artist = tags?.entries?.firstOrNull { it.key.toString().equals("artist", ignoreCase = true) }?.value?.toString()?.trim()
                ?: tags?.entries?.firstOrNull { it.key.toString().equals("uploader", ignoreCase = true) }?.value?.toString()?.trim()

            ProbeInfo(title = title, artist = artist, durationMs = (durSec * 1000.0).toLong())
        } catch (_: Exception) {
            null
        }
    }

    private fun extractArtworkWithFfmpeg(file: File, id: String): File? {
        val ffmpeg = toolManager.findFfmpeg() ?: return null
        val outFile = File(artworksDir, "$id.jpg")
        if (outFile.exists() && outFile.length() > 0L) return outFile
        return try {
            val proc = ProcessBuilder(
                ffmpeg.absolutePath,
                "-y",
                "-v", "quiet",
                "-i", file.absolutePath,
                "-an",
                "-vframes", "1",
                outFile.absolutePath
            ).redirectErrorStream(true).start()
            proc.waitFor(8, TimeUnit.SECONDS)
            if (outFile.exists() && outFile.length() > 100L) outFile else {
                outFile.delete()
                null
            }
        } catch (_: Exception) {
            outFile.delete()
            null
        }
    }

    fun renameTrack(track: Track, newTitle: String, newArtist: String?): Track? {
        val cleanTitle = newTitle.trim().ifEmpty { return null }
        val cleanArtist = newArtist?.trim()?.ifEmpty { "Unknown Artist" } ?: "Unknown Artist"
        val updated = track.copy(title = cleanTitle, artist = cleanArtist)

        val current = loadCachedIndex().toMutableList()
        val idx = current.indexOfFirst { it.id == track.id }
        if (idx >= 0) {
            current[idx] = updated
        } else {
            current.add(0, updated)
        }
        saveIndex(current)
        return updated
    }

    fun deleteTracks(tracks: List<Track>): Int {
        if (tracks.isEmpty()) return 0
        var deletedCount = 0
        val deletedIds = mutableSetOf<String>()

        for (track in tracks) {
            val file = resolveTrackFile(track)
            val removedFile = if (file != null) file.delete() else true
            if (removedFile) {
                deletedCount++
                deletedIds.add(track.id)
                val artPath = track.artworkPath
                if (!artPath.isNullOrBlank()) {
                    try { File(artPath).delete() } catch (_: Exception) {}
                }
            }
        }

        if (deletedIds.isNotEmpty()) {
            val remaining = loadCachedIndex().filterNot { it.id in deletedIds }
            saveIndex(remaining)

            // Clean references from all playlists
            for (playlist in listPlaylists()) {
                if (playlist.trackIds.removeAll { it in deletedIds }) {
                    savePlaylist(playlist)
                }
            }
        }
        return deletedCount
    }

    suspend fun checkIntegrity(): IntegrityReport = withContext(Dispatchers.IO) {
        val scanned = scanLibrary()
        val validIds = scanned.map { it.id }.toSet()

        val oldIndexCount = loadCachedIndex().size
        var cleanedEntries = 0
        for (playlist in listPlaylists()) {
            val before = playlist.trackIds.size
            playlist.trackIds.retainAll { it in validIds }
            val removed = before - playlist.trackIds.size
            if (removed > 0) {
                cleanedEntries += removed
                savePlaylist(playlist)
            }
        }
        IntegrityReport(
            totalTracks = scanned.size,
            missingFilesRemoved = (oldIndexCount - scanned.size).coerceAtLeast(0),
            playlistEntriesCleaned = cleanedEntries
        )
    }

    // ---- Playlists (100% compatible with Android .m3u format) ----

    fun getPinnedPlaylistKeys(): List<String> = settings.current.pinnedPlaylistKeys

    fun setPlaylistPinned(playlistName: String, pinned: Boolean) {
        val key = normalizePlaylistKey(playlistName)
        val keys = getPinnedPlaylistKeys().toMutableList()
        if (pinned) {
            if (!keys.contains(key)) keys.add(key)
        } else {
            keys.removeAll { it == key }
        }
        settings.setPinnedPlaylistKeys(keys)
    }

    fun setPinnedPlaylistOrder(orderedNames: List<String>) {
        val keys = orderedNames.map { normalizePlaylistKey(it) }.distinct()
        settings.setPinnedPlaylistKeys(keys)
    }

    fun listPlaylists(): List<Playlist> {
        val dir = playlistDir
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".m3u", ignoreCase = true) }
            ?: return emptyList()

        val pinnedKeys = getPinnedPlaylistKeys()
        val pinnedIndexMap = pinnedKeys.withIndex().associate { it.value to it.index }

        val parsed = files.mapNotNull { file ->
            try {
                val lines = file.readLines().map { it.trim() }.filter { it.isNotEmpty() }
                val fallbackName = file.name.removeSuffix(".m3u").removeSuffix(".M3U").trim()
                if (lines.isEmpty()) {
                    Playlist(
                        name = fallbackName,
                        created = file.lastModified(),
                        trackIds = mutableListOf(),
                        uri = file.absolutePath,
                        isPinned = pinnedIndexMap.containsKey(normalizePlaylistKey(fallbackName))
                    )
                } else {
                    val name = lines[0].ifBlank { fallbackName }
                    var author: String? = null
                    var note: String? = null
                    val trackIds = mutableListOf<String>()

                    // Line 0 = name, Line 1 = total seconds (numeric) if present
                    val startIdx = if (lines.size >= 2 && lines[1].toLongOrNull() != null) 2 else 1
                    for (i in startIdx until lines.size) {
                        val line = lines[i]
                        when {
                            line.startsWith("#QUASAR_AUTHOR:") -> {
                                author = line.removePrefix("#QUASAR_AUTHOR:").trim().ifEmpty { null }
                            }
                            line.startsWith("#QUASAR_NOTE:") -> {
                                note = line.removePrefix("#QUASAR_NOTE:").trim().ifEmpty { null }
                            }
                            line.startsWith("#") -> { /* ignore other M3U comments */ }
                            else -> {
                                if (line.isNotBlank() && !trackIds.contains(line)) {
                                    trackIds.add(line)
                                }
                            }
                        }
                    }

                    Playlist(
                        name = name,
                        created = file.lastModified(),
                        trackIds = trackIds,
                        uri = file.absolutePath,
                        isPinned = pinnedIndexMap.containsKey(normalizePlaylistKey(name)),
                        author = author,
                        note = note
                    )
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

    fun generateUniquePlaylistName(baseName: String): String {
        val cleanBase = sanitizePlaylistName(baseName)
        val existingKeys = listPlaylists().map { normalizePlaylistKey(it.name) }.toSet()
        if (!existingKeys.contains(cleanBase.lowercase())) return cleanBase
        var n = 2
        while (existingKeys.contains("$cleanBase ($n)".lowercase())) {
            n++
        }
        return "$cleanBase ($n)"
    }

    fun savePlaylist(playlist: Playlist) {
        val sanitized = sanitizePlaylistName(playlist.name)
        val targetFile = File(playlistDir, "$sanitized.m3u")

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
            targetFile.bufferedWriter().use { out ->
                out.write("$sanitized\n")
                out.write("$totalSeconds\n")
                if (cleanAuthor != null) out.write("#QUASAR_AUTHOR:$cleanAuthor\n")
                if (cleanNote != null) out.write("#QUASAR_NOTE:$cleanNote\n")
                playlist.trackIds.forEach { tid ->
                    out.write("$tid\n")
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun updatePlaylistDetails(
        playlist: Playlist,
        newName: String,
        newAuthor: String?,
        newNote: String?
    ): Boolean {
        val sanitizedNew = sanitizePlaylistName(newName)
        if (sanitizedNew.isBlank()) return false

        val oldKey = normalizePlaylistKey(playlist.name)
        val newKey = sanitizedNew.lowercase()

        val existing = listPlaylists()
        val conflict = existing.any {
            normalizePlaylistKey(it.name) == newKey &&
                it.uri != playlist.uri &&
                normalizePlaylistKey(it.name) != oldKey
        }
        if (conflict) return false

        val oldFile = playlist.uri?.let { File(it) } ?: File(playlistDir, "${sanitizePlaylistName(playlist.name)}.m3u")
        val newFile = File(playlistDir, "$sanitizedNew.m3u")
        if (oldFile.exists() && !oldFile.absolutePath.equals(newFile.absolutePath, ignoreCase = true)) {
            if (!oldFile.renameTo(newFile)) {
                oldFile.copyTo(newFile, overwrite = true)
                oldFile.delete()
            }
        }

        val updated = playlist.copy(
            name = sanitizedNew,
            uri = newFile.absolutePath,
            author = newAuthor?.trim()?.replace(Regex("[\\r\\n]+"), " ")?.take(60)?.ifEmpty { null },
            note = newNote?.trim()?.replace(Regex("[\\r\\n]+"), " ")?.take(140)?.ifEmpty { null }
        )
        savePlaylist(updated)

        if (playlist.created > 0L && newFile.exists()) {
            try { newFile.setLastModified(playlist.created) } catch (_: Exception) {}
        }

        val pinnedKeys = getPinnedPlaylistKeys().toMutableList()
        val idx = pinnedKeys.indexOf(oldKey)
        if (idx != -1) {
            pinnedKeys[idx] = newKey
            settings.setPinnedPlaylistKeys(pinnedKeys)
        }
        return true
    }

    fun deletePlaylist(playlist: Playlist) {
        val key = normalizePlaylistKey(playlist.name)
        val pinnedKeys = getPinnedPlaylistKeys().toMutableList()
        if (pinnedKeys.removeAll { it == key }) {
            settings.setPinnedPlaylistKeys(pinnedKeys)
        }
        val file = playlist.uri?.let { File(it) } ?: File(playlistDir, "${sanitizePlaylistName(playlist.name)}.m3u")
        if (file.exists()) file.delete()
    }

    fun addTrackToPlaylist(playlist: Playlist, trackId: String): Boolean {
        if (playlist.trackIds.contains(trackId)) return false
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
        if (removed) savePlaylist(playlist)
        return removed
    }

    fun findPlaylistsContainingTrack(trackId: String): List<Playlist> {
        return listPlaylists().filter { trackId in it.trackIds }
    }
}
