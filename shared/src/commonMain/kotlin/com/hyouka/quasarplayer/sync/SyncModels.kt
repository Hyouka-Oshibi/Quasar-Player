package com.hyouka.quasarplayer.sync

import com.hyouka.quasarplayer.data.Playlist
import com.hyouka.quasarplayer.data.Track
import kotlinx.serialization.Serializable

@Serializable
enum class SyncCommandAction {
    SHUFFLE,
    PREVIOUS,
    PLAY_PAUSE,
    NEXT,
    REPEAT,
    PAUSE
}

@Serializable
data class SyncPlaybackSnapshot(
    val isPlaying: Boolean = false,
    val trackTitle: String? = null,
    val trackArtist: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: Int = 0, // 0 = OFF, 1 = ONE, 2 = ALL
    val activePlaylistName: String? = null
)

@Serializable
data class SyncSleepState(
    val enabled: Boolean = false,
    val endTimestampMs: Long = 0L,
    val revision: Long = 0L,
    val updatedAtMs: Long = 0L,
    val updatedByDeviceId: String = "",
    val sourceJoinedAtMs: Long = 0L
)

@Serializable
data class SyncIdentity(
    val deviceId: String,
    val deviceName: String,
    val platform: String, // "WINDOWS", "MACOS", "LINUX", "ANDROID", "IOS"
    val groupId: String? = null,
    val groupName: String? = null,
    val groupJoinedAtMs: Long = 0L
)

@Serializable
data class SyncPeer(
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val host: String,
    val port: Int,
    val groupId: String? = null,
    val groupName: String? = null,
    val groupJoinedAtMs: Long = 0L,
    val playback: SyncPlaybackSnapshot = SyncPlaybackSnapshot(),
    val sleep: SyncSleepState = SyncSleepState(),
    val lastSeenMs: Long = 0L
)

@Serializable
data class SyncGroupInvite(
    val groupId: String,
    val groupName: String,
    val fromDeviceId: String,
    val fromDeviceName: String,
    val fromHost: String,
    val fromPort: Int,
    val receivedAtMs: Long = 0L
)

@Serializable
data class SyncRemoteTrack(
    val id: String,
    val title: String,
    val artist: String?,
    val durationMs: Long,
    val shareCode: String,
    val isDownloadable: Boolean
)

@Serializable
data class SyncRemotePlaylist(
    val name: String,
    val author: String?,
    val note: String?,
    val trackCount: Int,
    val totalDurationMs: Long,
    val shareCode: String
)

@Serializable
data class SyncRemoteLibrary(
    val deviceId: String,
    val deviceName: String,
    val tracks: List<SyncRemoteTrack>,
    val playlists: List<SyncRemotePlaylist>
)

interface SyncHostBridge {
    fun getPlaybackSnapshot(): SyncPlaybackSnapshot
    fun executeCommand(action: SyncCommandAction)
    fun getLocalTracks(): List<Track>
    fun getLocalPlaylists(): List<Playlist>
    fun readTrackPurl(track: Track): String?
    fun onIdentityChanged(identity: SyncIdentity)
    fun getSleepEnabled(): Boolean = false
    fun getSleepEndTimestampMs(): Long = 0L
    fun applySyncedSleepState(enabled: Boolean, endTimestampMs: Long) {}
}
