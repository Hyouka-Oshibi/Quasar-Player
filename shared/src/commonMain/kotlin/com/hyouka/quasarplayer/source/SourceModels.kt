package com.hyouka.quasarplayer.source

enum class SourceType {
    YOUTUBE, SOUNDCLOUD
}

data class SearchResult(
    val id: String,
    val title: String,
    val uploader: String?,
    val durationMs: Long,
    val thumbnailUrl: String?,
    val source: SourceType,
    val webpageUrl: String
)

data class StreamInfo(
    val id: String,
    val audioStreamUrl: String,
    val title: String,
    val uploader: String?,
    val durationMs: Long,
    val thumbnailUrl: String?,
    val webpageUrl: String
)

object MetadataCleaner {
    fun cleanChannelName(rawChannel: String?): String {
        if (rawChannel.isNullOrBlank()) return "Unknown Artist"
        return rawChannel
            .replace(Regex("(?i)\\s*-\\s*Topic$"), "")
            .replace(Regex("(?i)VEVO$"), "")
            .trim()
            .ifBlank { "Unknown Artist" }
    }

    fun cleanTitle(rawTitle: String): String {
        val title = rawTitle
            .replace(Regex("(?i)[\\[\\(]\\s*(official\\s+(music\\s+)?video|official\\s+audio|lyric\\s+video|audio|video|hd|4k|mv|full\\s+song)\\s*[\\]\\)]"), "")
            .replace(Regex("(?i)\\|\\s*official\\s+(music\\s+)?video.*"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (title.isBlank()) rawTitle else title
    }
}
