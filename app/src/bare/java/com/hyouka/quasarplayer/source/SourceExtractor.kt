package com.hyouka.quasarplayer.source

import android.content.Context

/**
 * Bare edition stub: pure offline player with no yt-dlp or external streaming extraction.
 */
class SourceExtractor(private val context: Context) {

    suspend fun parseDirectUrl(url: String): SearchResult? = null

    suspend fun resolveYouTubeTrackById(videoId: String): SearchResult? = null

    suspend fun resolveSoundCloudTrackById(trackId: String): SearchResult? = null

    suspend fun search(query: String, source: SourceType = SourceType.YOUTUBE): List<SearchResult> = emptyList()

    suspend fun getStreamInfo(result: SearchResult): StreamInfo? = null

    suspend fun resolveSearchQuery(
        title: String,
        artist: String?,
        durationSec: Long = 0L
    ): SearchResult? = null

    suspend fun extractExternalPlaylist(
        link: com.hyouka.quasarplayer.data.ExternalPlaylistLink
    ): Result<com.hyouka.quasarplayer.data.SharedPlaylist> =
        Result.failure(IllegalStateException("Online playlist import requires the Full edition"))
}
