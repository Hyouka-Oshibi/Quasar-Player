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
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

enum class DesktopOs {
    WINDOWS, MACOS, LINUX
}

data class ToolStatus(
    val ytDlpPath: String? = null,
    val ytDlpVersion: String? = null,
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
        val ffVer = ffmpeg?.let {
            readFirstLine(it.absolutePath, "-version")
                ?.removePrefix("ffmpeg version ")
                ?.substringBefore(" Copyright")
                ?.trim()
        }

        val next = _status.value.copy(
            ytDlpPath = ytDlp?.absolutePath,
            ytDlpVersion = ytVer,
            ffmpegPath = ffmpeg?.absolutePath,
            ffprobePath = ffprobe?.absolutePath,
            ffmpegVersion = ffVer
        )
        _status.value = next
        next
    }

    suspend fun installOrUpdateYtDlp(): Result<File> = withContext(Dispatchers.IO) {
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
            refreshStatus()
            _status.value = _status.value.copy(
                isInstalling = false,
                installMessage = "yt-dlp ready",
                installProgress = null
            )
            Result.success(target)
        } catch (e: Exception) {
            _status.value = _status.value.copy(
                isInstalling = false,
                installMessage = "yt-dlp install failed: ${e.message}",
                installProgress = null
            )
            Result.failure(e)
        }
    }

    suspend fun installFfmpeg(): Result<File> = withContext(Dispatchers.IO) {
        _status.value = _status.value.copy(
            isInstalling = true,
            installMessage = "Downloading ffmpeg...",
            installProgress = 0f
        )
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
                    extractBinariesFromZip(ffZip, setOf("ffmpeg"))
                    ffZip.delete()

                    val fpZip = File(binDir, "ffprobe-mac.zip")
                    downloadFile("https://evermeet.cx/ffmpeg/getrelease/ffprobe/zip", fpZip) { p ->
                        _status.value = _status.value.copy(
                            installMessage = "Downloading ffprobe... ${(p * 100).toInt()}%",
                            installProgress = 0.6f + p * 0.4f
                        )
                    }
                    extractBinariesFromZip(fpZip, setOf("ffprobe"))
                    fpZip.delete()
                }
                DesktopOs.LINUX -> {
                    val arch = System.getProperty("os.arch").orEmpty().lowercase()
                    val url = if (arch.contains("aarch64") || arch.contains("arm64")) {
                        "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-linuxarm64-gpl.tar.xz"
                    } else {
                        "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-linux64-gpl.tar.xz"
                    }
                    val tarFile = File(binDir, "ffmpeg-linux.tar.xz")
                    downloadFile(url, tarFile) { p ->
                        _status.value = _status.value.copy(
                            installMessage = "Downloading ffmpeg... ${(p * 100).toInt()}%",
                            installProgress = p
                        )
                    }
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
                            val dst = File(binDir, f.name)
                            f.copyTo(dst, overwrite = true)
                            dst.setExecutable(true)
                        }
                    }
                    extractDir.deleteRecursively()
                    tarFile.delete()
                }
            }

            val ff = findFfmpeg() ?: throw IllegalStateException("ffmpeg binary not found after extraction")
            refreshStatus()
            _status.value = _status.value.copy(
                isInstalling = false,
                installMessage = "ffmpeg ready",
                installProgress = null
            )
            Result.success(ff)
        } catch (e: Exception) {
            _status.value = _status.value.copy(
                isInstalling = false,
                installMessage = "ffmpeg install failed: ${e.message}",
                installProgress = null
            )
            Result.failure(e)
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

    private fun extractBinariesFromZip(zipFile: File, wantedNames: Set<String>) {
        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val fileName = File(entry.name).name
                    if (wantedNames.any { it.equals(fileName, ignoreCase = true) }) {
                        val outFile = File(binDir, fileName)
                        FileOutputStream(outFile).use { fos ->
                            zis.copyTo(fos)
                        }
                        outFile.setExecutable(true)
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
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
