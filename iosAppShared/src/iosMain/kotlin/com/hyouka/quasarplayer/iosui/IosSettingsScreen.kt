package com.hyouka.quasarplayer.iosui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.hyouka.quasarplayer.ui.settings.AppTheme
import com.hyouka.quasarplayer.ui.settings.ArtworkAspectMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IosSettingsScreen(
    state: IosUiSnapshot,
    actions: IosPlatformActions
) {
    var sleepHoursInput by remember { mutableStateOf("") }
    var sleepMinutesInput by remember { mutableStateOf("") }
    var currentTimeMs by remember { mutableLongStateOf((NSDate().timeIntervalSince1970 * 1000.0).toLong()) }
    var isUpdatingDownloader by remember { mutableStateOf(false) }
    var downloaderUpdateMsg by remember { mutableStateOf<String?>(null) }
    var isCheckingAppUpdate by remember { mutableStateOf(false) }
    var appUpdateStatusText by remember { mutableStateOf<String?>(null) }
    var availableRelease by remember { mutableStateOf<IosAppReleaseInfo?>(null) }

    LaunchedEffect(state.sleepModeEnabled, state.isForeground) {
        if (state.sleepModeEnabled && state.isForeground) {
            while (isActive) {
                currentTimeMs = (NSDate().timeIntervalSince1970 * 1000.0).toLong()
                delay(1000L)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Settings",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(bottom = 8.dp)
            )

            // 1. Theme & Playing Thumbnail Shape Card (1:1 Android SettingsScreen.kt)
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(text = "Theme", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AppTheme.entries.forEach { theme ->
                            FilterChip(
                                selected = state.theme == theme,
                                onClick = { actions.setTheme(theme) },
                                label = { Text(theme.name.lowercase().replaceFirstChar { it.uppercase() }) }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    Text(text = "Playing Thumbnail Shape", style = MaterialTheme.typography.bodyMedium)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Matches vertical, square, and widescreen artwork on the Playing screen.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ArtworkAspectMode.entries.forEach { mode ->
                            FilterChip(
                                selected = state.artworkAspectMode == mode,
                                onClick = { actions.setArtworkAspectMode(mode) },
                                label = { Text(mode.displayName) }
                            )
                        }
                    }
                }
            }

            // 2. Ignore Audio Focus Card (1:1 Android SettingsScreen.kt)
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = "Ignore Audio Focus", style = MaterialTheme.typography.titleMedium)
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Keep playing music when other apps or videos play sound (e.g. social media feeds)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = state.ignoreAudioFocus,
                            onCheckedChange = { enabled -> actions.setIgnoreAudioFocus(enabled) }
                        )
                    }
                }
            }

            // 3. Music Folder Card (1:1 Android SettingsScreen.kt)
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(text = "Music Folder", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = state.musicFolderDisplay,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { actions.pickMusicFolder() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Change Folder")
                    }
                }
            }

            // 3. Library Index Card (separate from yt-dlp, 1:1 Android SettingsScreen.kt)
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(text = "Library Index", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = { actions.rescanLibrary() },
                        enabled = !state.isScanning,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (state.isScanning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Scanning...")
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Rescan Library")
                        }
                    }
                }
            }

            // 4. Sleep Mode Card (1:1 Android SettingsScreen.kt)
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(text = "Sleep Mode", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))

                    if (state.sleepModeEnabled) {
                        val remainingMs = state.sleepModeEndTimestamp - currentTimeMs
                        val remainingText = if (remainingMs > 0) {
                            val totalMins = remainingMs / 60_000L
                            val h = totalMins / 60L
                            val m = totalMins % 60L
                            "Ends in: ${h}h ${m}m"
                        } else {
                            "Expired (Will pause before next track)"
                        }

                        Text(
                            text = "Sleep mode is ON. $remainingText",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = { actions.clearSleepTimer() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Turn Off Sleep Mode")
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = sleepHoursInput,
                                onValueChange = { sleepHoursInput = it.filter(Char::isDigit).take(2) },
                                label = { Text("Hours") },
                                modifier = Modifier.weight(1f),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = sleepMinutesInput,
                                onValueChange = { sleepMinutesInput = it.filter(Char::isDigit).take(3) },
                                label = { Text("Minutes") },
                                modifier = Modifier.weight(1f),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = {
                                val h = sleepHoursInput.toIntOrNull() ?: 0
                                val m = sleepMinutesInput.toIntOrNull() ?: 0
                                val totalMins = h * 60 + m
                                if (totalMins > 0) {
                                    actions.setSleepTimerMinutes(totalMins)
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Turn On Sleep Mode")
                        }
                    }
                }
            }

            // 5. Downloader Card (yt-dlp updater on Full IPA; optional Full IPA link on Bare IPA)
            if (state.downloaderEnabled) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(text = "yt-dlp Downloader", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Current version: ${state.ytdlpVersion}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        downloaderUpdateMsg?.let { msg ->
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = {
                                isUpdatingDownloader = true
                                downloaderUpdateMsg = null
                                actions.updateYtdlp { msg ->
                                    downloaderUpdateMsg = msg
                                    isUpdatingDownloader = false
                                }
                            },
                            enabled = !isUpdatingDownloader,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (isUpdatingDownloader) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Updating yt-dlp...")
                            } else {
                                Icon(Icons.Default.SystemUpdate, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Update Downloader")
                            }
                        }
                    }
                }
            } else {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(text = "Online Downloader (Optional)", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "You are using the lightweight offline Bare edition (no yt-dlp or Python runtime bundled). To enable online search and downloads, sideload the Full IPA from GitHub Releases.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = {
                                actions.openExternalUrl("https://github.com/Hyouka-Oshibi/Quasar-Player/releases/latest")
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.SystemUpdate, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("View Full Edition on GitHub")
                        }
                    }
                }
            }

            // 6. Quasar Player Card (separate card, 1:1 Android SettingsScreen.kt)
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(text = "Quasar Player", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(4.dp))
                    val editionSuffix = if (state.downloaderEnabled) "" else " (Bare)"
                    Text(
                        text = "Current version: v0.10.7$editionSuffix",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    appUpdateStatusText?.let { status ->
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = status,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (availableRelease != null) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = {
                            isCheckingAppUpdate = true
                            actions.checkAppUpdate { release, status ->
                                availableRelease = release
                                appUpdateStatusText = status
                                isCheckingAppUpdate = false
                            }
                        },
                        enabled = !isCheckingAppUpdate,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (isCheckingAppUpdate) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Checking GitHub Releases...")
                        } else {
                            Icon(Icons.Default.NewReleases, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Check for App Updates")
                        }
                    }
                }
            }
        }
    }

    availableRelease?.let { release ->
        AlertDialog(
            onDismissRequest = { availableRelease = null },
            title = { Text("Update Available (${release.tagName})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (release.releaseName.isNotBlank() && release.releaseName != release.tagName) {
                        Text(release.releaseName, style = MaterialTheme.typography.titleSmall)
                    }
                    HorizontalDivider()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = release.releaseNotes.ifBlank { "A newer version of Quasar Player is available on GitHub." },
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    HorizontalDivider()
                    Text(
                        text = "Download the latest .ipa from GitHub Releases and install via AltStore, SideStore, or Sideloadly.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val url = release.htmlUrl
                    availableRelease = null
                    actions.openExternalUrl(url)
                }) {
                    Text("Open Release")
                }
            },
            dismissButton = {
                TextButton(onClick = { availableRelease = null }) {
                    Text("Later")
                }
            }
        )
    }
}
