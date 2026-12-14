package com.hyouka.quasarplayer.source

import android.content.Context
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

class SourceExtractor(private val context: Context) {

    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val cache = ConcurrentHashMap<String, List<SearchResult>>()

    init {
        try {
            YoutubeDL.getInstance().init(context.applicationContext)
            com.yausername.ffmpeg.FFmpeg.getInstance().init(context.applicationContext)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    suspend fun parseDirectUrl(url: String): SearchResult? = withContext(Dispatchers.IO) {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return@withContext null

        val ytPatterns = listOf(
            Regex("(?:youtube\\.com/watch\\?v=|youtu\\.be/|youtube\\.com/shorts/)([A-Za-z0-9_-]{11})"),
            Regex("youtube\\.com/embed/([A-Za-z0-9_-]{11})")
        )
        for (pattern in ytPatterns) {
            val match = pattern.find(trimmed)
            if (match != null) {
                return@withContext resolveYouTubeTrackById(match.groupValues[1])
            }
        }

        // Delegate any other pasted media URL generically to yt-dlp
        resolveSingleUrlViaYtDlp(trimmed)
    }

    suspend fun resolveYouTubeTrackById(videoId: String): SearchResult? = withContext(Dispatchers.IO) {
        val cleanId = videoId.trim()
        if (cleanId.isEmpty()) return@withContext null
        val canonicalUrl = "https://www.youtube.com/watch?v=$cleanId"
        var title = "Media Track"
        var author = "Unknown Artist"
        try {
            val client = okhttp3.OkHttpClient()
            val req = okhttp3.Request.Builder()
                .url("https://www.youtube.com/oembed?url=$canonicalUrl&format=json")
                .build()
            client.newCall(req).execute().use { res ->
                if (res.isSuccessful) {
                    val body = res.body?.string()
                    if (body != null) {
                        val map = moshi.adapter(Map::class.java).fromJson(body) as? Map<*, *>
                        if (map != null) {
                            title = map["title"]?.toString() ?: title
                            author = map["author_name"]?.toString() ?: author
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        SearchResult(
            id = cleanId,
            title = MetadataCleaner.cleanTitle(title),
            uploader = MetadataCleaner.cleanChannelName(author),
            durationMs = 0L,
            thumbnailUrl = "https://i.ytimg.com/vi/$cleanId/hqdefault.jpg",
            source = SourceType.YOUTUBE,
            webpageUrl = canonicalUrl
        )
    }

    suspend fun resolveSoundCloudTrackById(trackId: String): SearchResult? = withContext(Dispatchers.IO) {
        val cleanId = trackId.trim()
        if (cleanId.isEmpty()) return@withContext null
        resolveSingleUrlViaYtDlp("https://api.soundcloud.com/tracks/$cleanId", fallbackId = cleanId)
    }

    private fun resolveSingleUrlViaYtDlp(url: String, fallbackId: String? = null): SearchResult? {
        return try {
            val request = YoutubeDLRequest(url).apply {
                addOption("--dump-json")
                addOption("--no-playlist")
                addOption("--skip-download")
                addOption("--no-warnings")
                addOption("--force-ipv4")
                addOption("--socket-timeout", "12")
            }
            val response = YoutubeDL.getInstance().execute(request)
            val jsonLine = response.out.lines().firstOrNull { it.trim().startsWith("{") } ?: return null
            val map = moshi.adapter(Map::class.java).fromJson(jsonLine) as? Map<*, *> ?: return null
            val detectedSource = if (url.contains("soundcloud.com", ignoreCase = true)) {
                SourceType.SOUNDCLOUD
            } else {
                SourceType.YOUTUBE
            }
            parseSearchResultMap(map, detectedSource, fallbackUrl = url, fallbackId = fallbackId)
        } catch (_: Exception) {
            null
        }
    }

    suspend fun search(query: String, source: SourceType = SourceType.YOUTUBE): List<SearchResult> = withContext(Dispatchers.IO) {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty()) return@withContext emptyList()

        val isDirectUrl = trimmedQuery.startsWith("http://") || trimmedQuery.startsWith("https://")
        val cacheKey = if (isDirectUrl) "URL_$trimmedQuery" else "SEARCH_$trimmedQuery"
        cache[cacheKey]?.let { return@withContext it }

        if (isDirectUrl) {
            val directResult = parseDirectUrl(trimmedQuery)
            if (directResult != null) {
                val list = listOf(directResult)
                cache[cacheKey] = list
                return@withContext list
            }
        }

        val target = if (isDirectUrl) trimmedQuery else "ytsearch15:$trimmedQuery"
        val request = YoutubeDLRequest(target).apply {
            addOption("--dump-json")
            if (isDirectUrl) {
                addOption("--no-playlist")
            } else {
                addOption("--flat-playlist")
            }
            addOption("--skip-download")
            addOption("--no-warnings")
            addOption("--force-ipv4")
            addOption("--socket-timeout", "12")
        }

        val results = mutableListOf<SearchResult>()
        try {
            val response = YoutubeDL.getInstance().execute(request)
            val jsonLines = response.out.lines().filter { it.trim().startsWith("{") }
            val detectedSource = if (isDirectUrl && trimmedQuery.contains("soundcloud.com", ignoreCase = true)) {
                SourceType.SOUNDCLOUD
            } else {
                SourceType.YOUTUBE
            }

            for (line in jsonLines) {
                try {
                    val map = moshi.adapter(Map::class.java).fromJson(line) as? Map<*, *> ?: continue
                    val item = parseSearchResultMap(map, detectedSource, fallbackUrl = trimmedQuery) ?: continue
                    results.add(item)
                } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        if (results.isNotEmpty()) {
            cache[cacheKey] = results
        }
        results
    }

    private fun parseSearchResultMap(
        map: Map<*, *>,
        source: SourceType,
        fallbackUrl: String,
        fallbackId: String? = null
    ): SearchResult? {
        val isLive = map["is_live"] as? Boolean == true || map["was_live"] as? Boolean == true
        if (isLive) return null

        val id = map["id"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallbackId
            ?: fallbackUrl.hashCode().toString()
        val rawTitle = map["title"]?.toString() ?: "Unknown Title"
        val rawChannel = map["channel"]?.toString()
            ?: map["uploader"]?.toString()
            ?: map["artist"]?.toString()
            ?: map["creator"]?.toString()

        val cleanedTitle = MetadataCleaner.cleanTitle(rawTitle)
        val cleanedArtist = MetadataCleaner.cleanChannelName(rawChannel)

        val durationSec = (map["duration"] as? Number)?.toDouble() ?: 0.0
        val durationMs = (durationSec * 1000).toLong().coerceAtLeast(0L)

        val thumbnails = map["thumbnails"] as? List<*>
        val thumbnailUrl = (thumbnails?.filterIsInstance<Map<*, *>>()?.lastOrNull {
            val u = it["url"]?.toString() ?: ""
            !u.contains(".webp") && !u.contains(".avif")
        } ?: thumbnails?.lastOrNull() as? Map<*, *>)?.get("url")?.toString()
            ?: map["thumbnail"]?.toString()
            ?: if (source == SourceType.YOUTUBE && id.length == 11) "https://i.ytimg.com/vi/$id/hqdefault.jpg" else null

        val url = map["webpage_url"]?.toString()
            ?: map["url"]?.toString()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: if (source == SourceType.YOUTUBE && id.length == 11) "https://www.youtube.com/watch?v=$id" else fallbackUrl

        val actualSource = if (url.contains("soundcloud.com", ignoreCase = true)) SourceType.SOUNDCLOUD else source

        return SearchResult(
            id = id,
            title = cleanedTitle,
            uploader = cleanedArtist,
            durationMs = durationMs,
            thumbnailUrl = thumbnailUrl,
            source = actualSource,
            webpageUrl = url
        )
    }

    suspend fun getStreamInfo(result: SearchResult): StreamInfo? = withContext(Dispatchers.IO) {
        val request = YoutubeDLRequest(result.webpageUrl).apply {
            addOption("-f", "251/bestaudio/best")
            addOption("--no-playlist")
            addOption("--force-ipv4")
            addOption("--dump-json")
            addOption("--no-warnings")
            addOption("--socket-timeout", "15")
            addOption("--retries", "2")
        }

        try {
            val response = YoutubeDL.getInstance().execute(request)
            val jsonLine = response.out.lines().firstOrNull { it.trim().startsWith("{") }
                ?: response.out.lines().firstOrNull { it.isNotBlank() }
                ?: return@withContext null

            val map = moshi.adapter(Map::class.java).fromJson(jsonLine) as? Map<*, *> ?: return@withContext null

            val streamUrl = map["url"]?.toString()
                ?: (map["requested_formats"] as? List<*>)?.firstOrNull()?.let { (it as? Map<*, *>)?.get("url")?.toString() }
                ?: return@withContext null

            val id = map["id"]?.toString()
            val rawTitle = map["title"]?.toString()
            val rawChannel = map["channel"]?.toString()
                ?: map["uploader"]?.toString()
                ?: map["artist"]?.toString()
                ?: map["creator"]?.toString()

            val cleanedTitle = if (!rawTitle.isNullOrBlank()) MetadataCleaner.cleanTitle(rawTitle) else result.title
            val cleanedArtist = if (!rawChannel.isNullOrBlank()) MetadataCleaner.cleanChannelName(rawChannel) else (result.uploader ?: "Unknown Artist")

            val durationSec = (map["duration"] as? Number)?.toDouble() ?: 0.0
            val durationMs = if (durationSec > 0) (durationSec * 1000).toLong() else result.durationMs

            val thumbnails = map["thumbnails"] as? List<*>
            val thumbnailUrl = (thumbnails?.filterIsInstance<Map<*, *>>()?.lastOrNull {
                val u = it["url"]?.toString() ?: ""
                !u.contains(".webp") && !u.contains(".avif")
            } ?: thumbnails?.lastOrNull() as? Map<*, *>)?.get("url")?.toString()
                ?: map["thumbnail"]?.toString()
                ?: if (!id.isNullOrBlank() && id.length == 11) "https://i.ytimg.com/vi/$id/hqdefault.jpg" else result.thumbnailUrl

            StreamInfo(
                id = result.id,
                audioStreamUrl = streamUrl,
                title = cleanedTitle,
                uploader = cleanedArtist,
                durationMs = durationMs,
                thumbnailUrl = thumbnailUrl,
                webpageUrl = result.webpageUrl
            )
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    suspend fun resolveSearchQuery(
        title: String,
        artist: String?,
        durationSec: Long = 0L
    ): SearchResult? = withContext(Dispatchers.IO) {
        val query = com.hyouka.quasarplayer.data.ExternalPlaylistParser.buildSearchQueryString(title, artist)
        val candidates = search(query, SourceType.YOUTUBE)
        com.hyouka.quasarplayer.data.ExternalPlaylistParser.pickBestYouTubeMatch(
            candidates = candidates,
            title = title,
            artist = artist,
            durationSec = durationSec
        )
    }

    suspend fun extractExternalPlaylist(
        link: com.hyouka.quasarplayer.data.ExternalPlaylistLink
    ): Result<com.hyouka.quasarplayer.data.SharedPlaylist> = withContext(Dispatchers.IO) {
        if (link.platform == com.hyouka.quasarplayer.data.ExternalPlaylistPlatform.SPOTIFY) {
            val type = link.spotifyType ?: "playlist"
            val id = link.spotifyId ?: return@withContext Result.failure(IllegalArgumentException("Invalid playlist link"))
            return@withContext com.hyouka.quasarplayer.data.ExternalPlaylistParser.fetchSpotifyEmbedPlaylist(type, id)
        }

        try {
            val request = YoutubeDLRequest(link.url).apply {
                addOption("--flat-playlist")
                addOption("--skip-download")
                addOption("--no-warnings")
                addOption("--force-ipv4")
                addOption("-J")
            }
            val response = YoutubeDL.getInstance().execute(request)
            val jsonText = response.out.trim()
            if (jsonText.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Empty response from yt-dlp"))
            }
            val map = moshi.adapter(Map::class.java).fromJson(jsonText) as? Map<*, *>
                ?: return@withContext Result.failure(IllegalStateException("Invalid playlist JSON"))

            val name = map["title"]?.toString()?.trim()?.takeIf { it.isNotBlank() } ?: "Imported Playlist"
            val author = (map["uploader"] ?: map["channel"])?.toString()?.trim()?.takeIf { it.isNotBlank() }
            val entries = (map["entries"] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()

            val items = mutableListOf<com.hyouka.quasarplayer.data.SharedTrackItem>()
            var totalDurationSec = 0L

            for (entry in entries) {
                val id = entry["id"]?.toString()?.trim().orEmpty()
                val webpage = (entry["webpage_url"] ?: entry["url"])?.toString()?.trim().orEmpty()
                val dur = (entry["duration"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
                totalDurationSec += dur

                if (link.platform == com.hyouka.quasarplayer.data.ExternalPlaylistPlatform.YOUTUBE) {
                    val ytId = id.takeIf { it.length == 11 && !it.contains('/') }
                        ?: com.hyouka.quasarplayer.data.PlaylistShareCodec.extractYouTubeIdFromUrl(webpage)
                    if (!ytId.isNullOrBlank()) {
                        items.add(com.hyouka.quasarplayer.data.SharedTrackItem.YouTube(ytId))
                    }
                } else {
                    val numericScId = id.substringBefore('.').takeIf { it.all(Char::isDigit) && it.length in 5..12 }
                    if (numericScId != null) {
                        items.add(com.hyouka.quasarplayer.data.SharedTrackItem.SoundCloudId(numericScId))
                    } else if (webpage.startsWith("http://") || webpage.startsWith("https://")) {
                        items.add(com.hyouka.quasarplayer.data.SharedTrackItem.DirectUrl(webpage))
                    }
                }
            }

            if (items.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Playlist is empty or private"))
            }

            Result.success(
                com.hyouka.quasarplayer.data.SharedPlaylist(
                    name = name,
                    items = items,
                    author = author,
                    note = null,
                    totalDurationSec = totalDurationSec.takeIf { it > 0L }
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
