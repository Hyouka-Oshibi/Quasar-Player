package com.hyouka.quasarplayer.data

import com.hyouka.quasarplayer.source.SearchResult
import com.hyouka.quasarplayer.sync.createSyncHttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.math.abs

enum class ExternalPlaylistPlatform {
    YOUTUBE,
    SOUNDCLOUD,
    SPOTIFY
}

data class ExternalPlaylistLink(
    val platform: ExternalPlaylistPlatform,
    val url: String,
    val spotifyType: String? = null, // "playlist" or "album"
    val spotifyId: String? = null
)

/**
 * Shared KMP parser for external playlist imports:
 * - YouTube / YouTube Music playlist URLs
 * - SoundCloud playlist / set URLs
 * - Spotify public playlist & album embed URLs (zero API key, up to 100 tracks)
 * - Exportify / generic CSV playlist files (unlimited tracks, supports 1,000+ & private Spotify playlists)
 * - Smart YouTube track matcher for title/artist/duration queries
 */
object ExternalPlaylistParser {
    private val json = Json { ignoreUnknownKeys = true }

    private val urlExtractRegex = Regex("""https?://[^\s<>"'\)\]]+""", RegexOption.IGNORE_CASE)
    private val ytListParamRegex = Regex("""[?&]list=([A-Za-z0-9_-]+)""")
    private val spotifyUrlRegex = Regex(
        """https?://open\.spotify\.com/(?:intl-[a-zA-Z0-9-]+/)?(playlist|album)/([A-Za-z0-9]+)""",
        RegexOption.IGNORE_CASE
    )
    private val soundCloudSetRegex = Regex(
        """https?://(?:(?:www|m)\.)?soundcloud\.com/[^/?#\s]+/sets/[^/?#\s]+(?:/s-[A-Za-z0-9]+)?""",
        RegexOption.IGNORE_CASE
    )
    private val nextDataRegex = Regex(
        """<script\s+id="__NEXT_DATA__"\s+type="application/json"[^>]*>(.*?)</script>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )

    private val unwantedTerms = listOf(
        "1 hour", "1hr", "10 hours", "loop", "slowed", "reverb", "sped up", "speed up",
        "nightcore", "8d", "karaoke", "instrumental", "cover", "live", "remix", "reaction",
        "tutorial", "piano", "guitar", "bass boosted", "mashup", "parody", "lyrics"
    )

    /**
     * Detects a YouTube playlist, SoundCloud set, or Spotify playlist/album URL inside raw user input.
     * Single-track YouTube/SoundCloud URLs return `null` so existing direct-URL handling stays unchanged.
     */
    fun detectPlaylistUrl(rawInput: String?): ExternalPlaylistLink? {
        if (rawInput.isNullOrBlank()) return null
        val match = urlExtractRegex.find(rawInput.trim()) ?: return null
        val url = match.value.trimEnd('.', ',', ';', '!', '?')

        // 1. Spotify playlist or album
        val spMatch = spotifyUrlRegex.find(url)
        if (spMatch != null) {
            val type = spMatch.groupValues[1].lowercase()
            val id = spMatch.groupValues[2]
            return ExternalPlaylistLink(
                platform = ExternalPlaylistPlatform.SPOTIFY,
                url = "https://open.spotify.com/$type/$id",
                spotifyType = type,
                spotifyId = id
            )
        }

        // 2. YouTube / YouTube Music playlist (skip auto-generated radio mixes like RD...)
        val lower = url.lowercase()
        if (lower.contains("youtube.com/") || lower.contains("youtu.be/")) {
            val listId = ytListParamRegex.find(url)?.groupValues?.getOrNull(1)
            if (!listId.isNullOrBlank()) {
                val isPlaylistPage = lower.contains("/playlist?")
                val isAutoRadio = listId.startsWith("RD", ignoreCase = true)
                if (isPlaylistPage || (!isAutoRadio && listId.length >= 10)) {
                    return ExternalPlaylistLink(
                        platform = ExternalPlaylistPlatform.YOUTUBE,
                        url = "https://www.youtube.com/playlist?list=$listId"
                    )
                }
            }
        }

        // 3. SoundCloud playlist / set
        val scMatch = soundCloudSetRegex.find(url)
        if (scMatch != null) {
            return ExternalPlaylistLink(
                platform = ExternalPlaylistPlatform.SOUNDCLOUD,
                url = scMatch.value.replace("m.soundcloud.com", "soundcloud.com", ignoreCase = true)
            )
        }

        return null
    }

    /**
     * Fetches a public Spotify playlist or album from Spotify's embed endpoint (zero API keys required).
     * Spotify caps embed payloads at 100 tracks; if 100 tracks are returned, a helpful note is attached.
     */
    suspend fun fetchSpotifyEmbedPlaylist(type: String, id: String): Result<SharedPlaylist> {
        val embedUrl = "https://open.spotify.com/embed/$type/$id"
        val client = createSyncHttpClient()
        return try {
            val response = client.get(embedUrl) {
                header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
                )
            }
            if (!response.status.isSuccess()) {
                return Result.failure(IllegalStateException("Spotify returned HTTP ${response.status.value}"))
            }
            val html = response.bodyAsText()
            val parsed = parseSpotifyEmbedHtml(html)
                ?: return Result.failure(IllegalStateException("Could not read Spotify playlist (it may be private or empty)"))
            Result.success(parsed)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            try { client.close() } catch (_: Exception) {}
        }
    }

    /**
     * Parses Spotify's `__NEXT_DATA__` JSON embedded inside `open.spotify.com/embed/{playlist|album}/{id}`.
     */
    fun parseSpotifyEmbedHtml(html: String): SharedPlaylist? {
        val jsonText = nextDataRegex.find(html)?.groupValues?.getOrNull(1)?.trim() ?: return null
        val root = try {
            json.parseToJsonElement(jsonText).jsonObject
        } catch (_: Exception) {
            return null
        }

        val entity: JsonObject = root["props"]
            ?.jsonObject?.get("pageProps")
            ?.jsonObject?.get("state")
            ?.jsonObject?.get("data")
            ?.jsonObject?.get("entity")
            ?.jsonObject
            ?: return null

        val name = (entity["name"]?.jsonPrimitive?.contentOrNull
            ?: entity["title"]?.jsonPrimitive?.contentOrNull)
            ?.normalizeSpaces()
            ?.takeIf { it.isNotBlank() }
            ?: "Spotify Playlist"

        val author = entity["subtitle"]?.jsonPrimitive?.contentOrNull
            ?.normalizeSpaces()
            ?.takeIf { it.isNotBlank() }

        val rawTracks = entity["trackList"]?.jsonArray ?: return null
        val items = mutableListOf<SharedTrackItem>()
        var totalDurationSec = 0L

        for (el in rawTracks) {
            val obj = el as? JsonObject ?: continue
            val title = obj["title"]?.jsonPrimitive?.contentOrNull?.normalizeSpaces()?.takeIf { it.isNotBlank() }
                ?: continue
            val artist = obj["subtitle"]?.jsonPrimitive?.contentOrNull?.normalizeSpaces()?.takeIf { it.isNotBlank() }
            val durationMs = obj["duration"]?.jsonPrimitive?.longOrNull ?: 0L
            val durationSec = (durationMs / 1000L).coerceAtLeast(0L)
            totalDurationSec += durationSec
            items.add(SharedTrackItem.SearchQuery(title = title, artist = artist, durationSec = durationSec))
        }

        if (items.isEmpty()) return null

        val limitNote = if (items.size >= 100) {
            "First 100 tracks loaded (Spotify embed limit). For 100+ or private playlists, use Import from CSV."
        } else {
            null
        }

        return SharedPlaylist(
            name = name,
            items = items,
            author = author,
            note = limitNote,
            totalDurationSec = totalDurationSec.takeIf { it > 0L }
        )
    }

    /**
     * Parses any standard playlist CSV (Exportify, TuneMyMusic, Soundiiz, YouTube Takeout, or custom
     * `Title,Artist[,Duration]` / `URL` CSVs, comma- or semicolon-delimited) into a [SharedPlaylist].
     * Supports 1,000+ track playlists and private playlists with zero API limits.
     */
    fun parseCsvPlaylist(csvContent: String, fallbackName: String = "Imported Playlist"): SharedPlaylist? {
        val cleaned = csvContent.removePrefix("\uFEFF")
        val firstLine = cleaned.lineSequence().firstOrNull { it.isNotBlank() } ?: return null
        val delimiter = if (firstLine.count { it == ';' } > firstLine.count { it == ',' }) ';' else ','
        val rows = parseRfc4180Csv(cleaned, delimiter)
        if (rows.size < 2) return null

        val headers = rows.first().map { it.trim().lowercase() }
        val titleCol = headers.indexOfFirst {
            it == "track name" || it == "title" || it == "song" || it == "song name" ||
                it == "name" || it == "track" || it == "track title"
        }
        val artistCol = headers.indexOfFirst {
            it == "artist name(s)" || it == "artist name" || it == "artist(s)" ||
                it == "artists" || it == "artist" || it == "uploader" ||
                it == "channel" || it == "author" || it == "performer"
        }
        val durationMsCol = headers.indexOfFirst {
            it == "duration (ms)" || it == "duration_ms" || it == "track duration (ms)" ||
                it == "durationms" || it == "length (ms)"
        }
        val durationSecCol = headers.indexOfFirst {
            it == "duration (s)" || it == "duration_sec" || it == "duration" ||
                it == "length" || it == "time"
        }
        val urlCol = headers.indexOfFirst {
            it == "url" || it == "webpage_url" || it == "youtube url" ||
                it == "soundcloud url" || it == "link"
        }
        val videoIdCol = headers.indexOfFirst {
            it == "video id" || it == "video_id" || it == "youtube id"
        }

        if (titleCol < 0 && urlCol < 0 && videoIdCol < 0) return null

        val items = mutableListOf<SharedTrackItem>()
        var totalDurationSec = 0L

        for (i in 1 until rows.size) {
            val row = rows[i]
            if (row.all { it.isBlank() }) continue

            val rawVid = if (videoIdCol in row.indices) row[videoIdCol].trim() else ""
            if (rawVid.length == 11 && rawVid.all { it.isLetterOrDigit() || it == '_' || it == '-' }) {
                items.add(SharedTrackItem.YouTube(rawVid))
                continue
            }

            val rawUrl = if (urlCol in row.indices) row[urlCol].trim() else ""
            val ytId = if (rawUrl.isNotEmpty()) PlaylistShareCodec.extractYouTubeIdFromUrl(rawUrl) else null
            if (ytId != null) {
                items.add(SharedTrackItem.YouTube(ytId))
                continue
            }
            if (rawUrl.contains("soundcloud.com/", ignoreCase = true)) {
                items.add(SharedTrackItem.DirectUrl(rawUrl))
                continue
            }

            val title = if (titleCol in row.indices) row[titleCol].normalizeSpaces() else ""
            if (title.isBlank()) continue
            val rawArtist = if (artistCol in row.indices) row[artistCol].normalizeSpaces() else ""
            // Exportify separates multiple artists with ";"
            val artist = rawArtist.replace(";", ", ").replace(Regex("\\s+,\\s+"), ", ").trim().ifBlank { null }

            val durSec = when {
                durationMsCol in row.indices -> {
                    ((row[durationMsCol].trim().toLongOrNull() ?: 0L) / 1000L).coerceAtLeast(0L)
                }
                durationSecCol in row.indices -> parseFlexibleDurationSec(row[durationSecCol])
                else -> 0L
            }
            totalDurationSec += durSec
            items.add(SharedTrackItem.SearchQuery(title = title, artist = artist, durationSec = durSec))
        }

        if (items.isEmpty()) return null

        val cleanName = fallbackName
            .substringBeforeLast('.')
            .replace('_', ' ')
            .normalizeSpaces()
            .ifBlank { "Imported Playlist" }

        return SharedPlaylist(
            name = cleanName,
            items = items,
            author = null,
            note = null,
            totalDurationSec = totalDurationSec.takeIf { it > 0L }
        )
    }

    fun buildSearchQueryString(title: String, artist: String?): String {
        val cleanTitle = title.normalizeSpaces()
        val primaryArtist = artist?.split(',', ';')?.firstOrNull()?.normalizeSpaces().orEmpty()
        return if (primaryArtist.isNotBlank() && !cleanTitle.contains(primaryArtist, ignoreCase = true)) {
            "$primaryArtist - $cleanTitle audio"
        } else {
            "$cleanTitle audio"
        }
    }

    /**
     * Picks the best YouTube search candidate for a Spotify/CSV track by scoring title/artist overlap,
     * duration proximity, and avoiding unintended covers/loops/sped-up/live uploads.
     */
    fun pickBestYouTubeMatch(
        candidates: List<SearchResult>,
        title: String,
        artist: String?,
        durationSec: Long
    ): SearchResult? {
        if (candidates.isEmpty()) return null
        val targetLower = "$title ${artist.orEmpty()}".lowercase()
        val titleTokens = tokenize(title)
        val artistTokens = tokenize(artist.orEmpty())

        var best: SearchResult = candidates.first()
        var bestScore = Int.MIN_VALUE

        for ((index, cand) in candidates.withIndex()) {
            var score = (12 - index).coerceAtLeast(0)
            val candTitleLower = cand.title.lowercase()
            val candUploaderLower = (cand.uploader ?: "").lowercase()
            val candAllTokens = tokenize("${cand.title} ${cand.uploader.orEmpty()}")

            if (titleTokens.isNotEmpty()) {
                val matchedTitle = titleTokens.count { it in candAllTokens }
                score += (matchedTitle * 40) / titleTokens.size
            }
            if (artistTokens.isNotEmpty()) {
                val matchedArtist = artistTokens.count { it in candAllTokens }
                score += (matchedArtist * 25) / artistTokens.size
            }

            // Reward official Topic / VEVO / Audio channels
            if (candUploaderLower.contains("topic") || candTitleLower.contains("official audio")) {
                score += 14
            }

            // Duration proximity scoring
            if (durationSec > 0L && cand.durationMs > 0L) {
                val diffSec = abs((cand.durationMs / 1000L) - durationSec)
                score += when {
                    diffSec <= 5L -> 35
                    diffSec <= 15L -> 22
                    diffSec <= 30L -> 8
                    diffSec <= 60L -> -10
                    else -> -45
                }
            }

            // Penalize unwanted edits unless explicitly present in the target title/artist
            for (term in unwantedTerms) {
                if (candTitleLower.contains(term) && !targetLower.contains(term)) {
                    score -= 28
                }
            }

            if (score > bestScore) {
                bestScore = score
                best = cand
            }
        }
        return best
    }

    private fun parseFlexibleDurationSec(raw: String): Long {
        val t = raw.trim()
        if (t.isEmpty()) return 0L
        if (t.contains(':')) {
            val parts = t.split(':').mapNotNull { it.trim().toLongOrNull() }
            return when (parts.size) {
                2 -> parts[0] * 60L + parts[1]
                3 -> parts[0] * 3600L + parts[1] * 60L + parts[2]
                else -> 0L
            }
        }
        val num = t.toLongOrNull() ?: return 0L
        // Heuristic: values > 10,000 are almost certainly milliseconds
        return if (num > 10_000L) num / 1000L else num
    }

    private fun parseRfc4180Csv(input: String, delimiter: Char = ','): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        val n = input.length

        while (i < n) {
            val ch = input[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < n && input[i + 1] == '"') {
                        field.append('"')
                        i += 2
                        continue
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> inQuotes = true
                    delimiter -> {
                        currentRow.add(field.toString())
                        field.setLength(0)
                    }
                    '\r' -> {
                        currentRow.add(field.toString())
                        field.setLength(0)
                        rows.add(currentRow)
                        currentRow = mutableListOf()
                        if (i + 1 < n && input[i + 1] == '\n') i++
                    }
                    '\n' -> {
                        currentRow.add(field.toString())
                        field.setLength(0)
                        rows.add(currentRow)
                        currentRow = mutableListOf()
                    }
                    else -> field.append(ch)
                }
            }
            i++
        }
        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(field.toString())
            rows.add(currentRow)
        }
        return rows
    }

    private fun tokenize(text: String): Set<String> =
        text.lowercase()
            .replace(Regex("[^a-z0-9\\p{L}\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 2 }
            .toSet()

    private fun String.normalizeSpaces(): String =
        replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()
}
