package com.hyouka.quasarplayer.data

data class ImportedTrackEntry(
    val slotIndex: Int,
    val trackId: String,
    val title: String,
    val artist: String?,
    val wasAlreadyLocal: Boolean
)

data class FailedImportEntry(
    val slotIndex: Int,
    val item: SharedTrackItem,
    val displayTitle: String,
    val reason: String
)

data class LocalOnlySkippedEntry(
    val slotIndex: Int,
    val title: String,
    val artist: String?
)
