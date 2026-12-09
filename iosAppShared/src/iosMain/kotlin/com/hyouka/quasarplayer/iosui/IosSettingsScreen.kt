package com.hyouka.quasarplayer.iosui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.hyouka.quasarplayer.ui.settings.AppTheme
import com.hyouka.quasarplayer.ui.settings.ArtworkAspectMode
import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970

@Composable
fun IosSettingsScreen(
    state: IosUiSnapshot,
    actions: IosPlatformActions
) {
    var sleepHours by remember { mutableStateOf("") }
    var sleepMins by remember { mutableStateOf("30") }
    val nowMs = (NSDate().timeIntervalSince1970 * 1000.0).toLong()
    val sleepActive = state.sleepModeEnabled && state.sleepModeEndTimestamp > nowMs

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium)

        // Theme + Playing Thumbnail Shape Card (1:1 Android SettingsScreen.kt)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Theme", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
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

                Spacer(Modifier.height(14.dp))
                Text("Playing Thumbnail Shape", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(2.dp))
                Text(
                    "Matches vertical, square, and widescreen artwork on the Playing screen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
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

        // Sleep Timer Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Sleep Timer", style = MaterialTheme.typography.titleMedium)
                if (sleepActive) {
                    val minsLeft = ((state.sleepModeEndTimestamp - nowMs) / 60_000L + 1L).coerceAtLeast(1L)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Pausing in ~${minsLeft}m",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(onClick = { actions.clearSleepTimer() }) { Text("Cancel") }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { actions.setSleepTimerMinutes(15) }) { Text("15 mins") }
                        FilledTonalButton(onClick = { actions.setSleepTimerMinutes(480) }) { Text("8 hours") }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = sleepHours,
                            onValueChange = { sleepHours = it.filter(Char::isDigit).take(2) },
                            label = { Text("Hours") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = sleepMins,
                            onValueChange = { sleepMins = it.filter(Char::isDigit).take(3) },
                            label = { Text("Mins") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(onClick = {
                            val total = (sleepHours.toIntOrNull() ?: 0) * 60 + (sleepMins.toIntOrNull() ?: 0)
                            if (total > 0) actions.setSleepTimerMinutes(total)
                        }) { Text("Start") }
                    }
                }
            }
        }

        // Library & Downloader Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Library & Downloader", style = MaterialTheme.typography.titleMedium)
                FilledTonalButton(
                    onClick = { actions.rescanLibrary() },
                    enabled = !state.isScanning,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (state.isScanning) "Scanning..." else "Rescan Local Library")
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("yt-dlp Engine", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        state.ytdlpVersion,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // About Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Quasar Player iOS", style = MaterialTheme.typography.titleSmall)
                Text("v0.10.1", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
