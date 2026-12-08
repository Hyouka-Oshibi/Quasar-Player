package com.hyouka.quasarplayer.data

import com.hyouka.quasarplayer.source.SourceType
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Base64

sealed class SharedTrackItem {
    data class YouTube(val videoId: String) : SharedTrackItem()
    data class SoundCloudId(val trackId: String) : SharedTrackItem()
    data class DirectUrl(val url: String) : SharedTrackItem()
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

        // Extract the contiguous share token so extra surrounding chat text is ignored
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

            // Unlisted SoundCloud tracks with secret tokens (/s-xxxxx) must preserve full URL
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
        // 1. Stored fields on Track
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

        // 2. Check filename pattern "$title [$id].ext"
        val fromFilename = extractSourceFromFilename(extractFilename(track.uri))
        if (fromFilename.sourceType != null && fromFilename.sourceId != null) {
            // If it's a SoundCloud numeric ID and we don't have a URL, still prefer returning it directly;
            // only read purl when filename didn't identify it.
            return fromFilename
        }

        // 3. Fallback: read embedded purl/comment URL from Opus header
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

        // First pass: fast index using stored fields and filenames (no file I/O)
        val unindexedTracks = mutableListOf<Track>()
        for (track in libraryTracks) {
            val fast = extractTrackSource(track) { null }
            var indexed = false
            if (fast.sourceType == SourceType.YOUTUBE && !fast.sourceId.isNullOrBlank()) {
                byYtId.putIfAbsent(fast.sourceId, track)
                indexed = true
            } else if (fast.sourceType == SourceType.SOUNDCLOUD && !fast.sourceId.isNullOrBlank()) {
                byScId.putIfAbsent(fast.sourceId, track)
                indexed = true
            }
            if (!fast.sourceUrl.isNullOrBlank()) {
                byNormalizedUrl.putIfAbsent(normalizeUrl(fast.sourceUrl), track)
                indexed = true
            }
            if (!indexed) {
                unindexedTracks.add(track)
            }
        }

        // Only read Opus purl tags for unindexed tracks if the shared playlist has DirectUrl/YT/SC entries
        val needsUrlScan = shared.items.any {
            it is SharedTrackItem.DirectUrl || it is SharedTrackItem.SoundCloudId || it is SharedTrackItem.YouTube
        }
        if (needsUrlScan && unindexedTracks.isNotEmpty()) {
            for (track in unindexedTracks) {
                val purl = try { readPurl(track)?.trim()?.ifEmpty { null } } catch (_: Exception) { null } ?: continue
                val ytId = extractYouTubeIdFromUrl(purl)
                if (ytId != null) {
                    byYtId.putIfAbsent(ytId, track)
                }
                byNormalizedUrl.putIfAbsent(normalizeUrl(purl), track)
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
     * Reads the `purl` (or URL `comment`) tag from an Ogg Opus file's OpusTags Vorbis comment header.
     * Parses Ogg pages properly so embedded artwork packets won't break parsing.
     */
    fun extractPurlFromOpusStream(input: InputStream): String? {
        val opusTagsBytes = readOpusTagsPacket(input) ?: return null
        if (opusTagsBytes.size < 16) return null
        val magic = String(opusTagsBytes, 0, 8, StandardCharsets.US_ASCII)
        if (magic != "OpusTags") return null

        val buf = ByteBuffer.wrap(opusTagsBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.position(8)

        if (buf.remaining() < 4) return null
        val vendorLen = buf.int
        if (vendorLen < 0 || vendorLen > buf.remaining()) return null
        buf.position(buf.position() + vendorLen)

        if (buf.remaining() < 4) return null
        val commentCount = buf.int
        if (commentCount <= 0 || commentCount > 256) return null

        var fallbackCommentUrl: String? = null
        for (i in 0 until commentCount) {
            if (buf.remaining() < 4) break
            val len = buf.int
            if (len < 0) break
            // Skip giant tags like METADATA_BLOCK_PICTURE if truncated
            if (len > buf.remaining()) {
                // Can't read further comments reliably
                break
            }
            val startPos = buf.position()
            if (len <= 2048) {
                val commentStr = String(opusTagsBytes, startPos, len, StandardCharsets.UTF_8)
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
            buf.position(startPos + len)
        }
        return fallbackCommentUrl
    }

    private fun readOpusTagsPacket(input: InputStream, maxBytes: Int = 65536): ByteArray? {
        val raw = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (total < maxBytes) {
            val read = input.read(buf, 0, minOf(buf.size, maxBytes - total))
            if (read <= 0) break
            raw.write(buf, 0, read)
            total += read
        }
        val data = raw.toByteArray()
        if (data.size < 27) return null

        val packetOut = ByteArrayOutputStream()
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
                    String(data, payloadStart, 8, StandardCharsets.US_ASCII) == "OpusTags"
                ) {
                    capturingTags = true
                    packetOut.write(data, payloadStart, payloadEnd - payloadStart)
                    // If the last segment < 255, the OpusTags packet ended on this page
                    if (numSegments > 0 && (data[pos + 27 + numSegments - 1].toInt() and 0xFF) < 255) {
                        break
                    }
                }
            } else {
                // Continuation of OpusTags packet across pages
                if ((headerType and 0x01) != 0) {
                    packetOut.write(data, payloadStart, payloadEnd - payloadStart)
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

        return if (capturingTags) packetOut.toByteArray() else null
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
            val durationMatches = item.durationSec <= 0L || trackDurSec <= 0L || kotlin.math.abs(trackDurSec - item.durationSec) <= 3L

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
        val decoded = try {
            URLDecoder.decode(uriOrPath, StandardCharsets.UTF_8.name())
        } catch (_: Exception) {
            uriOrPath
        }
        val afterColon = decoded.substringAfterLast(':')
        return File(afterColon).name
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

    private fun percentEncode(raw: String): String {
        return URLEncoder.encode(raw, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
    }

    private fun percentDecode(encoded: String): String {
        return try {
            URLDecoder.decode(encoded, StandardCharsets.UTF_8.name()).trim()
        } catch (_: Exception) {
            encoded.trim()
        }
    }

    private fun base64UrlEncode(text: String): String {
        return Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(text.toByteArray(StandardCharsets.UTF_8))
    }

    private fun base64UrlDecode(encoded: String): String? {
        return try {
            String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }
}
