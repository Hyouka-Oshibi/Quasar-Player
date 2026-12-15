package com.hyouka.quasarplayer.ui.settings

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun AppUpdateDialog(
    release: GitHubReleaseInfo,
    currentVersion: String,
    onDismiss: () -> Unit,
    onSkipVersion: (() -> Unit)? = null,
    dialogTitle: String? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestDisplay = AppUpdateChecker.normalizeVersionDisplay(release.tagName)
    val currentDisplay = AppUpdateChecker.normalizeVersionDisplay(currentVersion)

    var isDownloading by remember(release.tagName) { mutableStateOf(false) }
    var downloadedBytes by remember(release.tagName) { mutableLongStateOf(0L) }
    var totalBytes by remember(release.tagName) { mutableLongStateOf(-1L) }
    var downloadedApk by remember(release.tagName) { mutableStateOf<File?>(null) }
    var statusMessage by remember(release.tagName) { mutableStateOf<String?>(null) }
    var errorMessage by remember(release.tagName) { mutableStateOf<String?>(null) }
    var downloadJob by remember(release.tagName) { mutableStateOf<Job?>(null) }

    val openUrl: (String) -> Unit = { url ->
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(context, "Unable to open browser", Toast.LENGTH_SHORT).show()
        }
    }

    val launchInstall: (File) -> Unit = { apkFile ->
        when (val result = AppUpdateChecker.installApk(context, apkFile)) {
            is InstallLaunchResult.Launched -> {
                onDismiss()
            }
            is InstallLaunchResult.NeedsUnknownSourcesPermission -> {
                statusMessage = "Allow 'Install unknown apps' for Quasar Player in Settings, then return and tap Install APK."
                errorMessage = null
            }
            is InstallLaunchResult.Failed -> {
                errorMessage = result.message
            }
        }
    }

    val startDownloadAndInstall: () -> Unit = {
        val apkUrl = release.apkDownloadUrl
        if (apkUrl.isNullOrBlank()) {
            onDismiss()
            openUrl(release.htmlUrl)
        } else {
            isDownloading = true
            errorMessage = null
            statusMessage = null
            downloadedBytes = 0L
            totalBytes = -1L

            downloadJob = scope.launch {
                try {
                    val file = AppUpdateChecker.downloadApk(
                        context = context,
                        url = apkUrl,
                        tagName = release.tagName,
                        onProgress = { dl, total ->
                            downloadedBytes = dl
                            totalBytes = total
                        }
                    )
                    withContext(Dispatchers.Main) {
                        isDownloading = false
                        downloadedApk = file
                        launchInstall(file)
                    }
                } catch (_: CancellationException) {
                    withContext(Dispatchers.Main) {
                        isDownloading = false
                        statusMessage = "Download cancelled"
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        isDownloading = false
                        errorMessage = e.message ?: "Download failed"
                    }
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = {
            if (!isDownloading) onDismiss()
        },
        title = { Text(dialogTitle ?: "Update Available ($latestDisplay)") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Current: $currentDisplay  ->  Latest: $latestDisplay",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (release.releaseNotes.isNotBlank()) {
                    HorizontalDivider()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = release.releaseNotes,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                if (isDownloading) {
                    HorizontalDivider()
                    val mbDown = downloadedBytes / (1024.0 * 1024.0)
                    val progressLabel = if (totalBytes > 0L) {
                        val mbTotal = totalBytes / (1024.0 * 1024.0)
                        val pct = ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
                        "Downloading APK... %.1f / %.1f MB (%d%%)".format(mbDown, mbTotal, pct)
                    } else {
                        "Downloading APK... %.1f MB".format(mbDown)
                    }
                    Text(text = progressLabel, style = MaterialTheme.typography.bodySmall)
                    if (totalBytes > 0L) {
                        val fraction = (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }

                statusMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                errorMessage?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            when {
                isDownloading -> {
                    TextButton(
                        onClick = { downloadJob?.cancel() }
                    ) {
                        Text("Cancel")
                    }
                }
                downloadedApk != null -> {
                    Button(
                        onClick = { downloadedApk?.let { launchInstall(it) } }
                    ) {
                        Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Install APK")
                    }
                }
                else -> {
                    Button(onClick = { startDownloadAndInstall() }) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (release.apkDownloadUrl != null) "Update Now" else "View Release")
                    }
                }
            }
        },
        dismissButton = {
            if (!isDownloading) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (errorMessage != null && release.apkDownloadUrl != null) {
                        TextButton(
                            onClick = {
                                onDismiss()
                                openUrl(release.htmlUrl)
                            }
                        ) {
                            Text("GitHub")
                        }
                    } else if (onSkipVersion != null && downloadedApk == null) {
                        TextButton(onClick = onSkipVersion) {
                            Text("Skip")
                        }
                    }
                    TextButton(onClick = onDismiss) {
                        Text("Later")
                    }
                }
            }
        }
    )
}
