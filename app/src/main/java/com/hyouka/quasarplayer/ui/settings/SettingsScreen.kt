package com.hyouka.quasarplayer.ui.settings

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.hyouka.quasarplayer.EditionConfig
import com.hyouka.quasarplayer.source.YtDlpUpdaterBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settingsRepository: SettingsRepository,
    onRescanLibrary: suspend () -> Unit,
    onCheckIntegrity: suspend () -> Int
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val currentTheme by settingsRepository.themeFlow.collectAsState(initial = AppTheme.SYSTEM)
    val artworkAspectMode by settingsRepository.artworkAspectModeFlow.collectAsState(initial = ArtworkAspectMode.ADAPTIVE)
    val currentFolder by settingsRepository.musicFolderFlow.collectAsState(initial = "Music/QuasarPlayer")
    val sleepModeEnabled by settingsRepository.sleepModeEnabledFlow.collectAsState(initial = false)
    val sleepModeEndTimestamp by settingsRepository.sleepModeEndTimestampFlow.collectAsState(initial = 0L)
    val audioBalancingEnabled by settingsRepository.audioBalancingEnabledFlow.collectAsState(initial = true)
    val audioBalancingMode by settingsRepository.audioBalancingModeFlow.collectAsState(initial = AudioBalancingMode.BALANCED)
    val ignoreAudioFocus by settingsRepository.ignoreAudioFocusFlow.collectAsState(initial = false)

    var sleepHoursInput by remember { mutableStateOf("") }
    var sleepMinutesInput by remember { mutableStateOf("") }

    var isUpdatingDownloader by remember { mutableStateOf(false) }
    var isScanning by remember { mutableStateOf(false) }
    var ytdlpVersion by remember { mutableStateOf("Checking...") }

    val appVersion = remember(context) {
        AppUpdateChecker.getInstalledVersion(context)
    }
    var isCheckingAppUpdate by remember { mutableStateOf(false) }
    var updateStatusText by remember { mutableStateOf<String?>(null) }
    var availableRelease by remember { mutableStateOf<GitHubReleaseInfo?>(null) }
    var isFetchingFullEdition by remember { mutableStateOf(false) }
    var fullEditionRelease by remember { mutableStateOf<GitHubReleaseInfo?>(null) }

    var currentTime by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(sleepModeEnabled, lifecycleOwner) {
        if (sleepModeEnabled) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (isActive) {
                    currentTime = System.currentTimeMillis()
                    delay(1000L)
                }
            }
        }
    }

    if (EditionConfig.HAS_DOWNLOADER) {
        LaunchedEffect(Unit) {
            withContext(Dispatchers.IO) {
                ytdlpVersion = YtDlpUpdaterBridge.getVersion(context) ?: "Unknown"
            }
        }
    }

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        uri?.let {
            val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            try {
                context.contentResolver.takePersistableUriPermission(it, takeFlags)
            } catch (e: Exception) {
                e.printStackTrace()
            }
            scope.launch {
                settingsRepository.setMusicFolder(it.toString())
                Toast.makeText(context, "Music folder updated", Toast.LENGTH_SHORT).show()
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

        // Theme Setting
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
                            selected = currentTheme == theme,
                            onClick = {
                                scope.launch { settingsRepository.setTheme(theme) }
                            },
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
                            selected = artworkAspectMode == mode,
                            onClick = {
                                scope.launch { settingsRepository.setArtworkAspectMode(mode) }
                            },
                            label = { Text(mode.displayName) }
                        )
                    }
                }
            }
        }

        // Audio Balancing Setting
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "Audio Balancing", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Maintains consistent loudness across tracks (Stable Volume)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = audioBalancingEnabled,
                        onCheckedChange = { enabled ->
                            scope.launch { settingsRepository.setAudioBalancingEnabled(enabled) }
                        }
                    )
                }

                if (audioBalancingEnabled) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Balancing Strength",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                    ) {
                        AudioBalancingMode.entries.forEach { mode ->
                            FilterChip(
                                selected = audioBalancingMode == mode,
                                onClick = {
                                    scope.launch { settingsRepository.setAudioBalancingMode(mode) }
                                },
                                label = {
                                    Text(
                                        text = mode.displayName,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }

        // Ignore Audio Focus Setting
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
                        checked = ignoreAudioFocus,
                        onCheckedChange = { enabled ->
                            scope.launch { settingsRepository.setIgnoreAudioFocus(enabled) }
                        }
                    )
                }
            }
        }

        // Music Folder Setting
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(text = "Music Folder", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = currentFolder,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { safFolderLauncher.launch(null) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Change Folder")
                }
            }
        }

        // Rescan Library Button
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(text = "Library Index", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = {
                        scope.launch {
                            isScanning = true
                            try {
                                onRescanLibrary()
                                Toast.makeText(context, "Library rescanned", Toast.LENGTH_SHORT).show()
                            } catch (e: Exception) {
                                Toast.makeText(context, "Rescan failed: ${e.message}", Toast.LENGTH_SHORT).show()
                            } finally {
                                isScanning = false
                            }
                        }
                    },
                    enabled = !isScanning,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isScanning) {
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
                
                Spacer(modifier = Modifier.height(8.dp))
                
                var isCheckingIntegrity by remember { mutableStateOf(false) }
                
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            isCheckingIntegrity = true
                            try {
                                val brokenCount = onCheckIntegrity()
                                if (brokenCount > 0) {
                                    Toast.makeText(context, "Found and deleted $brokenCount broken files", Toast.LENGTH_LONG).show()
                                } else {
                                    Toast.makeText(context, "All files are healthy!", Toast.LENGTH_SHORT).show()
                                }
                            } catch (e: Exception) {
                                Toast.makeText(context, "Integrity check failed: ${e.message}", Toast.LENGTH_SHORT).show()
                            } finally {
                                isCheckingIntegrity = false
                            }
                        }
                    },
                    enabled = !isCheckingIntegrity && !isScanning,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isCheckingIntegrity) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Checking Integrity...")
                    } else {
                        Icon(Icons.Default.Warning, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Check File Integrity")
                    }
                }
            }
        }

        // Sleep Mode
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(text = "Sleep Mode", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(8.dp))
                
                if (sleepModeEnabled) {
                    val remainingMs = sleepModeEndTimestamp - currentTime
                    val remainingText = if (remainingMs > 0) {
                        val totalMins = remainingMs / 60000
                        val h = totalMins / 60
                        val m = totalMins % 60
                        "Ends in: ${h}h ${m}m"
                    } else "Expired (Will pause before next track)"
                    
                    Text(
                        text = "Sleep mode is ON. $remainingText",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = { scope.launch { settingsRepository.setSleepModeEnabled(false) } },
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
                            onValueChange = { sleepHoursInput = it },
                            label = { Text("Hours") },
                            modifier = Modifier.weight(1f),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = sleepMinutesInput,
                            onValueChange = { sleepMinutesInput = it },
                            label = { Text("Minutes") },
                            modifier = Modifier.weight(1f),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = {
                            val h = sleepHoursInput.toLongOrNull() ?: 0L
                            val m = sleepMinutesInput.toLongOrNull() ?: 0L
                            if (h > 0 || m > 0) {
                                val durationMs = (h * 60 + m) * 60 * 1000
                                val targetTime = System.currentTimeMillis() + durationMs
                                scope.launch {
                                    settingsRepository.setSleepModeEndTimestamp(targetTime)
                                    settingsRepository.setSleepModeEnabled(true)
                                }
                            } else {
                                Toast.makeText(context, "Please enter a valid time", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Turn On Sleep Mode")
                    }
                }
            }
        }

        // Downloader Card: yt-dlp updater on Full edition, or optional Full Edition installer on Bare edition
        if (EditionConfig.HAS_DOWNLOADER) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(text = "yt-dlp Downloader", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Current version: $ytdlpVersion",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = {
                            scope.launch {
                                isUpdatingDownloader = true
                                withContext(Dispatchers.IO) {
                                    try {
                                        val statusName = YtDlpUpdaterBridge.update(context)
                                        val newVer = YtDlpUpdaterBridge.getVersion(context) ?: "Unknown"
                                        withContext(Dispatchers.Main) {
                                            ytdlpVersion = newVer
                                            Toast.makeText(
                                                context,
                                                "yt-dlp updated: ${statusName ?: "Done"}",
                                                Toast.LENGTH_LONG
                                            ).show()
                                        }
                                    } catch (e: Exception) {
                                        withContext(Dispatchers.Main) {
                                            Toast.makeText(
                                                context,
                                                "Update failed: ${e.message}",
                                                Toast.LENGTH_LONG
                                            ).show()
                                        }
                                    } finally {
                                        withContext(Dispatchers.Main) {
                                            isUpdatingDownloader = false
                                        }
                                    }
                                }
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
                        text = "You are using the lightweight offline Bare edition (no yt-dlp bundled). Install the Full edition in-place to enable online search and yt-dlp downloads while keeping your library and playlists.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                isFetchingFullEdition = true
                                val res = AppUpdateChecker.fetchEditionRelease(preferBareApk = false)
                                isFetchingFullEdition = false
                                res.onSuccess { rel ->
                                    fullEditionRelease = rel
                                }.onFailure { err ->
                                    Toast.makeText(
                                        context,
                                        err.message ?: "Could not fetch Full edition release",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        },
                        enabled = !isFetchingFullEdition,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (isFetchingFullEdition) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Checking GitHub Releases...")
                        } else {
                            Icon(Icons.Default.SystemUpdate, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Install Full Edition (with yt-dlp)")
                        }
                    }
                }
            }
        }

        // App Version & GitHub Releases Update Checker
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(text = "Quasar Player", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(4.dp))
                val editionSuffix = if (EditionConfig.HAS_DOWNLOADER) "" else " (Bare)"
                Text(
                    text = "Current version: ${AppUpdateChecker.normalizeVersionDisplay(appVersion)}$editionSuffix",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                updateStatusText?.let { status ->
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (availableRelease != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = {
                        scope.launch {
                            isCheckingAppUpdate = true
                            val result = AppUpdateChecker.checkLatestRelease(appVersion)
                            isCheckingAppUpdate = false
                            when (result) {
                                is UpdateCheckResult.UpdateAvailable -> {
                                    availableRelease = result.release
                                    val latestDisp = AppUpdateChecker.normalizeVersionDisplay(result.release.tagName)
                                    updateStatusText = "Update available: $latestDisp"
                                }
                                is UpdateCheckResult.UpToDate -> {
                                    availableRelease = null
                                    updateStatusText = "Up to date"
                                    Toast.makeText(context, "You're on the latest version!", Toast.LENGTH_SHORT).show()
                                }
                                is UpdateCheckResult.Error -> {
                                    updateStatusText = result.message
                                    Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                                }
                            }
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

    // App Update Available Dialog (in-app download + installer launch)
    availableRelease?.let { release ->
        AppUpdateDialog(
            release = release,
            currentVersion = appVersion,
            onDismiss = { availableRelease = null }
        )
    }

    // Bare -> Full Edition in-place installer dialog
    fullEditionRelease?.let { release ->
        AppUpdateDialog(
            release = release,
            currentVersion = appVersion,
            onDismiss = { fullEditionRelease = null },
            dialogTitle = "Install Full Edition (${AppUpdateChecker.normalizeVersionDisplay(release.tagName)})"
        )
    }
}
