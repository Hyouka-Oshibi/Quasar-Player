package com.hyouka.quasarplayer.desktop.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyouka.quasarplayer.desktop.DesktopLibraryRepository
import com.hyouka.quasarplayer.desktop.DesktopNativeFilePicker
import com.hyouka.quasarplayer.desktop.DesktopReleaseInfo
import com.hyouka.quasarplayer.desktop.DesktopSettingsRepository
import com.hyouka.quasarplayer.desktop.DesktopToolManager
import com.hyouka.quasarplayer.desktop.DesktopUpdateChecker
import com.hyouka.quasarplayer.desktop.DesktopUpdateResult
import com.hyouka.quasarplayer.desktop.UpdateDownloadProgress
import com.hyouka.quasarplayer.ui.settings.AppTheme
import com.hyouka.quasarplayer.ui.settings.ArtworkAspectMode
import com.hyouka.quasarplayer.ui.settings.AudioBalancingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.awt.Frame
import java.io.File

@Composable
fun DesktopSettingsPane(
    settingsRepository: DesktopSettingsRepository,
    libraryRepository: DesktopLibraryRepository,
    toolManager: DesktopToolManager,
    parentWindow: Frame? = null,
    onRescanLibrary: () -> Unit,
    onShowMessage: (String) -> Unit,
    onExitForUpdate: () -> Unit,
    modifier: Modifier = Modifier
) {
    val settings by settingsRepository.data.collectAsState()
    val toolStatus by toolManager.status.collectAsState()
    val scope = rememberCoroutineScope()

    var isCheckingIntegrity by remember { mutableStateOf(false) }
    var isCheckingUpdates by remember { mutableStateOf(false) }
    var availableRelease by remember { mutableStateOf<DesktopReleaseInfo?>(null) }
    var selectedSleepPreset by remember { mutableStateOf<Int?>(null) }
    var customSleepHours by remember { mutableStateOf("0") }
    var customSleepMinutes by remember { mutableStateOf("30") }

    val currentTheme = remember(settings.theme) {
        try { AppTheme.valueOf(settings.theme) } catch (_: Exception) { AppTheme.SYSTEM }
    }
    val currentArtworkAspectMode = remember(settings.artworkAspectMode) {
        ArtworkAspectMode.fromString(settings.artworkAspectMode)
    }
    val currentBalanceMode = remember(settings.audioBalancingMode) {
        AudioBalancingMode.fromString(settings.audioBalancingMode)
    }

    val sleepActive = settings.sleepModeEnabled && settings.sleepModeEndTimestamp > System.currentTimeMillis()
    LaunchedEffect(sleepActive) {
        if (!sleepActive) selectedSleepPreset = null
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        // Appearance
        SettingsSectionCard(title = "Appearance") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SegmentedOptionButton(
                    label = "System",
                    icon = Icons.Default.BrightnessAuto,
                    selected = currentTheme == AppTheme.SYSTEM,
                    onClick = { settingsRepository.setTheme(AppTheme.SYSTEM) },
                    modifier = Modifier.weight(1f)
                )
                SegmentedOptionButton(
                    label = "Light",
                    icon = Icons.Default.LightMode,
                    selected = currentTheme == AppTheme.LIGHT,
                    onClick = { settingsRepository.setTheme(AppTheme.LIGHT) },
                    modifier = Modifier.weight(1f)
                )
                SegmentedOptionButton(
                    label = "Dark",
                    icon = Icons.Default.DarkMode,
                    selected = currentTheme == AppTheme.DARK,
                    onClick = { settingsRepository.setTheme(AppTheme.DARK) },
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(Modifier.height(14.dp))
            Text(
                "Playing Thumbnail Shape",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                "Matches vertical, square, and widescreen artwork on the Playing screen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SegmentedOptionButton(
                    label = "Adaptive",
                    icon = Icons.Default.AspectRatio,
                    selected = currentArtworkAspectMode == ArtworkAspectMode.ADAPTIVE,
                    onClick = { settingsRepository.setArtworkAspectMode(ArtworkAspectMode.ADAPTIVE) },
                    modifier = Modifier.weight(1f)
                )
                SegmentedOptionButton(
                    label = "Square",
                    icon = Icons.Default.CropSquare,
                    selected = currentArtworkAspectMode == ArtworkAspectMode.SQUARE,
                    onClick = { settingsRepository.setArtworkAspectMode(ArtworkAspectMode.SQUARE) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Audio Balancing
        SettingsSectionCard(title = "Audio Balancing") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                    Text("Normalize & Boost Quiet Tracks", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text(
                        "Applies real-time loudness gain with soft peak limiting.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.audioBalancingEnabled,
                    onCheckedChange = { settingsRepository.setAudioBalancingEnabled(it) },
                    modifier = Modifier.handCursor()
                )
            }

            if (settings.audioBalancingEnabled) {
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AudioBalancingMode.entries.forEach { mode ->
                        SegmentedOptionButton(
                            label = mode.displayName,
                            selected = currentBalanceMode == mode,
                            onClick = { settingsRepository.setAudioBalancingMode(mode) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // Sleep Timer (single compact line: 15m, 8h, Hours, Minutes, Start)
        SettingsSectionCard(title = "Sleep Timer") {
            val remainingMin = if (sleepActive) {
                ((settings.sleepModeEndTimestamp - System.currentTimeMillis()) / 60000L) + 1L
            } else 0L

            val remainingLabel = remember(remainingMin) {
                val h = remainingMin / 60L
                val m = remainingMin % 60L
                when {
                    h > 0L && m > 0L -> "${h}h ${m}m"
                    h > 0L -> "${h}h"
                    else -> "${m}m"
                }
            }

            fun startSleepTimer(totalMinutes: Int, presetMins: Int? = null) {
                if (totalMinutes <= 0) return
                selectedSleepPreset = presetMins
                val end = System.currentTimeMillis() + totalMinutes * 60_000L
                settingsRepository.setSleepMode(true, end)
                val h = totalMinutes / 60
                val m = totalMinutes % 60
                val label = when {
                    h > 0 && m > 0 -> "${h}h ${m}m"
                    h > 0 -> if (h == 1) "1 hour" else "$h hours"
                    else -> "$m mins"
                }
                onShowMessage("Sleep timer set for $label")
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (sleepActive) "Active — pauses after the track finishing around $remainingLabel from now."
                    else "Pause automatically after the current song ends once the timer expires.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                if (sleepActive) {
                    TextButton(
                        onClick = {
                            selectedSleepPreset = null
                            settingsRepository.setSleepMode(false, 0L)
                            onShowMessage("Sleep timer turned off")
                        },
                        shape = QuasarShapes.Control
                    ) {
                        Text("Turn Off")
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            val parsedHours = customSleepHours.toIntOrNull()?.coerceIn(0, 99) ?: 0
            val parsedMinutes = customSleepMinutes.toIntOrNull()?.coerceIn(0, 599) ?: 0
            val totalCustomMinutes = parsedHours * 60 + parsedMinutes

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SegmentedOptionButton(
                    label = "15 mins",
                    selected = sleepActive && selectedSleepPreset == 15,
                    onClick = {
                        customSleepHours = "0"
                        customSleepMinutes = "15"
                        startSleepTimer(15, presetMins = 15)
                    },
                    height = 52.dp,
                    modifier = Modifier.weight(1f).padding(top = 6.dp)
                )
                SegmentedOptionButton(
                    label = "8 hours",
                    selected = sleepActive && selectedSleepPreset == 480,
                    onClick = {
                        customSleepHours = "8"
                        customSleepMinutes = "0"
                        startSleepTimer(480, presetMins = 480)
                    },
                    height = 52.dp,
                    modifier = Modifier.weight(1f).padding(top = 6.dp)
                )
                OutlinedTextField(
                    value = customSleepHours,
                    onValueChange = { input ->
                        customSleepHours = input.filter { it.isDigit() }.take(2)
                    },
                    label = { Text("Hours") },
                    singleLine = true,
                    shape = QuasarShapes.Control,
                    modifier = Modifier.weight(0.9f)
                )
                OutlinedTextField(
                    value = customSleepMinutes,
                    onValueChange = { input ->
                        customSleepMinutes = input.filter { it.isDigit() }.take(3)
                    },
                    label = { Text("Mins") },
                    singleLine = true,
                    shape = QuasarShapes.Control,
                    modifier = Modifier.weight(0.9f)
                )
                Button(
                    onClick = { startSleepTimer(totalCustomMinutes, presetMins = null) },
                    enabled = totalCustomMinutes > 0,
                    shape = QuasarShapes.Control,
                    modifier = Modifier.weight(1.1f).padding(top = 6.dp).height(52.dp)
                ) {
                    Icon(Icons.Default.Bedtime, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Start")
                }
            }
        }

        // Music Folder & Library Maintenance
        SettingsSectionCard(title = "Music Folder & Library") {
            Surface(
                shape = QuasarShapes.Control,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        Icons.Default.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = settings.musicFolder,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    shape = QuasarShapes.Control,
                    modifier = Modifier.weight(1f).height(44.dp).handCursor(),
                    onClick = {
                        scope.launch {
                            val chosen = withContext(Dispatchers.IO) {
                                DesktopNativeFilePicker.pickDirectory(
                                    parent = parentWindow,
                                    title = "Select Quasar Player Music Folder",
                                    initialDirectory = File(settings.musicFolder)
                                )
                            }
                            if (chosen != null && chosen.isDirectory) {
                                settingsRepository.setMusicFolder(chosen.absolutePath)
                                onRescanLibrary()
                                onShowMessage("Music folder set to ${chosen.absolutePath}")
                            }
                        }
                    }
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Choose Folder", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }

                OutlinedButton(
                    shape = QuasarShapes.Control,
                    modifier = Modifier.weight(1f).height(44.dp),
                    onClick = {
                        try {
                            val dir = File(settings.musicFolder).apply { mkdirs() }
                            if (Desktop.isDesktopSupported()) Desktop.getDesktop().open(dir)
                        } catch (e: Exception) {
                            onShowMessage("Could not open folder: ${e.message}")
                        }
                    }
                ) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Open Folder", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }

                OutlinedButton(
                    shape = QuasarShapes.Control,
                    modifier = Modifier.weight(1f).height(44.dp),
                    onClick = {
                        scope.launch {
                            isCheckingIntegrity = true
                            val report = libraryRepository.checkIntegrity()
                            onRescanLibrary()
                            isCheckingIntegrity = false
                            onShowMessage(
                                "Library OK: ${report.totalTracks} tracks (${report.playlistEntriesCleaned} stale playlist entries cleaned)"
                            )
                        }
                    },
                    enabled = !isCheckingIntegrity
                ) {
                    Icon(Icons.Default.Verified, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isCheckingIntegrity) "Checking..." else "Check Integrity", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        // Audio Playback Engine (ffmpeg)
        SettingsSectionCard(title = "Audio Playback Engine") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ToolStatusRow(
                    name = "ffmpeg",
                    installed = toolStatus.hasFfmpeg,
                    detail = toolStatus.ffmpegVersion ?: toolStatus.ffmpegPath ?: "Not installed (required for local .opus, .mp3, .m4a, .flac playback)",
                    actionLabel = if (toolStatus.hasFfmpeg) "Update ffmpeg" else "Install ffmpeg",
                    actionEnabled = !toolStatus.isInstalling,
                    onAction = {
                        scope.launch {
                            val res = toolManager.installFfmpeg()
                            res.onSuccess { outcome ->
                                if (outcome.updated) {
                                    val ver = outcome.version?.let { " ($it)" }.orEmpty()
                                    val pauseNote = if (outcome.stoppedPlayback) " — playback was paused during the update" else ""
                                    onShowMessage("ffmpeg updated$ver!$pauseNote")
                                    onRescanLibrary()
                                } else {
                                    val ver = outcome.version?.let { " ($it)" }.orEmpty()
                                    onShowMessage("ffmpeg is already up to date$ver")
                                }
                            }.onFailure { err ->
                                onShowMessage("ffmpeg update failed: ${err.message}")
                            }
                        }
                    }
                )
            }
        }

        // Optional Online Downloader (yt-dlp) — opt-in external tool; unlocks Search tab when installed
        SettingsSectionCard(title = "Optional Online Downloader") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Quasar Player starts as a bare local music player. Installing yt-dlp (external tool from official GitHub releases) unlocks the Search tab and online track/playlist downloading.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                ToolStatusRow(
                    name = "yt-dlp",
                    installed = toolStatus.hasYtDlp,
                    detail = toolStatus.ytDlpVersion ?: toolStatus.ytDlpPath ?: "Not installed (bare local player mode)",
                    actionLabel = if (toolStatus.hasYtDlp) "Update yt-dlp" else "Install yt-dlp",
                    actionEnabled = !toolStatus.isInstalling,
                    onAction = {
                        scope.launch {
                            val res = toolManager.installOrUpdateYtDlp()
                            res.onSuccess { outcome ->
                                val ver = outcome.version?.let { " ($it)" }.orEmpty()
                                if (outcome.updated) {
                                    onShowMessage("yt-dlp updated$ver! Search tab is now available.")
                                } else {
                                    onShowMessage("yt-dlp is already up to date$ver")
                                }
                            }.onFailure { err ->
                                onShowMessage("yt-dlp update failed: ${err.message}")
                            }
                        }
                    }
                )

                if (toolStatus.isYtDlpManaged) {
                    OutlinedButton(
                        shape = QuasarShapes.Control,
                        modifier = Modifier.fillMaxWidth().height(40.dp).handCursor(),
                        enabled = !toolStatus.isInstalling,
                        onClick = {
                            scope.launch {
                                val res = toolManager.removeYtDlp()
                                res.onSuccess { fullyRemoved ->
                                    if (fullyRemoved) {
                                        onShowMessage("yt-dlp removed — returned to bare music player mode")
                                    } else {
                                        onShowMessage("Removed managed yt-dlp (system PATH yt-dlp still present)")
                                    }
                                }.onFailure { err ->
                                    onShowMessage("Could not remove yt-dlp: ${err.message}")
                                }
                            }
                        }
                    ) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Remove yt-dlp (Return to Bare Player)")
                    }
                }

                if (toolStatus.isInstalling) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            toolStatus.installMessage ?: "Installing...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        val p = toolStatus.installProgress
                        if (p != null) {
                            LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }

        // Updates & About
        SettingsSectionCard(title = "About & Updates") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                    Text(
                        "Quasar Player Desktop v${DesktopUpdateChecker.CURRENT_VERSION}",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Kotlin Multiplatform • Windows / macOS / Linux",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Button(
                    shape = QuasarShapes.Control,
                    modifier = Modifier.height(44.dp).handCursor(),
                    onClick = {
                        scope.launch {
                            isCheckingUpdates = true
                            when (val res = DesktopUpdateChecker.checkLatestRelease()) {
                                is DesktopUpdateResult.UpdateAvailable -> availableRelease = res.release
                                is DesktopUpdateResult.UpToDate -> onShowMessage("You're on the latest version (v${res.currentVersion})")
                                is DesktopUpdateResult.Error -> onShowMessage("Update check failed: ${res.message}")
                            }
                            isCheckingUpdates = false
                        }
                    },
                    enabled = !isCheckingUpdates
                ) {
                    Icon(Icons.Default.SystemUpdateAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isCheckingUpdates) "Checking..." else "Check Updates")
                }
            }
        }
    }

    availableRelease?.let { release ->
        DesktopUpdateDialog(
            release = release,
            onDismiss = { availableRelease = null },
            onSkipVersion = {
                settingsRepository.setSkippedUpdateVersion(release.tagName)
                availableRelease = null
            },
            onExitForUpdate = onExitForUpdate
        )
    }
}

@Composable
private fun SegmentedOptionButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: androidx.compose.ui.unit.Dp = 42.dp,
    icon: ImageVector? = null
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val containerColor by animateColorAsState(
        targetValue = when {
            selected -> MaterialTheme.colorScheme.primary
            isHovered -> MaterialTheme.colorScheme.surfaceContainerHigh
            else -> Color.Transparent
        },
        animationSpec = tween(150)
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            selected -> MaterialTheme.colorScheme.primary
            isHovered -> MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
            else -> MaterialTheme.colorScheme.outlineVariant
        },
        animationSpec = tween(150)
    )

    Surface(
        onClick = onClick,
        shape = QuasarShapes.Control,
        color = containerColor,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        border = if (selected) null else BorderStroke(1.dp, borderColor),
        modifier = modifier
            .height(height)
            .hoverable(interactionSource)
            .handCursor()
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = QuasarShapes.Container,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun ToolStatusRow(
    name: String,
    installed: Boolean,
    detail: String,
    actionLabel: String,
    actionEnabled: Boolean,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = if (installed) Icons.Default.CheckCircle else Icons.Default.Warning,
            contentDescription = null,
            tint = if (installed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            modifier = Modifier.size(22.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (installed) {
            OutlinedButton(
                onClick = onAction,
                enabled = actionEnabled,
                shape = QuasarShapes.Control,
                modifier = Modifier.height(40.dp).widthIn(min = 148.dp)
            ) {
                Text(actionLabel)
            }
        } else {
            FilledTonalButton(
                onClick = onAction,
                enabled = actionEnabled,
                shape = QuasarShapes.Control,
                modifier = Modifier.height(40.dp).widthIn(min = 148.dp)
            ) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
fun DesktopUpdateDialog(
    release: DesktopReleaseInfo,
    onDismiss: () -> Unit,
    onSkipVersion: () -> Unit,
    onExitForUpdate: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var isDownloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableStateOf<UpdateDownloadProgress?>(null) }
    var downloadError by remember { mutableStateOf<String?>(null) }
    val asset = release.installerAsset

    AlertDialog(
        onDismissRequest = { if (!isDownloading) onDismiss() },
        shape = QuasarShapes.Container,
        title = { Text("Update Available: ${release.name}") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.widthIn(min = 400.dp, max = 500.dp)
            ) {
                Text(
                    "Installed: v${DesktopUpdateChecker.CURRENT_VERSION} -> Latest: ${release.tagName}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                if (release.body.isNotBlank()) {
                    HorizontalDivider()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            release.body,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                if (asset != null || isDownloading || downloadError != null) {
                    HorizontalDivider()
                }
                if (asset != null) {
                    val sizeMb = if (asset.sizeBytes > 0L) " (%.1f MB)".format(asset.sizeBytes / (1024.0 * 1024.0)) else ""
                    Text(
                        "Installer: ${asset.name}$sizeMb",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (isDownloading) {
                    val prog = downloadProgress
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val statusText = if (prog != null && prog.totalBytes > 0L) {
                            "Downloading... %d%% (%.1f / %.1f MB)".format(
                                (prog.fraction * 100).toInt(),
                                prog.downloadedBytes / (1024.0 * 1024.0),
                                prog.totalBytes / (1024.0 * 1024.0)
                            )
                        } else {
                            "Downloading installer..."
                        }
                        Text(statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        if (prog != null && prog.totalBytes > 0L) {
                            LinearProgressIndicator(progress = { prog.fraction }, modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
                downloadError?.let { err ->
                    Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (asset != null) {
                    OutlinedButton(
                        shape = QuasarShapes.Control,
                        enabled = !isDownloading,
                        onClick = {
                            DesktopUpdateChecker.openInBrowser(release.htmlUrl)
                            onDismiss()
                        },
                        modifier = Modifier.handCursor()
                    ) { Text("Release Page") }

                    Button(
                        shape = QuasarShapes.Control,
                        enabled = !isDownloading,
                        onClick = {
                            scope.launch {
                                isDownloading = true
                                downloadError = null
                                val dlRes = DesktopUpdateChecker.downloadInstaller(asset) { p ->
                                    downloadProgress = p
                                }
                                if (dlRes.isSuccess) {
                                    val launchRes = DesktopUpdateChecker.launchInstaller(dlRes.getOrThrow())
                                    isDownloading = false
                                    if (launchRes.isSuccess) {
                                        onDismiss()
                                        if (launchRes.getOrThrow()) {
                                            onExitForUpdate()
                                        }
                                    } else {
                                        downloadError = "Could not launch installer: ${launchRes.exceptionOrNull()?.message}"
                                    }
                                } else {
                                    isDownloading = false
                                    downloadError = dlRes.exceptionOrNull()?.message ?: "Download failed"
                                }
                            }
                        },
                        modifier = Modifier.handCursor()
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (isDownloading) "Downloading..." else "Download & Install")
                    }
                } else {
                    Button(
                        shape = QuasarShapes.Control,
                        onClick = {
                            DesktopUpdateChecker.openInBrowser(release.htmlUrl)
                            onDismiss()
                        },
                        modifier = Modifier.handCursor()
                    ) { Text("Open Release") }
                }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = onSkipVersion, enabled = !isDownloading, shape = QuasarShapes.Control) { Text("Skip Version") }
                TextButton(onClick = onDismiss, enabled = !isDownloading, shape = QuasarShapes.Control) { Text("Later") }
            }
        }
    )
}
