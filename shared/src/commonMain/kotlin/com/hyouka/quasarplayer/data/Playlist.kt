package com.hyouka.quasarplayer.data

data class Playlist(
    val name: String,
    val created: Long,
    val trackIds: MutableList<String> = mutableListOf(),
    val uri: String? = null,
    val isPinned: Boolean = false,
    val author: String? = null,
    val note: String? = null
)
