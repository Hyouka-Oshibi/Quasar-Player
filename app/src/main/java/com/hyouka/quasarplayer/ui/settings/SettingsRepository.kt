package com.hyouka.quasarplayer.ui.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

enum class AppTheme {
    SYSTEM, LIGHT, DARK
}

enum class AudioBalancingMode(val displayName: String, val gainMb: Int) {
    GENTLE("Gentle", 200),
    BALANCED("Balanced", 350),
    STRONG("Strong", 500);

    companion object {
        fun fromString(value: String?): AudioBalancingMode {
            return try {
                if (value != null) valueOf(value) else BALANCED
            } catch (_: Exception) {
                BALANCED
            }
        }
    }
}

class SettingsRepository(private val context: Context) {

    private object PreferencesKeys {
        val THEME = stringPreferencesKey("app_theme")
        val LOOP_DEFAULT = intPreferencesKey("loop_default")
        val SHUFFLE_DEFAULT = booleanPreferencesKey("shuffle_default")
        val MUSIC_FOLDER = stringPreferencesKey("music_folder")
        val LAST_YTDLP_CHECK = longPreferencesKey("last_ytdlp_check")
        val SLEEP_MODE_ENABLED = booleanPreferencesKey("sleep_mode_enabled")
        val SLEEP_MODE_END_TIMESTAMP = longPreferencesKey("sleep_mode_end_timestamp")
        val AUDIO_BALANCING_ENABLED = booleanPreferencesKey("audio_balancing_enabled")
        val AUDIO_BALANCING_MODE = stringPreferencesKey("audio_balancing_mode")
        val IGNORE_AUDIO_FOCUS = booleanPreferencesKey("ignore_audio_focus")
        val SKIPPED_UPDATE_VERSION = stringPreferencesKey("skipped_update_version")
    }

    val themeFlow: Flow<AppTheme> = context.dataStore.data.map { prefs ->
        when (prefs[PreferencesKeys.THEME]) {
            "LIGHT" -> AppTheme.LIGHT
            "DARK" -> AppTheme.DARK
            else -> AppTheme.SYSTEM
        }
    }

    val loopDefaultFlow: Flow<Int> = context.dataStore.data.map { prefs ->
        prefs[PreferencesKeys.LOOP_DEFAULT] ?: 0
    }

    val shuffleDefaultFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[PreferencesKeys.SHUFFLE_DEFAULT] ?: false
    }

    val musicFolderFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[PreferencesKeys.MUSIC_FOLDER] ?: "Music/QuasarPlayer"
    }

    val lastYtdlpCheckFlow: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[PreferencesKeys.LAST_YTDLP_CHECK] ?: 0L
    }

    val sleepModeEnabledFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[PreferencesKeys.SLEEP_MODE_ENABLED] ?: false
    }

    val sleepModeEndTimestampFlow: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[PreferencesKeys.SLEEP_MODE_END_TIMESTAMP] ?: 0L
    }

    val audioBalancingEnabledFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[PreferencesKeys.AUDIO_BALANCING_ENABLED] ?: true
    }

    val audioBalancingModeFlow: Flow<AudioBalancingMode> = context.dataStore.data.map { prefs ->
        AudioBalancingMode.fromString(prefs[PreferencesKeys.AUDIO_BALANCING_MODE])
    }

    val ignoreAudioFocusFlow: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[PreferencesKeys.IGNORE_AUDIO_FOCUS] ?: false
    }

    val skippedUpdateVersionFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[PreferencesKeys.SKIPPED_UPDATE_VERSION] ?: ""
    }

    suspend fun setTheme(theme: AppTheme) {
        context.dataStore.edit { prefs ->
            prefs[PreferencesKeys.THEME] = theme.name
        }
    }

    suspend fun setLoopDefault(loopMode: Int) {
        context.dataStore.edit { prefs ->
            prefs[PreferencesKeys.LOOP_DEFAULT] = loopMode
        }
    }

    suspend fun setShuffleDefault(shuffle: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[PreferencesKeys.SHUFFLE_DEFAULT] = shuffle
        }
    }

    suspend fun setMusicFolder(pathOrUri: String) {
        context.dataStore.edit { prefs ->
            prefs[PreferencesKeys.MUSIC_FOLDER] = pathOrUri
        }
    }

    suspend fun setLastYtdlpCheck(timestamp: Long) {
        context.dataStore.edit { prefs ->
            prefs[PreferencesKeys.LAST_YTDLP_CHECK] = timestamp
        }
    }

    suspend fun setSleepModeEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[PreferencesKeys.SLEEP_MODE_ENABLED] = enabled
        }
    }

    suspend fun setSleepModeEndTimestamp(timestamp: Long) {
        context.dataStore.edit { prefs ->
            prefs[PreferencesKeys.SLEEP_MODE_END_TIMESTAMP] = timestamp
        }
    }

    suspend fun setAudioBalancingEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[PreferencesKeys.AUDIO_BALANCING_ENABLED] = enabled
        }
    }

    suspend fun setAudioBalancingMode(mode: AudioBalancingMode) {
        context.dataStore.edit { prefs ->
            prefs[PreferencesKeys.AUDIO_BALANCING_MODE] = mode.name
        }
    }

    suspend fun setIgnoreAudioFocus(ignore: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[PreferencesKeys.IGNORE_AUDIO_FOCUS] = ignore
        }
    }

    suspend fun setSkippedUpdateVersion(versionTag: String) {
        context.dataStore.edit { prefs ->
            prefs[PreferencesKeys.SKIPPED_UPDATE_VERSION] = versionTag
        }
    }
}
