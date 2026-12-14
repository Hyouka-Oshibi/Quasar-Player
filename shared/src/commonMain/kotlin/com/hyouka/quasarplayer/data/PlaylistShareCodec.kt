package com.hyouka.quasarplayer.data

import com.hyouka.quasarplayer.source.SearchResult
import com.hyouka.quasarplayer.source.SourceType
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.abs

sealed class SharedTrackItem {
    data class YouTube(val videoId: String) : SharedTrackItem()
    data class SoundCloudId(val trackId: String) : SharedTrackItem()
    data class DirectUrl(val url: String) : SharedTrackItem()
    data class SearchQuery(
        val title: String,
        val artist: String?,
        val durationSec: Long = 0L
    ) : SharedTrackItem()
    data class LocalFallback(
        val title: String,
        val artist: String?,
        val durationSec: Long
    ) : SharedTrackItem()
}

data class SharedPlaylist(
    val name: String,
    val items: List<SharedTrackItem>,
    val author: String? = null,
    val note: String? = null,
    val totalDurationSec: Long? = null
)

data class SharedTrack(
    val title: String,
    val item: SharedTrackItem
)

data class TrackEncodeResult(
    val code: String,
    val isDownloadable: Boolean
)

data class PlaylistEncodeResult(
    val code: String,
    val totalCount: Int,
    val downloadableCount: Int,
    val localOnlyCount: Int
)

sealed class ImportTrackSlot {
    data class Matched(val item: SharedTrackItem, val existingTrack: Track) : ImportTrackSlot()
    data class MissingDownloadable(val item: SharedTrackItem) : ImportTrackSlot()
    data class MissingLocalOnly(val item: SharedTrackItem.LocalFallback) : ImportTrackSlot()
}

data class PlaylistImportPlan(
    val playlistName: String,
    val slots: List<ImportTrackSlot>,
    val author: String? = null,
    val note: String? = null,
    val totalDurationSec: Long? = null
) {
    val matchedCount: Int get() = slots.count { it is ImportTrackSlot.Matched }
    val missingDownloadableCount: Int get() = slots.count { it is ImportTrackSlot.MissingDownloadable }
    val localOnlyCount: Int get() = slots.count { it is ImportTrackSlot.MissingLocalOnly }

    /**
     * Best-effort total duration in ms: uses encoded duration from share code when available,
     * falling back to the sum of matched local tracks' durations.
     */
    val estimatedTotalDurationMs: Long
        get() = totalDurationSec?.takeIf { it > 0L }?.times(1000L)
            ?: slots.filterIsInstance<ImportTrackSlot.Matched>().sumOf { it.existingTrack.durationMs }
}

data class ExtractedTrackSource(
    val sourceType: SourceType? = null,
    val sourceId: String? = null,
    val sourceUrl: String? = null
)

object PlaylistShareCodec {
    private const val PREFIX_V1 = "QPL1"
    private const val PREFIX_V2 = "QPL2"
    private const val PREFIX_TRACK_V1 = "QTR1"

    private val ytUrlRegex = Regex("(?:youtube\\.com/watch\\?v=|youtu\\.be/|youtube\\.com/shorts/|youtube\\.com/embed/)([A-Za-z0-9_-]{11})")
    private val bracketIdRegex = Regex("\\[([^\\[\\]]+)\\]\\.[A-Za-z0-9]+$")
    private val ytIdRegex = Regex("^[A-Za-z0-9_-]{11}$")
    private val scNumericIdRegex = Regex("^\\d{5,10}$")
    private val scDoubleIdRegex = Regex("^\\d+\\.\\d+(?:[eE]\\+?\\d+)?$")

