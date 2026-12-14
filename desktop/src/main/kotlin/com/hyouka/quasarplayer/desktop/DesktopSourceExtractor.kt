package com.hyouka.quasarplayer.desktop

import com.hyouka.quasarplayer.source.MetadataCleaner
import com.hyouka.quasarplayer.source.SearchResult
import com.hyouka.quasarplayer.source.SourceType
import com.hyouka.quasarplayer.source.StreamInfo
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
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

    suspend fun resolveYouTubeTrackById(videoId: String): SearchResult = withContext(Dispatchers.IO) {
        val canonicalUrl = "https://www.youtube.com/watch?v=$videoId"
        var title = "Media Track"
        var author = "Unknown Artist"
        try {
            val req = Request.Builder()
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
            id = videoId,
            title = MetadataCleaner.cleanTitle(title),
            uploader = MetadataCleaner.cleanChannelName(author),
            durationMs = 0L,
            thumbnailUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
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
        val ytDlp = toolManager.findYtDlp() ?: return null
        return try {
            val proc = ProcessBuilder(
                ytDlp.absolutePath,
                "--no-playlist",
                "--skip-download",
                "--no-warnings",
                "--force-ipv4",
                "--socket-timeout", "15",
                "--dump-single-json",
                url
            ).redirectErrorStream(false).start()

            val errThread = Thread {
                runCatching { proc.errorStream.bufferedReader().use { it.readText() } }
            }.apply { isDaemon = true; start() }

            val stdout = proc.inputStream.bufferedReader().use { it.readText() }
            errThread.join(1500L)
            val finished = proc.waitFor(25, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return null
            }
            if (proc.exitValue() != 0 || stdout.isBlank()) return null

            val map = moshi.adapter(Map::class.java).fromJson(stdout) as? Map<*, *> ?: return null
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
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext emptyList()

        val key = "SEARCH:$trimmed"
        cache[key]?.let { return@withContext it }

        val ytDlp = toolManager.findYtDlp()
            ?: throw IllegalStateException("yt-dlp is not installed. Install it in Settings -> Optional Online Downloader.")

        val results = mutableListOf<SearchResult>()
        val proc = ProcessBuilder(
            ytDlp.absolutePath,
            "--flat-playlist",
            "--skip-download",
            "--no-warnings",
            "--force-ipv4",
            "--socket-timeout", "15",
            "--dump-json",
            "ytsearch15:$trimmed"
        ).redirectErrorStream(false).start()

        var stderr = ""
        val errThread = Thread {
            stderr = runCatching { proc.errorStream.bufferedReader().use { it.readText() } }.getOrDefault("")
        }.apply { isDaemon = true; start() }

        val stdout = proc.inputStream.bufferedReader().use { it.readText() }
        errThread.join(1500L)
        val finished = proc.waitFor(30, TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
            throw IllegalStateException("Search timed out")
        }
        if (proc.exitValue() != 0 && stdout.isBlank()) {
            throw IllegalStateException(stderr.lines().lastOrNull { it.isNotBlank() } ?: "yt-dlp search failed")
        }

        for (line in stdout.lines()) {
            val trimmedLine = line.trim()
            if (!trimmedLine.startsWith("{")) continue
            try {
                val map = moshi.adapter(Map::class.java).fromJson(trimmedLine) as? Map<*, *> ?: continue
                val parsed = parseSearchResultMap(map, SourceType.YOUTUBE, fallbackUrl = trimmed) ?: continue
                results.add(parsed)
            } catch (_: Exception) {}
        }

        if (results.isNotEmpty()) {
            cache[key] = results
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

        val durationSec = (map["duration"] as? Number)?.toDouble() ?: 0.0
        val durationMs = (durationSec * 1000.0).toLong().coerceAtLeast(0L)

        val thumbnails = map["thumbnails"] as? List<*>
        val thumbUrl = (thumbnails?.filterIsInstance<Map<*, *>>()?.lastOrNull {
            val u = it["url"]?.toString() ?: ""
            !u.contains(".webp") && !u.contains(".avif")
        } ?: thumbnails?.lastOrNull() as? Map<*, *>)?.get("url")?.toString()
            ?: map["thumbnail"]?.toString()
            ?: if (source == SourceType.YOUTUBE && id.length == 11) "https://i.ytimg.com/vi/$id/hqdefault.jpg" else null

        val webpage = map["webpage_url"]?.toString()
            ?: map["url"]?.toString()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: if (source == SourceType.YOUTUBE && id.length == 11) "https://www.youtube.com/watch?v=$id" else fallbackUrl

        val actualSource = if (webpage.contains("soundcloud.com", ignoreCase = true)) SourceType.SOUNDCLOUD else source

        return SearchResult(
            id = id,
            title = MetadataCleaner.cleanTitle(rawTitle),
            uploader = MetadataCleaner.cleanChannelName(rawChannel),
            durationMs = durationMs,
            thumbnailUrl = thumbUrl,
            source = actualSource,
            webpageUrl = webpage
        )
    }

    suspend fun getStreamInfo(webpageUrl: String): Result<StreamInfo> = withContext(Dispatchers.IO) {
        val ytDlp = toolManager.findYtDlp()
            ?: return@withContext Result.failure(IllegalStateException("yt-dlp is not installed. Install it in Settings -> Optional Online Downloader."))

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
        val candidates = try {
            search(query, SourceType.YOUTUBE)
        } catch (_: Exception) {
            emptyList()
        }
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

        val ytDlp = toolManager.findYtDlp()
            ?: return@withContext Result.failure(IllegalStateException("yt-dlp is not installed. Install it in Settings -> Optional Online Downloader."))

        try {
            val proc = ProcessBuilder(
                ytDlp.absolutePath,
                "--flat-playlist",
                "--skip-download",
                "--no-warnings",
                "--force-ipv4",
                "-J",
                link.url
            ).redirectErrorStream(false).start()

            var stderr = ""
            val errThread = Thread {
                stderr = runCatching { proc.errorStream.bufferedReader().use { it.readText() } }.getOrDefault("")
            }.apply { isDaemon = true; start() }

            val stdout = proc.inputStream.bufferedReader().use { it.readText() }
            errThread.join(2000L)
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
