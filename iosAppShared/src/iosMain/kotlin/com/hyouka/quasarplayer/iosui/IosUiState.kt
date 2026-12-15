package com.hyouka.quasarplayer.iosui

import com.hyouka.quasarplayer.data.Playlist
import com.hyouka.quasarplayer.data.SharedPlaylist
import com.hyouka.quasarplayer.data.SharedTrack
import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.source.SearchResult
import com.hyouka.quasarplayer.source.SourceType
import com.hyouka.quasarplayer.sync.SyncCommandAction
import com.hyouka.quasarplayer.sync.SyncGroupInvite
import com.hyouka.quasarplayer.sync.SyncIdentity
import com.hyouka.quasarplayer.sync.SyncPeer
import com.hyouka.quasarplayer.sync.SyncRemoteLibrary
import com.hyouka.quasarplayer.ui.settings.AppTheme
import com.hyouka.quasarplayer.ui.settings.ArtworkAspectMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class IosDownloadItem(
    val id: String,
    val title: String,
    val progress: Float,
    val status: String,
    val isFailed: Boolean = false,
    val fromPlaylistImport: Boolean = false
)

data class IosQueueTrackItem(
    val title: String,
    val status: String,
    val detail: String = ""
)

data class IosQueuedPlaylistItem(
    val id: String,
    val playlistName: String,
    val trackCount: Int,
    val previewTitles: List<String> = emptyList()
)

data class IosCompletedImportSummary(
    val id: String,
    val playlistName: String,
    val summaryMessage: String,
    val failedCount: Int = 0
)

data class IosAppReleaseInfo(
    val tagName: String,
    val releaseName: String,
    val releaseNotes: String,
    val htmlUrl: String
)

data class IosImportBannerState(
    val isImporting: Boolean = false,
    val playlistName: String = "",
    val completedCount: Int = 0,
    val totalCount: Int = 0,
    val currentTitle: String = "",
    val summaryMessage: String? = null,
    val activeQueueTracks: List<IosQueueTrackItem> = emptyList(),
    val queuedPlaylists: List<IosQueuedPlaylistItem> = emptyList(),
    val completedReports: List<IosCompletedImportSummary> = emptyList()
)

data class IosUiSnapshot(
    val isForeground: Boolean = true,
    val downloaderEnabled: Boolean = true,
    val theme: AppTheme = AppTheme.SYSTEM,
    val artworkAspectMode: ArtworkAspectMode = ArtworkAspectMode.ADAPTIVE,
    val ignoreAudioFocus: Boolean = false,
    val musicFolderDisplay: String = "Files → On My iPhone → Quasar Player",
    val sleepModeEnabled: Boolean = false,
    val sleepModeEndTimestamp: Long = 0L,
    val tracks: List<Track> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val isScanning: Boolean = false,
    val currentTrack: Track? = null,
    val previousTrack: Track? = null,
    val nextTrack: Track? = null,
    val isPlaying: Boolean = false,
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: Int = 0,
    val activePlaylistName: String? = null,
    val activeDownloads: List<IosDownloadItem> = emptyList(),
    val importBanner: IosImportBannerState = IosImportBannerState(),
    val ytdlpVersion: String = "Loading...",
    val syncIdentity: SyncIdentity = SyncIdentity("ios", "Quasar iPhone", "IOS"),
    val syncPeers: List<SyncPeer> = emptyList(),
    val syncInvites: List<SyncGroupInvite> = emptyList(),
    val syncLocalIp: String = "127.0.0.1",
    val syncStatusMessage: String? = null
)

/**
 * Reactive store pushed into by the Swift native host (AVPlayer, ytdlp-apple, Library, Sync)
 * and observed directly by Compose Multiplatform Material 3 screens.
 */
class IosUiStateHolder {
    private val _state = MutableStateFlow(IosUiSnapshot())
    val state: StateFlow<IosUiSnapshot> = _state.asStateFlow()

    fun update(snapshot: IosUiSnapshot) {
        _state.value = snapshot
    }
}

/**
 * Native iOS actions implemented in Swift (AVPlayer, Catlyn-Lab/ytdlp-apple, Share Sheet, Clipboard, Sync).
 */
interface IosPlatformActions {
    fun playTracks(tracks: List<Track>, startIndex: Int, playlistName: String?)
    fun togglePlayPause()
    fun skipToNext()
    fun skipToPrevious()
    fun toggleShuffle()
    fun cycleRepeatMode()
    fun seekTo(ms: Long)

    fun rescanLibrary()
    fun createPlaylist(name: String, trackIds: List<String>)
    fun addTrackToPlaylist(track: Track, playlistName: String)
    fun deleteTrack(track: Track)
    fun deletePlaylist(playlistName: String)
    fun updatePlaylistTrackOrder(playlistName: String, trackIds: List<String>)

    fun searchOnline(
        query: String,
        source: SourceType,
        onResult: (List<SearchResult>, String?) -> Unit
    )
    fun downloadResult(result: SearchResult)
    fun cancelDownload(taskId: String)
    fun importSharedPlaylist(shared: SharedPlaylist)
    fun importSingleSharedTrack(shared: SharedTrack)
    fun importExternalPlaylistUrl(url: String, onDone: (SharedPlaylist?, String?) -> Unit)
    fun pickCsvPlaylist(onDone: (SharedPlaylist?, String?) -> Unit)
    fun removeQueuedPlaylist(queueId: String)
    fun cancelImportQueue()
    fun dismissImportSummary()

    fun setTheme(theme: AppTheme)
    fun setArtworkAspectMode(mode: ArtworkAspectMode)
    fun setIgnoreAudioFocus(enabled: Boolean)
    fun pickMusicFolder()
    fun setSleepTimerMinutes(minutes: Int)
    fun clearSleepTimer()

    fun syncScanNow()
    fun syncUpdateDeviceName(name: String)
    fun syncCreateGroup(name: String)
    fun syncLeaveGroup()
    fun syncInvitePeer(peer: SyncPeer)
    fun syncAcceptInvite(invite: SyncGroupInvite)
    fun syncDeclineInvite(invite: SyncGroupInvite)
    fun syncAddManualPeer(address: String)
    fun syncSendCommand(peer: SyncPeer, action: SyncCommandAction)
    fun syncFetchPeerLibrary(peer: SyncPeer, onResult: (SyncRemoteLibrary?, String?) -> Unit)

    fun shareText(text: String)
    fun copyToClipboard(text: String)
    fun updateYtdlp(onDone: (String) -> Unit)
    fun checkAppUpdate(onResult: (IosAppReleaseInfo?, String) -> Unit)
    fun openExternalUrl(url: String)
}