    @OptIn(ExperimentalEncodingApi::class)
    private val base64UrlNoPad = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)

    fun encodeTrack(
        track: Track,
        readPurl: (Track) -> String? = { null }
    ): TrackEncodeResult {
        val cleanTitle = track.title.trim().take(80).ifEmpty { "Track" }
        val encodedTitle = percentEncode(cleanTitle)
        val item = toSharedTrackItem(track, readPurl)
        val encodedItem = encodeSharedItem(item)
        val isDownloadable = item !is SharedTrackItem.LocalFallback
        return TrackEncodeResult(
            code = "$PREFIX_TRACK_V1|$encodedTitle|$encodedItem",
            isDownloadable = isDownloadable
        )
    }

    fun formatTrackShareMessage(track: Track, code: String): String {
        val artistPart = track.artist?.takeIf { it.isNotBlank() && !it.equals("Unknown Artist", ignoreCase = true) }
        return buildString {
            append(track.title.trim().ifEmpty { "Track" })
            if (artistPart != null) append(" — $artistPart")
            append("\n")
            append(code)
        }
    }

    fun decodeTrack(rawInput: String?): SharedTrack? {
        if (rawInput.isNullOrBlank()) return null
        val startIdx = rawInput.indexOf("$PREFIX_TRACK_V1|")
        if (startIdx == -1) return null

        val tail = rawInput.substring(startIdx)
        val endIdx = tail.indexOfFirst { it.isWhitespace() }
        val token = if (endIdx == -1) tail else tail.substring(0, endIdx)

        val parts = token.split('|', limit = 3)
        if (parts.size != 3 || parts[0] != PREFIX_TRACK_V1) return null

        val title = percentDecode(parts[1]).ifEmpty { "Shared Track" }
        val item = decodeSharedItem(parts[2]) ?: return null
        return SharedTrack(title = title, item = item)
    }

    fun matchSingleTrack(
        shared: SharedTrack,
        libraryTracks: List<Track>,
        readPurl: (Track) -> String? = { null }
    ): ImportTrackSlot {
        val plan = buildImportPlan(
            shared = SharedPlaylist(name = shared.title, items = listOf(shared.item)),
            libraryTracks = libraryTracks,
            readPurl = readPurl
        )
        return plan.slots.first()
    }

    fun encode(
        playlistName: String,
        tracks: List<Track>,
        author: String? = null,
        note: String? = null,
        readPurl: (Track) -> String? = { null }
    ): PlaylistEncodeResult {
        val cleanName = playlistName.trim().ifEmpty { "Playlist" }
        val encodedName = percentEncode(cleanName)
        val cleanAuthor = author?.trim()?.take(60)?.ifEmpty { null }
        val cleanNote = note?.trim()?.replace(Regex("\\s+"), " ")?.take(140)?.ifEmpty { null }
        val totalDurationSec = (tracks.sumOf { it.durationMs } / 1000L).coerceAtLeast(0L)

        var downloadableCount = 0
        var localOnlyCount = 0

        val encodedItems = tracks.map { track ->
            val item = toSharedTrackItem(track, readPurl)
            if (item is SharedTrackItem.LocalFallback) localOnlyCount++ else downloadableCount++
            encodeSharedItem(item)
        }

        val itemsStr = encodedItems.joinToString(",")
        val code = if (cleanAuthor != null || cleanNote != null || totalDurationSec > 0L) {
            val encodedAuthor = cleanAuthor?.let { percentEncode(it) }.orEmpty()
            val encodedNote = cleanNote?.let { percentEncode(it) }.orEmpty()
            val durStr = if (totalDurationSec > 0L) totalDurationSec.toString() else ""
            "$PREFIX_V2|$encodedName|$encodedAuthor|$encodedNote|$durStr|$itemsStr"
        } else {
            "$PREFIX_V1|$encodedName|$itemsStr"
        }

        return PlaylistEncodeResult(
            code = code,
            totalCount = tracks.size,
            downloadableCount = downloadableCount,
            localOnlyCount = localOnlyCount
        )
    }

    private fun encodeSharedItem(item: SharedTrackItem): String {
        return when (item) {
            is SharedTrackItem.YouTube -> "y:${item.videoId}"
            is SharedTrackItem.SoundCloudId -> "s:${item.trackId}"
            is SharedTrackItem.DirectUrl -> "u:${base64UrlEncode(item.url)}"
            is SharedTrackItem.SearchQuery -> {
                val payload = "${item.title}\t${item.artist.orEmpty()}\t${item.durationSec}"
                "l:${base64UrlEncode(payload)}"
            }
            is SharedTrackItem.LocalFallback -> {
                val payload = "${item.title}\t${item.artist.orEmpty()}\t${item.durationSec}"
                "l:${base64UrlEncode(payload)}"
            }
        }
    }

    private fun decodeSharedItem(rawItem: String): SharedTrackItem? {
        val trimmed = rawItem.trim()
        if (trimmed.length < 3 || trimmed[1] != ':') return null
        val type = trimmed[0]
        val value = trimmed.substring(2)
        return when (type) {
            'y' -> if (ytIdRegex.matches(value)) SharedTrackItem.YouTube(value) else null
            's' -> normalizeSoundCloudNumericId(value)?.let { SharedTrackItem.SoundCloudId(it) }
            'u' -> {
                val decodedUrl = base64UrlDecode(value)?.trim()
                if (!decodedUrl.isNullOrBlank() &&
                    (decodedUrl.startsWith("https://") || decodedUrl.startsWith("http://"))
                ) SharedTrackItem.DirectUrl(decodedUrl) else null
            }
            'l' -> {
                val decodedPayload = base64UrlDecode(value)
                if (!decodedPayload.isNullOrBlank()) {
                    val fields = decodedPayload.split('\t')
                    val title = fields.getOrNull(0)?.trim().orEmpty()
                    val artist = fields.getOrNull(1)?.trim()?.ifEmpty { null }
                    val durationSec = fields.getOrNull(2)?.toLongOrNull() ?: 0L
                    if (title.isNotEmpty()) SharedTrackItem.LocalFallback(title, artist, durationSec) else null
                } else null
            }
            else -> null
        }
    }

    fun formatShareMessage(
        playlistName: String,
        author: String?,
        note: String?,
        code: String
    ): String {
        val cleanName = playlistName.trim().ifEmpty { "Playlist" }
        val cleanAuthor = author?.trim()?.ifEmpty { null }
        val cleanNote = note?.trim()?.ifEmpty { null }
        return buildString {
            append(cleanName)
            if (cleanAuthor != null) append(" — by $cleanAuthor")
            if (cleanNote != null) append("\n\"$cleanNote\"")
            append("\n")
            append(code)
        }
    }

    fun decode(rawInput: String?): SharedPlaylist? {
        if (rawInput.isNullOrBlank()) return null

        val idxV2 = rawInput.indexOf("$PREFIX_V2|")
        val idxV1 = rawInput.indexOf("$PREFIX_V1|")
        val startIdx = when {
            idxV2 != -1 && idxV1 != -1 -> minOf(idxV2, idxV1)
            idxV2 != -1 -> idxV2
            idxV1 != -1 -> idxV1
            else -> return null
        }

        val tail = rawInput.substring(startIdx)
        val endIdx = tail.indexOfFirst { it.isWhitespace() }
        val token = if (endIdx == -1) tail else tail.substring(0, endIdx)

        val name: String
        val author: String?
        val note: String?
        val totalDurationSec: Long?
        val itemsPart: String

        if (token.startsWith("$PREFIX_V2|")) {
            val parts = token.split('|', limit = 6)
            when (parts.size) {
                6 -> {
                    name = percentDecode(parts[1]).ifEmpty { "Imported Playlist" }
                    author = percentDecode(parts[2]).ifEmpty { null }
                    note = percentDecode(parts[3]).ifEmpty { null }
                    totalDurationSec = parts[4].trim().toLongOrNull()?.takeIf { it > 0L }
                    itemsPart = parts[5].trim()
                }
                5 -> {
                    name = percentDecode(parts[1]).ifEmpty { "Imported Playlist" }
                    author = percentDecode(parts[2]).ifEmpty { null }
                    note = percentDecode(parts[3]).ifEmpty { null }
                    totalDurationSec = null
                    itemsPart = parts[4].trim()
                }
                else -> return null
            }
        } else if (token.startsWith("$PREFIX_V1|")) {
            val parts = token.split('|', limit = 3)
            if (parts.size != 3 || parts[0] != PREFIX_V1) return null
            name = percentDecode(parts[1]).ifEmpty { "Imported Playlist" }
            author = null
            note = null
            totalDurationSec = null
            itemsPart = parts[2].trim()
        } else {
            return null
        }

        if (itemsPart.isEmpty()) return null

        val items = itemsPart.split(',').mapNotNull { decodeSharedItem(it) }

        if (items.isEmpty()) return null
        return SharedPlaylist(
            name = name,
            items = items,
            author = author,
            note = note,
            totalDurationSec = totalDurationSec
        )
    }

    fun toSharedTrackItem(
        track: Track,
        readPurl: (Track) -> String? = { null }
    ): SharedTrackItem {
        val extracted = extractTrackSource(track, readPurl)

        if (extracted.sourceType == SourceType.YOUTUBE && !extracted.sourceId.isNullOrBlank() && ytIdRegex.matches(extracted.sourceId)) {
            return SharedTrackItem.YouTube(extracted.sourceId)
        }

        val url = extracted.sourceUrl
        if (!url.isNullOrBlank()) {
            val ytId = extractYouTubeIdFromUrl(url)
            if (ytId != null) return SharedTrackItem.YouTube(ytId)

            if (url.contains("soundcloud.com", ignoreCase = true) && url.contains("/s-")) {
                return SharedTrackItem.DirectUrl(url)
            }
        }

        if (extracted.sourceType == SourceType.SOUNDCLOUD) {
            val normalizedScId = extracted.sourceId?.let { normalizeSoundCloudNumericId(it) }
            if (normalizedScId != null) {
                return SharedTrackItem.SoundCloudId(normalizedScId)
            }
        }

        if (!url.isNullOrBlank() && (url.startsWith("https://") || url.startsWith("http://"))) {
            return SharedTrackItem.DirectUrl(url)
        }

        return SharedTrackItem.LocalFallback(
            title = track.title,
            artist = track.artist,
            durationSec = (track.durationMs / 1000L).coerceAtLeast(0L)
        )
    }

    fun extractTrackSource(
        track: Track,
        readPurl: (Track) -> String? = { null }
    ): ExtractedTrackSource {
        val storedUrl = track.sourceUrl?.trim()?.ifEmpty { null }
        val storedId = track.sourceId?.trim()?.ifEmpty { null }
        val storedType = when (track.sourceType?.uppercase()) {
            "YOUTUBE" -> SourceType.YOUTUBE
            "SOUNDCLOUD" -> SourceType.SOUNDCLOUD
            else -> null
        }

        if (storedUrl != null) {
            val ytId = extractYouTubeIdFromUrl(storedUrl)
            if (ytId != null) {
                return ExtractedTrackSource(SourceType.YOUTUBE, ytId, storedUrl)
            }
            if (storedUrl.contains("soundcloud.com", ignoreCase = true)) {
                val scId = storedId?.let { normalizeSoundCloudNumericId(it) }
                return ExtractedTrackSource(SourceType.SOUNDCLOUD, scId, storedUrl)
            }
        }

        if (storedType == SourceType.YOUTUBE && storedId != null && ytIdRegex.matches(storedId)) {
            return ExtractedTrackSource(SourceType.YOUTUBE, storedId, "https://www.youtube.com/watch?v=$storedId")
        }
        if (storedType == SourceType.SOUNDCLOUD) {
            val scId = storedId?.let { normalizeSoundCloudNumericId(it) }
            if (scId != null) {
                return ExtractedTrackSource(SourceType.SOUNDCLOUD, scId, storedUrl)
            }
        }

        val fromFilename = extractSourceFromFilename(extractFilename(track.uri))
        if (fromFilename.sourceType != null && fromFilename.sourceId != null) {
            return fromFilename
        }

        val purl = try {
            readPurl(track)?.trim()?.ifEmpty { null }
        } catch (_: Exception) {
            null
        }
        if (purl != null) {
            val ytId = extractYouTubeIdFromUrl(purl)
            if (ytId != null) {
                return ExtractedTrackSource(SourceType.YOUTUBE, ytId, purl)
            }
            if (purl.contains("soundcloud.com", ignoreCase = true)) {
                return ExtractedTrackSource(SourceType.SOUNDCLOUD, null, purl)
            }
            if (purl.startsWith("https://") || purl.startsWith("http://")) {
                return ExtractedTrackSource(null, null, purl)
            }
        }

        return ExtractedTrackSource()
    }

    /**
     * Lookup keys for every track in [libraryTracks] that carries a source identity, used to mark
     * search results as "already downloaded". Keys are checked independently (no IO, no Opus purl scan):
     * stored sourceType/sourceId/sourceUrl fields, the `[video/track id]` bracket in the filename that
     * every downloader writes (`Title [testVideo01].opus`, SC ids are numeric), and normalized URLs.
     * Format: `YOUTUBE:<videoId>`, `SOUNDCLOUD:<numericId>`, `URL:<normalizedUrl>`.
     */
    fun downloadedSourceKeys(libraryTracks: List<Track>): Set<String> {
        val keys = mutableSetOf<String>()

        fun addSourceKey(type: SourceType?, rawId: String?) {
            val id = rawId?.trim()?.takeIf { it.isNotEmpty() } ?: return
            // Infer from id shape when the stored type is missing (11-char YouTube ids and
            // 5–10 digit SoundCloud ids can't overlap in practice for downloaded tracks).
            val resolvedType = type
                ?: if (ytIdRegex.matches(id)) SourceType.YOUTUBE
                else if (normalizeSoundCloudNumericId(id) != null) SourceType.SOUNDCLOUD
                else return
            keys += "${resolvedType.name}:$id"
            // SoundCloud ids also arrive as double form ("123456789.0") from some extractors.
            if (resolvedType == SourceType.SOUNDCLOUD) {
                normalizeSoundCloudNumericId(id)?.let { keys += "${resolvedType.name}:$it" }
            }
        }

        fun addUrlKey(url: String?) {
            val cleanUrl = url?.trim()?.takeIf { it.isNotEmpty() } ?: return
            keys += "URL:${normalizeUrl(cleanUrl)}"
            extractYouTubeIdFromUrl(cleanUrl)?.let { keys += "${SourceType.YOUTUBE.name}:$it" }
        }

        for (track in libraryTracks) {
            // Stored fields (saved by every downloader) and the filename bracket are independent
            // sources: a rescan can lose one (e.g. Android scan restores fields only from the JSON
            // index) while the other still identifies the track.
            val storedType = when (track.sourceType?.uppercase()) {
                "YOUTUBE" -> SourceType.YOUTUBE
                "SOUNDCLOUD" -> SourceType.SOUNDCLOUD
                else -> null
            }
            addSourceKey(storedType, track.sourceId)
            addUrlKey(track.sourceUrl)

            val fromFilename = extractSourceFromFilename(extractFilename(track.uri))
            addSourceKey(fromFilename.sourceType, fromFilename.sourceId)
            addUrlKey(fromFilename.sourceUrl)

            // Combined extraction also synthesizes a canonical YouTube URL from stored type+id.
            val extracted = extractTrackSource(track)
            addSourceKey(extracted.sourceType, extracted.sourceId)
            addUrlKey(extracted.sourceUrl)
        }
        return keys
    }

    /**
     * True when [result] is already in the library, per [downloadedSourceKeys]: exact source id
     * match first (SearchResult.id is the YouTube videoId / SoundCloud numeric track id — the same
     * value stored in the filename bracket), then normalized webpage URL (covers SoundCloud tracks
     * whose numeric id could not be resolved when downloaded). Never matches on title alone.
     */
    fun isAlreadyDownloaded(result: SearchResult, downloadedKeys: Set<String>): Boolean {
        if (downloadedKeys.isEmpty()) return false

        val id = result.id.trim()
        if (id.isNotEmpty()) {
            if ("${result.source.name}:$id" in downloadedKeys) return true
            if (result.source == SourceType.SOUNDCLOUD) {
                normalizeSoundCloudNumericId(id)?.let { normalized ->
                    if ("${result.source.name}:$normalized" in downloadedKeys) return true
                }
            }
        }
        extractYouTubeIdFromUrl(result.webpageUrl)?.let { ytId ->
            if ("${SourceType.YOUTUBE.name}:$ytId" in downloadedKeys) return true
        }
        return "URL:${normalizeUrl(result.webpageUrl)}" in downloadedKeys
    }

    /**
     * Matches a batch of peer-library track share codes (e.g. `QTR1|...`) against [libraryTracks]
     * in a single index pass, returning the subset of [shareCodes] already present locally.
     */
    fun findAlreadyDownloadedShareCodes(
        shareCodes: List<String>,
        libraryTracks: List<Track>,
        readPurl: (Track) -> String? = { null }
    ): Set<String> {
        if (shareCodes.isEmpty() || libraryTracks.isEmpty()) return emptySet()
        val decodedPairs = shareCodes.mapNotNull { code ->
            decodeTrack(code)?.let { code to it.item }
        }
        if (decodedPairs.isEmpty()) return emptySet()

        val plan = buildImportPlan(
            shared = SharedPlaylist(name = "", items = decodedPairs.map { it.second }),
            libraryTracks = libraryTracks,
            readPurl = readPurl
        )
        val matched = HashSet<String>()
        plan.slots.forEachIndexed { idx, slot ->
            if (slot is ImportTrackSlot.Matched) {
                matched.add(decodedPairs[idx].first)
            }
        }
        return matched
    }

    /**
     * Filters local [tracks] by title/artist substring, or—when [query] is a media URL—by
     * matching the extracted YouTube/SoundCloud ID or normalized URL against stored track
     * metadata and filename `[id]` brackets (works 100% offline on both Bare and Full editions).
     */
    fun filterLibraryTracks(tracks: List<Track>, query: String): List<Track> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return tracks

        val looksLikeUrl = trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.contains("youtu.be/", ignoreCase = true) ||
            trimmed.contains("youtube.com/", ignoreCase = true) ||
            trimmed.contains("soundcloud.com/", ignoreCase = true)

        if (!looksLikeUrl) {
            return tracks.filter {
                it.title.contains(trimmed, ignoreCase = true) ||
                    (it.artist?.contains(trimmed, ignoreCase = true) == true)
            }
        }

        val queryYtId = extractYouTubeIdFromUrl(trimmed)
        val queryScId = Regex("""soundcloud\.com/tracks/(\d{5,12})""", RegexOption.IGNORE_CASE)
            .find(trimmed)?.groupValues?.get(1)
        val queryNormUrl = normalizeUrl(trimmed)

        return tracks.filter { track ->
            if (track.title.contains(trimmed, ignoreCase = true) ||
                (track.artist?.contains(trimmed, ignoreCase = true) == true)
            ) {
                return@filter true
            }

            val fromFilename = extractSourceFromFilename(extractFilename(track.uri))
            val extracted = extractTrackSource(track) { null }
            val trackIds = listOfNotNull(
                track.sourceId?.trim()?.takeIf { it.isNotEmpty() },
                fromFilename.sourceId,
                extracted.sourceId
            )

            if (queryYtId != null && trackIds.any { it == queryYtId }) {
                return@filter true
            }
            if (queryScId != null && trackIds.any { it == queryScId || normalizeSoundCloudNumericId(it) == queryScId }) {
                return@filter true
            }

            val trackUrls = listOfNotNull(
                track.sourceUrl?.trim()?.takeIf { it.isNotEmpty() },
                extracted.sourceUrl
            )
            if (queryNormUrl.isNotEmpty() && trackUrls.any { normalizeUrl(it) == queryNormUrl }) {
                return@filter true
            }

            if (queryYtId != null && trackUrls.any { extractYouTubeIdFromUrl(it) == queryYtId }) {
                return@filter true
            }

            false
        }
    }

    fun extractSourceFromFilename(filename: String): ExtractedTrackSource {
        val match = bracketIdRegex.find(filename.trim()) ?: return ExtractedTrackSource()
        val rawId = match.groupValues[1].trim()
        if (rawId.isEmpty()) return ExtractedTrackSource()

        val normalizedScId = normalizeSoundCloudNumericId(rawId)
        if (normalizedScId != null) {
            return ExtractedTrackSource(SourceType.SOUNDCLOUD, normalizedScId, null)
        }

        if (ytIdRegex.matches(rawId)) {
            return ExtractedTrackSource(SourceType.YOUTUBE, rawId, "https://www.youtube.com/watch?v=$rawId")
        }

        return ExtractedTrackSource()
    }

    fun buildImportPlan(
        shared: SharedPlaylist,
        libraryTracks: List<Track>,
        readPurl: (Track) -> String? = { null }
    ): PlaylistImportPlan {
        val byYtId = mutableMapOf<String, Track>()
        val byScId = mutableMapOf<String, Track>()
        val byNormalizedUrl = mutableMapOf<String, Track>()

        val unindexedTracks = mutableListOf<Track>()
        for (track in libraryTracks) {
            val fast = extractTrackSource(track) { null }
            var indexed = false
            if (fast.sourceType == SourceType.YOUTUBE && !fast.sourceId.isNullOrBlank()) {
                if (!byYtId.containsKey(fast.sourceId)) byYtId[fast.sourceId] = track
                indexed = true
            } else if (fast.sourceType == SourceType.SOUNDCLOUD && !fast.sourceId.isNullOrBlank()) {
                if (!byScId.containsKey(fast.sourceId)) byScId[fast.sourceId] = track
                indexed = true
            }
            if (!fast.sourceUrl.isNullOrBlank()) {
                val norm = normalizeUrl(fast.sourceUrl)
                if (!byNormalizedUrl.containsKey(norm)) byNormalizedUrl[norm] = track
                indexed = true
            }
            if (fast.sourceId.isNullOrBlank()) {
                val fromFilename = extractSourceFromFilename(extractFilename(track.uri))
                if (fromFilename.sourceType == SourceType.YOUTUBE && !fromFilename.sourceId.isNullOrBlank()) {
                    if (!byYtId.containsKey(fromFilename.sourceId)) byYtId[fromFilename.sourceId] = track
                    indexed = true
                } else if (fromFilename.sourceType == SourceType.SOUNDCLOUD && !fromFilename.sourceId.isNullOrBlank()) {
                    if (!byScId.containsKey(fromFilename.sourceId)) byScId[fromFilename.sourceId] = track
                    indexed = true
                }
            }
            if (!indexed) {
                unindexedTracks.add(track)
            }
        }

        val needsUrlScan = shared.items.any {
            it is SharedTrackItem.DirectUrl || it is SharedTrackItem.SoundCloudId || it is SharedTrackItem.YouTube
        }
        if (needsUrlScan && unindexedTracks.isNotEmpty()) {
            for (track in unindexedTracks) {
                val purl = try { readPurl(track)?.trim()?.ifEmpty { null } } catch (_: Exception) { null } ?: continue
                val ytId = extractYouTubeIdFromUrl(purl)
                if (ytId != null && !byYtId.containsKey(ytId)) {
                    byYtId[ytId] = track
                }
                val norm = normalizeUrl(purl)
                if (!byNormalizedUrl.containsKey(norm)) {
                    byNormalizedUrl[norm] = track
                }
            }
        }

        val slots = shared.items.map { item ->
            when (item) {
                is SharedTrackItem.YouTube -> {
                    val match = byYtId[item.videoId]
                        ?: byNormalizedUrl[normalizeUrl("https://www.youtube.com/watch?v=${item.videoId}")]
                    if (match != null) ImportTrackSlot.Matched(item, match)
                    else ImportTrackSlot.MissingDownloadable(item)
                }
                is SharedTrackItem.SoundCloudId -> {
                    val match = byScId[item.trackId]
                    if (match != null) ImportTrackSlot.Matched(item, match)
                    else ImportTrackSlot.MissingDownloadable(item)
                }
                is SharedTrackItem.DirectUrl -> {
                    val ytId = extractYouTubeIdFromUrl(item.url)
                    val match = (if (ytId != null) byYtId[ytId] else null)
                        ?: byNormalizedUrl[normalizeUrl(item.url)]
                    if (match != null) ImportTrackSlot.Matched(item, match)
                    else ImportTrackSlot.MissingDownloadable(item)
                }
                is SharedTrackItem.SearchQuery -> {
                    val match = findFuzzyLocalMatch(
                        SharedTrackItem.LocalFallback(item.title, item.artist, item.durationSec),
                        libraryTracks
                    )
                    if (match != null) ImportTrackSlot.Matched(item, match)
                    else ImportTrackSlot.MissingDownloadable(item)
                }
                is SharedTrackItem.LocalFallback -> {
                    val match = findFuzzyLocalMatch(item, libraryTracks)
                    if (match != null) ImportTrackSlot.Matched(item, match)
                    else ImportTrackSlot.MissingLocalOnly(item)
                }
            }
        }

        return PlaylistImportPlan(
            playlistName = shared.name,
            slots = slots,
            author = shared.author,
            note = shared.note,
            totalDurationSec = shared.totalDurationSec
        )
    }

    /**
     * Pure-Kotlin multiplatform Ogg OpusTags `purl` / URL `comment` extractor.
     * Parses Ogg pages directly from raw header bytes so embedded artwork packets won't break parsing.
     */
    fun extractPurlFromOpusBytes(data: ByteArray): String? {
        val opusTagsBytes = readOpusTagsPacket(data) ?: return null
        if (opusTagsBytes.size < 16) return null
        if (opusTagsBytes.decodeToString(0, 8) != "OpusTags") return null

        var pos = 8
        fun readIntLE(): Int {
            val v = (opusTagsBytes[pos].toInt() and 0xFF) or
                ((opusTagsBytes[pos + 1].toInt() and 0xFF) shl 8) or
                ((opusTagsBytes[pos + 2].toInt() and 0xFF) shl 16) or
                ((opusTagsBytes[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4
            return v
        }

        if (opusTagsBytes.size - pos < 4) return null
        val vendorLen = readIntLE()
        if (vendorLen < 0 || vendorLen > opusTagsBytes.size - pos) return null
        pos += vendorLen

        if (opusTagsBytes.size - pos < 4) return null
        val commentCount = readIntLE()
        if (commentCount <= 0 || commentCount > 256) return null

        var fallbackCommentUrl: String? = null
        for (i in 0 until commentCount) {
            if (opusTagsBytes.size - pos < 4) break
            val len = readIntLE()
            if (len < 0 || len > opusTagsBytes.size - pos) break
            val startPos = pos
            if (len <= 2048) {
                val commentStr = opusTagsBytes.decodeToString(startPos, startPos + len)
                val eqIdx = commentStr.indexOf('=')
                if (eqIdx > 0) {
                    val key = commentStr.substring(0, eqIdx).lowercase()
                    val value = commentStr.substring(eqIdx + 1).trim()
                    if (key == "purl" && (value.startsWith("http://") || value.startsWith("https://"))) {
                        return value
                    }
                    if (key == "comment" && fallbackCommentUrl == null &&
                        (value.contains("youtube.com/") || value.contains("youtu.be/") || value.contains("soundcloud.com/"))
                    ) {
                        val urlMatch = Regex("https?://\\S+").find(value)?.value
                        if (urlMatch != null) fallbackCommentUrl = urlMatch
                    }
                }
            }
            pos = startPos + len
        }
        return fallbackCommentUrl
    }

    private fun readOpusTagsPacket(data: ByteArray): ByteArray? {
        if (data.size < 27) return null

        val chunks = mutableListOf<ByteArray>()
        var totalPacketSize = 0
        var pos = 0
        var capturingTags = false

        while (pos + 27 <= data.size) {
            if (data[pos] != 'O'.code.toByte() ||
                data[pos + 1] != 'g'.code.toByte() ||
                data[pos + 2] != 'g'.code.toByte() ||
                data[pos + 3] != 'S'.code.toByte()
            ) {
                break
            }
            val headerType = data[pos + 5].toInt() and 0xFF
            val numSegments = data[pos + 26].toInt() and 0xFF
            val segTableEnd = pos + 27 + numSegments
            if (segTableEnd > data.size) break

            var payloadLen = 0
            for (s in 0 until numSegments) {
                payloadLen += data[pos + 27 + s].toInt() and 0xFF
            }
            val payloadStart = segTableEnd
            val payloadEnd = minOf(payloadStart + payloadLen, data.size)

            if (!capturingTags) {
                if (payloadEnd - payloadStart >= 8 &&
                    data.decodeToString(payloadStart, payloadStart + 8) == "OpusTags"
                ) {
                    capturingTags = true
                    val slice = data.copyOfRange(payloadStart, payloadEnd)
                    chunks.add(slice)
                    totalPacketSize += slice.size
                    if (numSegments > 0 && (data[pos + 27 + numSegments - 1].toInt() and 0xFF) < 255) {
                        break
                    }
                }
            } else {
                if ((headerType and 0x01) != 0) {
                    val slice = data.copyOfRange(payloadStart, payloadEnd)
                    chunks.add(slice)
                    totalPacketSize += slice.size
                    if (numSegments > 0 && (data[pos + 27 + numSegments - 1].toInt() and 0xFF) < 255) {
                        break
                    }
                } else {
                    break
                }
            }

            if (payloadStart + payloadLen > data.size) break
            pos = payloadStart + payloadLen
        }

        if (!capturingTags) return null
        val out = ByteArray(totalPacketSize)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(out, offset)
            offset += chunk.size
        }
        return out
    }

    private fun findFuzzyLocalMatch(item: SharedTrackItem.LocalFallback, tracks: List<Track>): Track? {
        val targetTitle = normalizeText(item.title)
        if (targetTitle.isEmpty()) return null
        val targetArtist = item.artist?.let { normalizeText(it) }?.takeIf { it.isNotEmpty() && it != "unknown artist" }

        return tracks.firstOrNull { track ->
            val trackTitle = normalizeText(track.title)
            if (trackTitle != targetTitle) return@firstOrNull false

            val trackArtist = track.artist?.let { normalizeText(it) }?.takeIf { it.isNotEmpty() && it != "unknown artist" }
            val artistMatches = targetArtist == null || trackArtist == null || trackArtist == targetArtist
            val trackDurSec = track.durationMs / 1000L
            val durationMatches = item.durationSec <= 0L || trackDurSec <= 0L || abs(trackDurSec - item.durationSec) <= 3L

            artistMatches && durationMatches
        }
    }

    fun extractYouTubeIdFromUrl(url: String): String? {
        return ytUrlRegex.find(url)?.groupValues?.getOrNull(1)
    }

    fun normalizeSoundCloudNumericId(raw: String): String? {
        val trimmed = raw.trim()
        if (scNumericIdRegex.matches(trimmed)) {
            return trimmed
        }
        if (scDoubleIdRegex.matches(trimmed)) {
            val asLong = trimmed.toDoubleOrNull()?.toLong()
            if (asLong != null && asLong >= 10000L) {
                return asLong.toString()
            }
        }
        return null
    }

    private fun extractFilename(uriOrPath: String): String {
        val decoded = percentDecodeRaw(uriOrPath)
        val afterColon = decoded.substringAfterLast(':')
        return afterColon.substringAfterLast('/').substringAfterLast('\\')
    }

    private fun normalizeUrl(url: String): String {
        val ytId = extractYouTubeIdFromUrl(url)
        if (ytId != null) return "yt:$ytId"
        return url.trim()
            .lowercase()
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
            .removePrefix("m.")
            .substringBefore('?')
            .trimEnd('/')
    }

    private fun normalizeText(text: String): String {
        return text.lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun percentEncode(raw: String): String {
        val bytes = raw.encodeToByteArray()
        val hex = "0123456789ABCDEF"
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val u = b.toInt() and 0xFF
            val isUnreserved = (u in 'A'.code..'Z'.code) ||
                (u in 'a'.code..'z'.code) ||
                (u in '0'.code..'9'.code) ||
                u == '-'.code || u == '_'.code || u == '.'.code || u == '*'.code
            if (isUnreserved) {
                sb.append(u.toChar())
            } else {
                sb.append('%')
                sb.append(hex[u ushr 4])
                sb.append(hex[u and 0x0F])
            }
        }
        return sb.toString()
    }

    fun percentDecode(encoded: String): String = percentDecodeRaw(encoded).trim()

    private fun percentDecodeRaw(encoded: String): String {
        return try {
            val out = ByteArray(encoded.length * 3)
            var outIdx = 0
            var i = 0
            while (i < encoded.length) {
                val c = encoded[i]
                when {
                    c == '+' -> {
                        out[outIdx++] = ' '.code.toByte()
                        i++
                    }
                    c == '%' && i + 2 < encoded.length -> {
                        val hi = hexVal(encoded[i + 1])
                        val lo = hexVal(encoded[i + 2])
                        if (hi >= 0 && lo >= 0) {
                            out[outIdx++] = ((hi shl 4) or lo).toByte()
                            i += 3
                        } else {
                            out[outIdx++] = '%'.code.toByte()
                            i++
                        }
                    }
                    else -> {
                        val utf8 = c.toString().encodeToByteArray()
                        utf8.copyInto(out, outIdx)
                        outIdx += utf8.size
                        i++
                    }
                }
            }
            out.decodeToString(0, outIdx)
        } catch (_: Exception) {
            encoded
        }
    }

    private fun hexVal(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'A'..'F' -> c - 'A' + 10
        in 'a'..'f' -> c - 'a' + 10
        else -> -1
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun base64UrlEncode(text: String): String {
        return base64UrlNoPad.encode(text.encodeToByteArray())
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun base64UrlDecode(encoded: String): String? {
        return try {
            base64UrlNoPad.decode(encoded).decodeToString()
        } catch (_: Exception) {
            null
        }
    }
}
