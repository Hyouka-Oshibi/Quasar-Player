package com.hyouka.quasarplayer.desktop

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

enum class DesktopOs {
    WINDOWS, MACOS, LINUX
}

data class ToolUpdateOutcome(
    val binary: File,
    val updated: Boolean,
    val version: String?,
    val stoppedPlayback: Boolean = false
)

data class ToolStatus(
    val ytDlpPath: String? = null,
    val ytDlpVersion: String? = null,
    val isYtDlpManaged: Boolean = false,
    val ffmpegPath: String? = null,
    val ffprobePath: String? = null,
    val ffmpegVersion: String? = null,
    val isInstalling: Boolean = false,
    val installMessage: String? = null,
    val installProgress: Float? = null
) {
    val hasYtDlp: Boolean get() = !ytDlpPath.isNullOrBlank()
    val hasFfmpeg: Boolean get() = !ffmpegPath.isNullOrBlank()
}

/**
 * Discovers and optionally installs/updates `yt-dlp`, `ffmpeg`, and `ffprobe`
 * inside `~/.quasarplayer/bin/` (falling back to system PATH if already installed).
 */
class DesktopToolManager(
    private val binDir: File = File(quasarDataDir(), "bin").apply { mkdirs() }
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _status = MutableStateFlow(ToolStatus())
    val status: StateFlow<ToolStatus> = _status.asStateFlow()

    /**
     * Optional hook invoked right before replacing the ffmpeg/ffprobe binaries so
     * active playback/preview processes can be stopped cleanly (preventing Windows file-lock errors).
     * Returns true if playback/preview was stopped.
     */
    @Volatile
    var onPrepareFfmpegReplacement: (() -> Boolean)? = null

    val os: DesktopOs by lazy {
        val name = System.getProperty("os.name").orEmpty().lowercase()
        when {
            name.contains("win") -> DesktopOs.WINDOWS
            name.contains("mac") || name.contains("darwin") -> DesktopOs.MACOS
            else -> DesktopOs.LINUX
        }
    }

    private fun exeName(base: String): String =
        if (os == DesktopOs.WINDOWS) "$base.exe" else base

    fun findYtDlp(): File? = findBinary("yt-dlp")
    fun findFfmpeg(): File? = findBinary("ffmpeg")
    fun findFfprobe(): File? = findBinary("ffprobe")

    private fun findBinary(base: String): File? {
        val local = File(binDir, exeName(base))
        if (local.exists() && local.length() > 0L) return local

        val pathEnv = System.getenv("PATH").orEmpty()
        val sep = File.pathSeparator
        for (dir in pathEnv.split(sep)) {
            if (dir.isBlank()) continue
            val candidate = File(dir, exeName(base))
            if (candidate.exists() && candidate.isFile) return candidate
        }

        // Common macOS/Linux install paths not always in GUI PATH
        if (os != DesktopOs.WINDOWS) {
            val extraDirs = listOf("/opt/homebrew/bin", "/usr/local/bin", "/usr/bin")
            for (dir in extraDirs) {
                val candidate = File(dir, base)
                if (candidate.exists() && candidate.isFile) return candidate
            }
        }
        return null
    }

    suspend fun refreshStatus(): ToolStatus = withContext(Dispatchers.IO) {
        val ytDlp = findYtDlp()
        val ffmpeg = findFfmpeg()
        val ffprobe = findFfprobe()

        val ytVer = ytDlp?.let { readFirstLine(it.absolutePath, "--version") }
        val ffVer = ffmpeg?.let { readFfmpegVersion(it) }

        val managedYtDlp = File(binDir, exeName("yt-dlp"))
        val isManaged = managedYtDlp.exists() && managedYtDlp.length() > 0L

        val next = _status.value.copy(
            ytDlpPath = ytDlp?.absolutePath,
            ytDlpVersion = ytVer,
            isYtDlpManaged = isManaged,
            ffmpegPath = ffmpeg?.absolutePath,
            ffprobePath = ffprobe?.absolutePath,
            ffmpegVersion = ffVer
        )
        _status.value = next
        next
    }

    /**
     * Removes the Quasar-managed yt-dlp binary so Desktop returns to bare local-player mode.
     * Returns true if yt-dlp is no longer available afterward (false if a system PATH yt-dlp still exists).
     */
    suspend fun removeYtDlp(): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val managed = File(binDir, exeName("yt-dlp"))
            if (managed.exists() && !managed.delete()) {
                return@withContext Result.failure(IllegalStateException("Could not delete yt-dlp (may be in use)"))
            }
            val refreshed = refreshStatus()
            _status.value = _status.value.copy(
                installMessage = if (refreshed.hasYtDlp) {
                    "Removed managed yt-dlp (system PATH yt-dlp still detected)"
                } else {
                    "yt-dlp removed — bare player mode active"
                },
                installProgress = null
            )
            Result.success(!refreshed.hasYtDlp)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun installOrUpdateYtDlp(forceDownload: Boolean = false): Result<ToolUpdateOutcome> = withContext(Dispatchers.IO) {
        val existing = findYtDlp()
        if (existing != null && !forceDownload) {
            _status.value = _status.value.copy(
                isInstalling = true,
                installMessage = "Checking for yt-dlp updates...",
                installProgress = null
            )
            val localVer = readFirstLine(existing.absolutePath, "--version")
            val remoteVer = fetchLatestYtDlpVersion()
            if (remoteVer == null) {
                _status.value = _status.value.copy(
                    isInstalling = false,
                    installMessage = "Could not check yt-dlp version",
                    installProgress = null
                )
                return@withContext Result.failure(IllegalStateException("Could not check latest yt-dlp version. Check your connection."))
            }
            if (!isRemoteVersionNewer(localVer, remoteVer)) {
                refreshStatus()
                val displayVer = localVer ?: remoteVer
                _status.value = _status.value.copy(
                    isInstalling = false,
                    installMessage = "yt-dlp is already up to date ($displayVer)",
                    installProgress = null
                )
                return@withContext Result.success(ToolUpdateOutcome(existing, updated = false, version = displayVer))
            }
        }

        _status.value = _status.value.copy(
            isInstalling = true,
            installMessage = "Downloading yt-dlp...",
            installProgress = 0f
        )
        try {
            binDir.mkdirs()
            val arch = System.getProperty("os.arch").orEmpty().lowercase()
            val url = when (os) {
                DesktopOs.WINDOWS -> "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp.exe"
                DesktopOs.MACOS -> "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_macos"
                DesktopOs.LINUX -> if (arch.contains("aarch64") || arch.contains("arm64")) {
                    "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux_aarch64"
                } else {
                    "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux"
                }
            }
            val target = File(binDir, exeName("yt-dlp"))
            val temp = File(binDir, "${exeName("yt-dlp")}.part")
            downloadFile(url, temp) { progress ->
                _status.value = _status.value.copy(
                    installMessage = "Downloading yt-dlp... ${(progress * 100).toInt()}%",
                    installProgress = progress
                )
            }
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            target.setExecutable(true)
            val refreshed = refreshStatus()
            _status.value = _status.value.copy(
                isInstalling = false,
                installMessage = "yt-dlp ready",
                installProgress = null
            )
            Result.success(ToolUpdateOutcome(target, updated = true, version = refreshed.ytDlpVersion))
        } catch (e: Exception) {
            _status.value = _status.value.copy(
                isInstalling = false,
                installMessage = "yt-dlp install failed: ${e.message}",
                installProgress = null
            )
            Result.failure(e)
        }
    }

    suspend fun installFfmpeg(forceDownload: Boolean = false): Result<ToolUpdateOutcome> = withContext(Dispatchers.IO) {
        val existing = findFfmpeg()
        if (existing != null && !forceDownload) {
            _status.value = _status.value.copy(
                isInstalling = true,
                installMessage = "Checking for ffmpeg updates...",
                installProgress = null
            )
            val localVer = readFfmpegVersion(existing)
            when (os) {
                DesktopOs.WINDOWS, DesktopOs.MACOS -> {
                    val remoteVer = if (os == DesktopOs.WINDOWS) {
                        fetchLatestWindowsFfmpegVersion()
                    } else {
                        fetchLatestMacFfmpegVersion()
                    }
                    if (remoteVer == null) {
                        _status.value = _status.value.copy(
                            isInstalling = false,
                            installMessage = "Could not check ffmpeg version",
                            installProgress = null
                        )
                        return@withContext Result.failure(IllegalStateException("Could not check latest ffmpeg version. Check your connection."))
                    }
                    if (!isRemoteVersionNewer(localVer, remoteVer)) {
                        refreshStatus()
                        val displayVer = extractDottedVersion(localVer) ?: localVer ?: remoteVer
                        _status.value = _status.value.copy(
                            isInstalling = false,
                            installMessage = "ffmpeg is already up to date ($displayVer)",
                            installProgress = null
                        )
                        return@withContext Result.success(ToolUpdateOutcome(existing, updated = false, version = displayVer))
                    }
                }
                DesktopOs.LINUX -> {
                    val remoteLastMod = fetchRemoteLastModifiedMs(linuxFfmpegUrl())
                    if (remoteLastMod == null) {
                        _status.value = _status.value.copy(
                            isInstalling = false,
                            installMessage = "Could not check ffmpeg version",
                            installProgress = null
                        )
                        return@withContext Result.failure(IllegalStateException("Could not check latest ffmpeg build. Check your connection."))
                    }
                    if (remoteLastMod <= existing.lastModified() + 60_000L) {
                        refreshStatus()
                        _status.value = _status.value.copy(
                            isInstalling = false,
                            installMessage = "ffmpeg is already up to date",
                            installProgress = null
                        )
                        return@withContext Result.success(ToolUpdateOutcome(existing, updated = false, version = localVer))
                    }
                }
            }
        }

        _status.value = _status.value.copy(
            isInstalling = true,
            installMessage = "Downloading ffmpeg...",
            installProgress = 0f
        )
        var stoppedPlayback = false
        try {
            binDir.mkdirs()
            when (os) {
                DesktopOs.WINDOWS -> {
                    val zipFile = File(binDir, "ffmpeg-win.zip")
                    val urls = listOf(
                        "https://www.gyan.dev/ffmpeg/builds/ffmpeg-release-essentials.zip",
                        "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-win64-gpl.zip"
                    )
                    var downloaded = false
                    var lastErr: Exception? = null
                    for (url in urls) {
                        try {
                            downloadFile(url, zipFile) { p ->
                                _status.value = _status.value.copy(
                                    installMessage = "Downloading ffmpeg... ${(p * 100).toInt()}%",
                                    installProgress = p
                                )
                            }
                            downloaded = true
                            break
                        } catch (e: Exception) {
                            lastErr = e
                        }
                    }
                    if (!downloaded) throw lastErr ?: IllegalStateException("Could not download ffmpeg")

                    stoppedPlayback = prepareForFfmpegReplacement()
                    _status.value = _status.value.copy(
                        installMessage = "Extracting ffmpeg & ffprobe...",
                        installProgress = null
                    )
                    extractBinariesFromZip(zipFile, setOf("ffmpeg.exe", "ffprobe.exe"))
                    zipFile.delete()
                }
                DesktopOs.MACOS -> {
                    val ffZip = File(binDir, "ffmpeg-mac.zip")
                    downloadFile("https://evermeet.cx/ffmpeg/getrelease/zip", ffZip) { p ->
                        _status.value = _status.value.copy(
                            installMessage = "Downloading ffmpeg... ${(p * 100).toInt()}%",
                            installProgress = p * 0.6f
                        )
                    }

                    val fpZip = File(binDir, "ffprobe-mac.zip")
                    downloadFile("https://evermeet.cx/ffmpeg/getrelease/ffprobe/zip", fpZip) { p ->
                        _status.value = _status.value.copy(
                            installMessage = "Downloading ffprobe... ${(p * 100).toInt()}%",
                            installProgress = 0.6f + p * 0.4f
                        )
                    }

                    stoppedPlayback = prepareForFfmpegReplacement()
                    _status.value = _status.value.copy(
                        installMessage = "Extracting ffmpeg & ffprobe...",
                        installProgress = null
                    )
                    extractBinariesFromZip(ffZip, setOf("ffmpeg"))
                    ffZip.delete()
                    extractBinariesFromZip(fpZip, setOf("ffprobe"))
                    fpZip.delete()
                }
                DesktopOs.LINUX -> {
                    val url = linuxFfmpegUrl()
                    val tarFile = File(binDir, "ffmpeg-linux.tar.xz")
                    downloadFile(url, tarFile) { p ->
                        _status.value = _status.value.copy(
                            installMessage = "Downloading ffmpeg... ${(p * 100).toInt()}%",
                            installProgress = p
                        )
                    }
                    stoppedPlayback = prepareForFfmpegReplacement()
                    _status.value = _status.value.copy(
                        installMessage = "Extracting ffmpeg & ffprobe...",
                        installProgress = null
                    )
                    val extractDir = File(binDir, "ffmpeg_tmp").apply { mkdirs() }
                    val proc = ProcessBuilder("tar", "-xf", tarFile.absolutePath, "-C", extractDir.absolutePath)
                        .redirectErrorStream(true)
                        .start()
                    proc.waitFor(120, TimeUnit.SECONDS)
                    extractDir.walkTopDown().forEach { f ->
                        if (f.isFile && (f.name == "ffmpeg" || f.name == "ffprobe")) {
                            val staged = File(binDir, "${f.name}.new")
                            f.copyTo(staged, overwrite = true)
                            replaceBinarySafely(staged, File(binDir, f.name))
                        }
                    }
                    extractDir.deleteRecursively()
                    tarFile.delete()
                }
            }

            val ff = findFfmpeg() ?: throw IllegalStateException("ffmpeg binary not found after extraction")
            val refreshed = refreshStatus()
            _status.value = _status.value.copy(
                isInstalling = false,
                installMessage = "ffmpeg ready",
                installProgress = null
            )
            Result.success(
                ToolUpdateOutcome(
                    binary = ff,
                    updated = true,
                    version = refreshed.ffmpegVersion,
                    stoppedPlayback = stoppedPlayback
                )
            )
        } catch (e: Exception) {
            _status.value = _status.value.copy(
                isInstalling = false,
                installMessage = "ffmpeg install failed: ${e.message}",
                installProgress = null
            )
            Result.failure(e)
        }
    }

    private fun linuxFfmpegUrl(): String {
        val arch = System.getProperty("os.arch").orEmpty().lowercase()
        return if (arch.contains("aarch64") || arch.contains("arm64")) {
            "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-linuxarm64-gpl.tar.xz"
        } else {
            "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-linux64-gpl.tar.xz"
        }
    }

    private fun readFfmpegVersion(ffmpeg: File): String? {
        return readFirstLine(ffmpeg.absolutePath, "-version")
            ?.removePrefix("ffmpeg version ")
            ?.substringBefore(" Copyright")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    private fun fetchLatestYtDlpVersion(): String? {
        val url = "https://github.com/yt-dlp/yt-dlp/releases/latest"
        for (method in listOf("HEAD", "GET")) {
            try {
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("User-Agent", "QuasarPlayer-Desktop")
                val req = if (method == "HEAD") reqBuilder.head().build() else reqBuilder.get().build()
                client.newCall(req).execute().use { resp ->
                    val finalUrl = resp.request.url.toString()
                    val tag = finalUrl.substringAfter("/releases/tag/", missingDelimiterValue = "")
                        .substringBefore('?')
                        .substringBefore('#')
                        .trim()
                    if (tag.isNotEmpty()) return tag
                }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun fetchLatestWindowsFfmpegVersion(): String? {
        // 1. Lightweight official plain-text release version endpoint from gyan.dev (~5 bytes)
        try {
            val req = Request.Builder()
                .url("https://www.gyan.dev/ffmpeg/builds/release-version")
                .header("User-Agent", "QuasarPlayer-Desktop")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val text = resp.body?.string()?.trim()
                    val ver = extractDottedVersion(text)
                    if (ver != null) return ver
                }
            }
        } catch (_: Exception) {}

        // 2. Fallback: follow HEAD redirect of the essentials zip URL (contains ffmpeg-<ver>-essentials_build.zip)
        return fetchVersionFromRedirectUrl("https://www.gyan.dev/ffmpeg/builds/ffmpeg-release-essentials.zip")
    }

    private fun fetchLatestMacFfmpegVersion(): String? {
        // 1. Lightweight JSON info endpoint from evermeet.cx
        try {
            val req = Request.Builder()
                .url("https://evermeet.cx/ffmpeg/info/ffmpeg/release")
                .header("User-Agent", "QuasarPlayer-Desktop")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    val match = Regex(""""version"\s*:\s*"([^"]+)"""").find(body)
                    val ver = extractDottedVersion(match?.groupValues?.get(1))
                    if (ver != null) return ver
                }
            }
        } catch (_: Exception) {}

        // 2. Fallback: follow HEAD redirect of the zip URL
        return fetchVersionFromRedirectUrl("https://evermeet.cx/ffmpeg/getrelease/zip")
    }

    private fun fetchVersionFromRedirectUrl(url: String): String? {
        return try {
            val req = Request.Builder()
                .url(url)
                .head()
                .header("User-Agent", "QuasarPlayer-Desktop")
                .build()
            client.newCall(req).execute().use { resp ->
                val finalUrl = resp.request.url.toString()
                Regex("""ffmpeg[-_](\d+(?:\.\d+)+)""", RegexOption.IGNORE_CASE)
                    .find(finalUrl)
                    ?.groupValues?.get(1)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchRemoteLastModifiedMs(url: String): Long? {
        return try {
            val req = Request.Builder()
                .url(url)
                .head()
                .header("User-Agent", "QuasarPlayer-Desktop")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val header = resp.header("Last-Modified") ?: return null
                ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
            }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private val dottedVersionRegex = Regex("""(?:^|[vVnN])(\d+(?:\.\d+)+)""")

        fun extractDottedVersion(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim()
            return dottedVersionRegex.find(trimmed)?.groupValues?.get(1)
        }

        /**
         * Returns true when [remote] represents a strictly newer version than [local].
         * Handles ffmpeg strings like `9.1-essentials_build-www.gyan.dev` vs `9.1` and
         * yt-dlp date versions like `2026.12.06` vs `2026.12.12`.
         */
        fun isRemoteVersionNewer(local: String?, remote: String?): Boolean {
            val remoteParts = extractDottedVersion(remote)
                ?.split('.')
                ?.mapNotNull { it.toIntOrNull() }
                .orEmpty()
            if (remoteParts.isEmpty()) return false

            val localParts = extractDottedVersion(local)
                ?.split('.')
                ?.mapNotNull { it.toIntOrNull() }
                .orEmpty()
            if (localParts.isEmpty()) return true

            val maxLen = maxOf(localParts.size, remoteParts.size)
            for (i in 0 until maxLen) {
                val l = localParts.getOrElse(i) { 0 }
                val r = remoteParts.getOrElse(i) { 0 }
                if (r != l) return r > l
            }
            return false
        }
    }

    suspend fun installAllMissing(): Result<Unit> {
        if (findFfmpeg() == null) {
            val res = installFfmpeg()
            if (res.isFailure) return Result.failure(res.exceptionOrNull()!!)
        }
        if (findYtDlp() == null) {
            val res = installOrUpdateYtDlp()
            if (res.isFailure) return Result.failure(res.exceptionOrNull()!!)
        }
        refreshStatus()
        return Result.success(Unit)
    }

    private fun prepareForFfmpegReplacement(): Boolean {
        val stopped = try {
            onPrepareFfmpegReplacement?.invoke() == true
        } catch (_: Exception) {
            false
        }
        if (stopped) {
            _status.value = _status.value.copy(
                installMessage = "Paused playback to update ffmpeg...",
                installProgress = null
            )
            try { Thread.sleep(150L) } catch (_: InterruptedException) {}
        }
        return stopped
    }

    private fun extractBinariesFromZip(zipFile: File, wantedNames: Set<String>) {
        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val fileName = File(entry.name).name
                    if (wantedNames.any { it.equals(fileName, ignoreCase = true) }) {
                        val outFile = File(binDir, fileName)
                        val stagedFile = File(binDir, "$fileName.new")
                        FileOutputStream(stagedFile).use { fos ->
                            zis.copyTo(fos)
                        }
                        replaceBinarySafely(stagedFile, outFile)
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun replaceBinarySafely(stagedFile: File, targetFile: File) {
        val backupFile = File(targetFile.parentFile, "${targetFile.name}.old")
        if (backupFile.exists()) backupFile.delete()

        var lastError: Exception? = null
        for (attempt in 1..6) {
            try {
                if (targetFile.exists()) {
                    if (!targetFile.delete()) {
                        // On Windows, renaming an executable out of the way can succeed even if delete is delayed.
                        if (backupFile.exists()) backupFile.delete()
                        targetFile.renameTo(backupFile)
                    }
                }
                if (stagedFile.renameTo(targetFile)) {
                    targetFile.setExecutable(true)
                    if (backupFile.exists()) backupFile.delete()
                    return
                }
                stagedFile.copyTo(targetFile, overwrite = true)
                stagedFile.delete()
                targetFile.setExecutable(true)
                if (backupFile.exists()) backupFile.delete()
                return
            } catch (e: Exception) {
                lastError = e
                if (attempt < 6) {
                    try { Thread.sleep(150L) } catch (_: InterruptedException) {}
                }
            }
        }
        stagedFile.delete()
        throw lastError ?: IllegalStateException("Could not replace ${targetFile.name} (file may be in use)")
    }

    private fun downloadFile(url: String, dest: File, onProgress: (Float) -> Unit) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "QuasarPlayer-Desktop")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code} downloading $url")
            }
            val body = response.body ?: throw IllegalStateException("Empty response body")
            val total = body.contentLength()
            var copied = 0L
            var lastEmit = 0L
            body.byteStream().use { input ->
                FileOutputStream(dest).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        copied += read
                        val now = System.currentTimeMillis()
                        if (total > 0L && now - lastEmit > 120L) {
                            lastEmit = now
                            onProgress((copied.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            onProgress(1f)
        }
    }

    private fun readFirstLine(vararg cmd: String): String? {
        return try {
            val proc = ProcessBuilder(*cmd)
                .redirectErrorStream(true)
                .start()
            val line = proc.inputStream.bufferedReader().use { it.readLine() }
            proc.waitFor(5, TimeUnit.SECONDS)
            line?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }
}
