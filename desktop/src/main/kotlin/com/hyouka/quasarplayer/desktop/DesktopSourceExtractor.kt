package com.hyouka.quasarplayer.desktop

import com.hyouka.quasarplayer.source.MetadataCleaner
import com.hyouka.quasarplayer.source.SearchResult
import com.hyouka.quasarplayer.source.SourceType
import com.hyouka.quasarplayer.source.StreamInfo
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class DesktopSourceExtractor(
    private val toolManager: DesktopToolManager
) {
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val cache = ConcurrentHashMap<String, List<SearchResult>>()
    @Volatile
    private var scClientId: String? = null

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

        if (trimmed.contains("soundcloud.com/")) {
            var title = "SoundCloud Track"
            var author = "SoundCloud"
            var thumb: String? = null
            var duration = 0L
            var resolvedId: String? = null
            var resolvedPermalink = trimmed

            try {
                var finalUrl = trimmed.replace("m.soundcloud.com", "soundcloud.com")
                if (finalUrl.contains("on.soundcloud.com")) {
                    val redirectReq = Request.Builder().url(finalUrl).head().build()
                    client.newCall(redirectReq).execute().use { redirectRes ->
                        finalUrl = redirectRes.request.url.toString().replace("m.soundcloud.com", "soundcloud.com")
                    }
                }
                resolvedPermalink = finalUrl

                val clientId = getSoundCloudClientId()
                if (clientId != null) {
                    val resolveUrl = HttpUrl.Builder()
                        .scheme("https")
                        .host("api-v2.soundcloud.com")
                        .addPathSegment("resolve")
                        .addQueryParameter("url", finalUrl)
                        .addQueryParameter("client_id", clientId)
                        .build()
                    val req = Request.Builder().url(resolveUrl).build()
                    client.newCall(req).execute().use { res ->
                        if (res.isSuccessful) {
                            val body = res.body?.string()
                            if (body != null) {
                                val map = moshi.adapter(Map::class.java).fromJson(body) as? Map<*, *>
                                if (map != null) {
                                    resolvedId = (map["id"] as? Number)?.toLong()?.toString() ?: map["id"]?.toString()
                                    title = map["title"]?.toString() ?: title
                                    val user = map["user"] as? Map<*, *>
                                    author = user?.get("username")?.toString() ?: author
                                    thumb = map["artwork_url"]?.toString()?.replace("-large", "-t500x500") ?: thumb
                                    duration = (map["duration"] as? Number)?.toLong() ?: 0L
                                    resolvedPermalink = map["permalink_url"]?.toString() ?: resolvedPermalink
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {}

            return@withContext SearchResult(
                id = resolvedId ?: trimmed.hashCode().toString(),
                title = MetadataCleaner.cleanTitle(title),
                uploader = MetadataCleaner.cleanChannelName(author),
                durationMs = duration,
                thumbnailUrl = thumb,
                source = SourceType.SOUNDCLOUD,
                webpageUrl = resolvedPermalink
            )
        }

        null
    }

    suspend fun resolveYouTubeTrackById(videoId: String): SearchResult = withContext(Dispatchers.IO) {
        var title = "YouTube Video"
        var author = "YouTube"
        try {
            val req = Request.Builder()
                .url("https://www.youtube.com/oembed?url=https://www.youtube.com/watch?v=$videoId&format=json")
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
            id = videoId,
            title = MetadataCleaner.cleanTitle(title),
            uploader = MetadataCleaner.cleanChannelName(author),
            durationMs = 0L,
            thumbnailUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
            source = SourceType.YOUTUBE,
            webpageUrl = "https://www.youtube.com/watch?v=$videoId"
        )
    }

    suspend fun resolveSoundCloudTrackById(trackId: String): SearchResult? = withContext(Dispatchers.IO) {
        val clientId = getSoundCloudClientId() ?: return@withContext null
        try {
            val url = HttpUrl.Builder()
                .scheme("https")
                .host("api-v2.soundcloud.com")
                .addPathSegment("tracks")
                .addPathSegment(trackId)
                .addQueryParameter("client_id", clientId)
                .build()
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@withContext null
                val body = res.body?.string() ?: return@withContext null
                val map = moshi.adapter(Map::class.java).fromJson(body) as? Map<*, *> ?: return@withContext null
                val permalink = map["permalink_url"]?.toString() ?: return@withContext null
                val title = map["title"]?.toString() ?: "SoundCloud Track"
                val user = map["user"] as? Map<*, *>
                val artist = user?.get("username")?.toString() ?: "Unknown Artist"
                val durationMs = (map["duration"] as? Number)?.toLong() ?: 0L
                val thumb = map["artwork_url"]?.toString()?.replace("-large", "-t500x500")
                SearchResult(
                    id = trackId,
                    title = MetadataCleaner.cleanTitle(title),
                    uploader = MetadataCleaner.cleanChannelName(artist),
                    durationMs = durationMs,
                    thumbnailUrl = thumb,
                    source = SourceType.SOUNDCLOUD,
                    webpageUrl = permalink
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun search(query: String, source: SourceType): List<SearchResult> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext emptyList()

        val key = "${source.name}:$trimmed"
        cache[key]?.let { return@withContext it }

        val results = when (source) {
            SourceType.YOUTUBE -> nativeYouTubeSearch(trimmed)
            SourceType.SOUNDCLOUD -> nativeSoundCloudSearch(trimmed)
        }
        if (results.isNotEmpty()) {
            cache[key] = results
        }
        results
    }

    private fun nativeYouTubeSearch(query: String): List<SearchResult> {
        val requestPayload = mapOf(
            "context" to mapOf(
                "client" to mapOf(
                    "clientName" to "WEB",
                    "clientVersion" to "2.20230810.05.00"
                )
            ),
            "query" to query
        )
        val jsonBody = moshi.adapter(Map::class.java).toJson(requestPayload)
        val request = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/search?prettyPrint=false")
            .post(jsonBody.toRequestBody("application/json".toMediaType()))
            .build()

        val results = mutableListOf<SearchResult>()
        try {
            val jsonResponse = client.newCall(request).execute().use { it.body?.string() } ?: return emptyList()
            val map = moshi.adapter(Map::class.java).fromJson(jsonResponse) as? Map<*, *> ?: return emptyList()

            fun findVideoRenderers(node: Any?) {
                if (results.size >= 20) return
                when (node) {
                    is Map<*, *> -> {
                        if (node.containsKey("shelfRenderer") ||
                            node.containsKey("reelShelfRenderer") ||
                            node.containsKey("richShelfRenderer") ||
                            node.containsKey("horizontalListRenderer") ||
                            node.containsKey("searchPyvRenderer") ||
                            node.containsKey("adSlotRenderer") ||
                            node.containsKey("carouselAdRenderer") ||
                            node.containsKey("promotedSparklesWebRenderer") ||
                            node.containsKey("compactPromotedVideoRenderer")
                        ) return

                        val renderer = node["videoRenderer"] as? Map<*, *>
                        if (renderer != null) {
                            try {
                                val id = renderer["videoId"]?.toString() ?: return
                                val titleRuns = (renderer["title"] as? Map<*, *>)?.get("runs") as? List<*>
                                val title = (titleRuns?.firstOrNull() as? Map<*, *>)?.get("text")?.toString() ?: "Unknown Title"

                                val ownerRuns = (renderer["ownerText"] as? Map<*, *>)?.get("runs") as? List<*>
                                val channel = (ownerRuns?.firstOrNull() as? Map<*, *>)?.get("text")?.toString() ?: "Unknown Channel"

                                val lengthText = (renderer["lengthText"] as? Map<*, *>)?.get("simpleText")?.toString()
                                var durationMs = 0L
                                if (lengthText != null) {
                                    val parts = lengthText.split(":")
                                    if (parts.size == 2) {
                                        durationMs = (parts[0].toLong() * 60 + parts[1].toLong()) * 1000
                                    } else if (parts.size == 3) {
                                        durationMs = (parts[0].toLong() * 3600 + parts[1].toLong() * 60 + parts[2].toLong()) * 1000
                                    }
                                }

                                val thumbnails = (renderer["thumbnail"] as? Map<*, *>)?.get("thumbnails") as? List<*>
                                val thumbUrl = (thumbnails?.lastOrNull() as? Map<*, *>)?.get("url")?.toString()
                                    ?.split("?")?.firstOrNull() ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"

                                results.add(
                                    SearchResult(
                                        id = id,
                                        title = MetadataCleaner.cleanTitle(title),
                                        uploader = MetadataCleaner.cleanChannelName(channel),
                                        durationMs = durationMs,
                                        thumbnailUrl = thumbUrl,
                                        source = SourceType.YOUTUBE,
                                        webpageUrl = "https://www.youtube.com/watch?v=$id"
                                    )
                                )
                            } catch (_: Exception) {}
                        } else {
                            node.values.forEach { findVideoRenderers(it) }
                        }
                    }
                    is List<*> -> node.forEach { findVideoRenderers(it) }
                }
            }
            findVideoRenderers(map)
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return results
    }

    private fun getSoundCloudClientId(): String? {
        scClientId?.let { return it }
        try {
            val html = client.newCall(Request.Builder().url("https://soundcloud.com").build())
                .execute().use { it.body?.string() } ?: return null

            val jsPattern = Regex("""<script crossorigin src="(https://a-v2\.sndcdn\.com/assets/.*?.js)"></script>""")
            for (match in jsPattern.findAll(html)) {
                val jsUrl = match.groupValues[1]
                val jsContent = client.newCall(Request.Builder().url(jsUrl).build())
                    .execute().use { it.body?.string() } ?: continue
                val idMatch = Regex("""client_id:"([^"]+)"""").find(jsContent)
                if (idMatch != null) {
                    scClientId = idMatch.groupValues[1]
                    return scClientId
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return null
    }

    private fun nativeSoundCloudSearch(query: String): List<SearchResult> {
        val clientId = getSoundCloudClientId() ?: return emptyList()
        val url = HttpUrl.Builder()
            .scheme("https")
            .host("api-v2.soundcloud.com")
            .addPathSegment("search")
            .addPathSegment("tracks")
            .addQueryParameter("q", query)
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("limit", "20")
            .build()

        val results = mutableListOf<SearchResult>()
        try {
            val jsonResponse = client.newCall(Request.Builder().url(url).build())
                .execute().use { it.body?.string() } ?: return emptyList()
            val map = moshi.adapter(Map::class.java).fromJson(jsonResponse) as? Map<*, *> ?: return emptyList()
            val collection = map["collection"] as? List<*> ?: return emptyList()
            for (item in collection) {
                val track = item as? Map<*, *> ?: continue
                try {
                    val id = (track["id"] as? Number)?.toLong()?.toString() ?: track["id"]?.toString() ?: continue
                    val title = track["title"]?.toString() ?: "Unknown Title"
                    val user = track["user"] as? Map<*, *>
                    val artist = user?.get("username")?.toString() ?: "Unknown Artist"
                    val durationMs = (track["duration"] as? Number)?.toLong() ?: 0L
                    val artworkUrl = track["artwork_url"]?.toString()?.replace("-large", "-t500x500")
                    val permalink = track["permalink_url"]?.toString() ?: "https://soundcloud.com"

                    results.add(
                        SearchResult(
                            id = id,
                            title = MetadataCleaner.cleanTitle(title),
                            uploader = MetadataCleaner.cleanChannelName(artist),
                            durationMs = durationMs,
                            thumbnailUrl = artworkUrl,
                            source = SourceType.SOUNDCLOUD,
                            webpageUrl = permalink
                        )
                    )
                } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return results
    }

    suspend fun getStreamInfo(webpageUrl: String): Result<StreamInfo> = withContext(Dispatchers.IO) {
        val ytDlp = toolManager.findYtDlp()
            ?: return@withContext Result.failure(IllegalStateException("yt-dlp is not installed. Install it in Settings -> Downloader Tools."))

        try {
            val proc = ProcessBuilder(
                ytDlp.absolutePath,
                "-f", "bestaudio/best",
                "--no-playlist",
                "--no-warnings",
                "--force-ipv4",
                "--socket-timeout", "15",
                "--dump-single-json",
                webpageUrl
            ).redirectErrorStream(false).start()

            // Drain stderr concurrently to prevent pipe-buffer deadlocks before stdout finishes
            var stderr = ""
            val errThread = Thread {
                stderr = runCatching { proc.errorStream.bufferedReader().use { it.readText() } }.getOrDefault("")
            }.apply { isDaemon = true; start() }

            val stdout = proc.inputStream.bufferedReader().use { it.readText() }
            errThread.join(2000L)
            val finished = proc.waitFor(30, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return@withContext Result.failure(IllegalStateException("Stream extraction timed out"))
            }
            if (proc.exitValue() != 0 || stdout.isBlank()) {
                return@withContext Result.failure(IllegalStateException(stderr.lines().lastOrNull() ?: "yt-dlp failed"))
            }

            val map = moshi.adapter(Map::class.java).fromJson(stdout) as? Map<*, *>
                ?: return@withContext Result.failure(IllegalStateException("Invalid yt-dlp JSON"))

            val streamUrl = map["url"]?.toString()?.takeIf { it.isNotBlank() }
                ?: return@withContext Result.failure(IllegalStateException("No audio stream URL found"))
            val id = map["id"]?.toString() ?: webpageUrl.hashCode().toString()
            val title = MetadataCleaner.cleanTitle(map["title"]?.toString() ?: "Unknown Title")
            val uploader = MetadataCleaner.cleanChannelName(map["uploader"]?.toString() ?: map["channel"]?.toString())
            val durationMs = ((map["duration"] as? Number)?.toDouble()?.times(1000.0))?.toLong() ?: 0L
            val thumb = map["thumbnail"]?.toString()

            Result.success(
                StreamInfo(
                    id = id,
                    audioStreamUrl = streamUrl,
                    title = title,
                    uploader = uploader,
                    durationMs = durationMs,
                    thumbnailUrl = thumb,
                    webpageUrl = webpageUrl
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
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
            val id = link.spotifyId ?: return@withContext Result.failure(IllegalArgumentException("Invalid Spotify link"))
            return@withContext com.hyouka.quasarplayer.data.ExternalPlaylistParser.fetchSpotifyEmbedPlaylist(type, id)
        }

        val ytDlp = toolManager.findYtDlp()
            ?: return@withContext Result.failure(IllegalStateException("yt-dlp is not installed. Install it in Settings -> Downloader Tools."))

        try {
            val proc = ProcessBuilder(
                ytDlp.absolutePath,
                "--flat-playlist",
                "--skip-download",
                "--no-warnings",
                "-J",
                link.url
            ).redirectErrorStream(false).start()

            val stdout = proc.inputStream.bufferedReader().use { it.readText() }
            val stderr = proc.errorStream.bufferedReader().use { it.readText() }
            val finished = proc.waitFor(60, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return@withContext Result.failure(IllegalStateException("Playlist extraction timed out"))
            }
            if (proc.exitValue() != 0 || stdout.isBlank()) {
                return@withContext Result.failure(IllegalStateException(stderr.lines().lastOrNull() ?: "yt-dlp failed"))
            }

            val map = moshi.adapter(Map::class.java).fromJson(stdout) as? Map<*, *>
                ?: return@withContext Result.failure(IllegalStateException("Invalid playlist JSON"))

            val name = map["title"]?.toString()?.trim()?.takeIf { it.isNotBlank() }
                ?: if (link.platform == com.hyouka.quasarplayer.data.ExternalPlaylistPlatform.SOUNDCLOUD) "SoundCloud Playlist" else "YouTube Playlist"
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
