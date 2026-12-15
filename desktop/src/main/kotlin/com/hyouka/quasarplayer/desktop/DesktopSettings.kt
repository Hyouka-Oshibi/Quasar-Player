package com.hyouka.quasarplayer.desktop

import com.hyouka.quasarplayer.sync.QuasarSyncEngine
import com.hyouka.quasarplayer.sync.SyncIdentity
import com.hyouka.quasarplayer.ui.settings.AppTheme
import com.hyouka.quasarplayer.ui.settings.ArtworkAspectMode
import com.hyouka.quasarplayer.ui.settings.AudioBalancingMode
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.UUID

data class DesktopSettingsData(
    val theme: String = AppTheme.SYSTEM.name,
    val artworkAspectMode: String = ArtworkAspectMode.ADAPTIVE.name,
    val musicFolder: String = defaultMusicFolderPath(),
    val lastImportDirectory: String = "",
    val audioBalancingEnabled: Boolean = false,
    val audioBalancingMode: String = AudioBalancingMode.BALANCED.name,
    val volume: Float = 0.85f,
    val shuffleDefault: Boolean = false,
    val repeatMode: Int = 0, // 0 = OFF, 1 = ONE, 2 = ALL
    val sleepModeEnabled: Boolean = false,
    val sleepModeEndTimestamp: Long = 0L,
    val skippedUpdateVersion: String = "",
    val pinnedPlaylistKeys: List<String> = emptyList(),
    val savedLastAuthor: String = "",
    val savedSortMode: String = "DATE_ADDED",
    val savedSortAscending: Boolean = false,
    val windowWidth: Float = 1180f,
    val windowHeight: Float = 760f,
    val windowMaximized: Boolean = false,
    val syncDeviceId: String = "",
    val syncDeviceName: String = "",
    val syncGroupId: String? = null,
    val syncGroupName: String? = null,
    val syncGroupJoinedAtMs: Long = 0L
)

fun quasarDataDir(): File {
    val home = System.getProperty("user.home") ?: "."
    return File(home, ".quasarplayer").apply { mkdirs() }
}

fun defaultMusicFolderPath(): String {
    val home = System.getProperty("user.home") ?: "."
    val dir = File(File(home, "Music"), "QuasarPlayer")
    dir.mkdirs()
    return dir.absolutePath
}

class DesktopSettingsRepository(
    private val settingsFile: File = File(quasarDataDir(), "settings.json")
) {
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val adapter = moshi.adapter(DesktopSettingsData::class.java).indent("  ")

    private val _data = MutableStateFlow(load())
    val data: StateFlow<DesktopSettingsData> = _data.asStateFlow()

    val current: DesktopSettingsData get() = _data.value

    private fun load(): DesktopSettingsData {
        return try {
            if (settingsFile.exists()) {
                adapter.fromJson(settingsFile.readText()) ?: DesktopSettingsData()
            } else {
                DesktopSettingsData()
            }
        } catch (_: Exception) {
            DesktopSettingsData()
        }
    }

    @Synchronized
    fun update(transform: (DesktopSettingsData) -> DesktopSettingsData) {
        val next = transform(_data.value)
        _data.value = next
        try {
            settingsFile.parentFile?.mkdirs()
            settingsFile.writeText(adapter.toJson(next))
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun getTheme(): AppTheme = try {
        AppTheme.valueOf(current.theme)
    } catch (_: Exception) {
        AppTheme.SYSTEM
    }

    fun setTheme(theme: AppTheme) = update { it.copy(theme = theme.name) }

    fun getArtworkAspectMode(): ArtworkAspectMode =
        ArtworkAspectMode.fromString(current.artworkAspectMode)

    fun setArtworkAspectMode(mode: ArtworkAspectMode) =
        update { it.copy(artworkAspectMode = mode.name) }

    fun setMusicFolder(path: String) = update { it.copy(musicFolder = path) }

    fun setLastImportDirectory(path: String) = update { it.copy(lastImportDirectory = path.trim()) }

    fun setAudioBalancingEnabled(enabled: Boolean) = update { it.copy(audioBalancingEnabled = enabled) }

    fun getAudioBalancingMode(): AudioBalancingMode =
        AudioBalancingMode.fromString(current.audioBalancingMode)

    fun setAudioBalancingMode(mode: AudioBalancingMode) =
        update { it.copy(audioBalancingMode = mode.name) }

    fun setVolume(volume: Float) = update { it.copy(volume = volume.coerceIn(0f, 1f)) }

    fun setShuffleDefault(enabled: Boolean) = update { it.copy(shuffleDefault = enabled) }

    fun setRepeatMode(mode: Int) = update { it.copy(repeatMode = mode.coerceIn(0, 2)) }

    fun setSleepMode(enabled: Boolean, endTimestamp: Long = 0L) = update {
        it.copy(sleepModeEnabled = enabled, sleepModeEndTimestamp = if (enabled) endTimestamp else 0L)
    }

    fun setSkippedUpdateVersion(tag: String) = update { it.copy(skippedUpdateVersion = tag) }

    fun setPinnedPlaylistKeys(keys: List<String>) = update { it.copy(pinnedPlaylistKeys = keys) }

    fun setSavedLastAuthor(author: String) = update { it.copy(savedLastAuthor = author.trim()) }

    fun setSort(mode: String, ascending: Boolean) = update {
        it.copy(savedSortMode = mode, savedSortAscending = ascending)
    }

    fun setWindowState(width: Float?, height: Float?, maximized: Boolean) = update { cur ->
        cur.copy(
            windowWidth = width?.coerceAtLeast(430f) ?: cur.windowWidth,
            windowHeight = height?.coerceAtLeast(600f) ?: cur.windowHeight,
            windowMaximized = maximized
        )
    }

    fun getOrCreateSyncIdentity(platform: String): SyncIdentity {
        val cur = current
        val id = cur.syncDeviceId.ifBlank { UUID.randomUUID().toString().replace("-", "").take(16) }
        val name = cur.syncDeviceName.ifBlank { QuasarSyncEngine.detectDefaultDesktopName() }
        if (id != cur.syncDeviceId || name != cur.syncDeviceName) {
            update { it.copy(syncDeviceId = id, syncDeviceName = name) }
        }
        return SyncIdentity(
            deviceId = id,
            deviceName = name,
            platform = platform,
            groupId = cur.syncGroupId,
            groupName = cur.syncGroupName,
            groupJoinedAtMs = cur.syncGroupJoinedAtMs
        )
    }

    fun saveSyncIdentity(identity: SyncIdentity) = update {
        it.copy(
            syncDeviceId = identity.deviceId,
            syncDeviceName = identity.deviceName,
            syncGroupId = identity.groupId,
            syncGroupName = identity.groupName,
            syncGroupJoinedAtMs = identity.groupJoinedAtMs
        )
    }
}
