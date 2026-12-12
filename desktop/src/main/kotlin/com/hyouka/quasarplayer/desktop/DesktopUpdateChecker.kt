package com.hyouka.quasarplayer.desktop

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.awt.Desktop
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.util.concurrent.TimeUnit

data class DesktopReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long
)

data class DesktopReleaseInfo(
    val tagName: String,
    val name: String,
    val body: String,
    val htmlUrl: String,
    val installerAsset: DesktopReleaseAsset? = null
)

data class UpdateDownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

sealed class DesktopUpdateResult {
    data class UpdateAvailable(val release: DesktopReleaseInfo) : DesktopUpdateResult()
    data class UpToDate(val currentVersion: String) : DesktopUpdateResult()
    data class Error(val message: String) : DesktopUpdateResult()
}

object DesktopUpdateChecker {
    const val CURRENT_VERSION = "0.10.5"
    private const val REPO_SLUG = "Hyouka-Oshibi/Quasar-Player"
    private const val RELEASES_API = "https://api.github.com/repos/$REPO_SLUG/releases/latest"
    private const val RELEASES_WEB_LATEST = "https://github.com/$REPO_SLUG/releases/latest"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    suspend fun checkLatestRelease(currentVersion: String = CURRENT_VERSION): DesktopUpdateResult =
        withContext(Dispatchers.IO) {
            try {
                val req = Request.Builder()
                    .url(RELEASES_API)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "QuasarPlayer-Desktop/$currentVersion")
                    .build()
                client.newCall(req).execute().use { res ->
                    if (res.code == 403 || res.code == 429) {
                        // Rate-limited on api.github.com (60 req/hr per IP): fall back to web redirect (no API rate limit)
                        return@withContext checkLatestReleaseViaWebFallback(currentVersion)
                    }
                    if (!res.isSuccessful) {
                        return@withContext DesktopUpdateResult.Error("GitHub API returned HTTP ${res.code}")
                    }
                    val body = res.body?.string() ?: return@withContext DesktopUpdateResult.Error("Empty response")
                    val map = moshi.adapter(Map::class.java).fromJson(body) as? Map<*, *>
                        ?: return@withContext DesktopUpdateResult.Error("Invalid JSON response")

                    val tag = map["tag_name"]?.toString()?.trim().orEmpty()
                    if (tag.isBlank()) return@withContext DesktopUpdateResult.Error("Release tag missing")

                    val rawAssets = (map["assets"] as? List<*>)?.mapNotNull { entry ->
                        val m = entry as? Map<*, *> ?: return@mapNotNull null
                        val aName = m["name"]?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        val aUrl = m["browser_download_url"]?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        val aSize = (m["size"] as? Number)?.toLong() ?: 0L
                        DesktopReleaseAsset(name = aName, downloadUrl = aUrl, sizeBytes = aSize)
                    }.orEmpty()

                    val bestAsset = selectAssetForCurrentOs(rawAssets)

                    val info = DesktopReleaseInfo(
                        tagName = tag,
                        name = map["name"]?.toString()?.takeIf { it.isNotBlank() } ?: tag,
                        body = map["body"]?.toString().orEmpty().trim(),
                        htmlUrl = map["html_url"]?.toString()
                            ?: RELEASES_WEB_LATEST,
                        installerAsset = bestAsset
                    )

                    if (isRemoteNewer(currentVersion, tag)) {
                        DesktopUpdateResult.UpdateAvailable(info)
                    } else {
                        DesktopUpdateResult.UpToDate(currentVersion)
                    }
                }
            } catch (e: Exception) {
                DesktopUpdateResult.Error(e.message ?: "Network error")
            }
        }

    private fun checkLatestReleaseViaWebFallback(currentVersion: String): DesktopUpdateResult {
        return try {
            val req = Request.Builder()
                .url(RELEASES_WEB_LATEST)
                .header("User-Agent", "QuasarPlayer-Desktop/$currentVersion")
                .build()
            val finalUrl = client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) {
                    return DesktopUpdateResult.Error("GitHub returned HTTP ${res.code}")
                }
                res.request.url.toString()
            }
            val tag = finalUrl.substringAfter("/releases/tag/", "").substringBefore('?').trim()
            if (tag.isBlank()) {
                return DesktopUpdateResult.Error("Could not determine latest release tag")
            }

            // Scrape asset links from GitHub's lightweight expanded_assets HTML fragment (no API rate limit)
            val assets = mutableListOf<DesktopReleaseAsset>()
            try {
                val assetsReq = Request.Builder()
                    .url("https://github.com/$REPO_SLUG/releases/expanded_assets/$tag")
                    .header("User-Agent", "QuasarPlayer-Desktop/$currentVersion")
                    .build()
                client.newCall(assetsReq).execute().use { aRes ->
                    if (aRes.isSuccessful) {
                        val html = aRes.body?.string().orEmpty()
                        val hrefRegex = Regex("""href="(/${REPO_SLUG}/releases/download/[^"]+)"""")
                        for (m in hrefRegex.findAll(html)) {
                            val relPath = m.groupValues[1]
                            val fileName = relPath.substringAfterLast('/')
                            if (fileName.isNotBlank()) {
                                assets.add(
                                    DesktopReleaseAsset(
                                        name = fileName,
                                        downloadUrl = "https://github.com$relPath",
                                        sizeBytes = 0L
                                    )
                                )
                            }
                        }
                    }
                }
            } catch (_: Exception) {}

            // Deterministic fallback asset list if HTML fragment didn't return assets
            if (assets.isEmpty()) {
                val base = "https://github.com/$REPO_SLUG/releases/download/$tag"
                listOf(
                    "QuasarPlayer-$tag-windows-x64.msi",
                    "QuasarPlayer-$tag-macos-arm64.dmg",
                    "QuasarPlayer-$tag-macos-x64.dmg",
                    "QuasarPlayer-$tag-linux-x64.deb"
                ).forEach { name ->
                    assets.add(DesktopReleaseAsset(name = name, downloadUrl = "$base/$name", sizeBytes = 0L))
                }
            }

            val bestAsset = selectAssetForCurrentOs(assets)
            val info = DesktopReleaseInfo(
                tagName = tag,
                name = "Version $tag",
                body = "New release $tag available on GitHub.",
                htmlUrl = finalUrl,
                installerAsset = bestAsset
            )
            if (isRemoteNewer(currentVersion, tag)) {
                DesktopUpdateResult.UpdateAvailable(info)
            } else {
                DesktopUpdateResult.UpToDate(currentVersion)
            }
        } catch (e: Exception) {
            DesktopUpdateResult.Error(e.message ?: "Network error")
        }
    }

    fun selectAssetForCurrentOs(
        assets: List<DesktopReleaseAsset>,
        osName: String = System.getProperty("os.name").orEmpty(),
        osArch: String = System.getProperty("os.arch").orEmpty()
    ): DesktopReleaseAsset? {
        if (assets.isEmpty()) return null
        val os = osName.lowercase()
        val arch = osArch.lowercase()
        val isArm = arch.contains("aarch64") || arch.contains("arm64")

        return when {
            os.contains("win") -> {
                assets.firstOrNull { it.name.endsWith(".msi", ignoreCase = true) }
                    ?: assets.firstOrNull { it.name.endsWith(".exe", ignoreCase = true) }
            }
            os.contains("mac") || os.contains("darwin") -> {
                val dmgs = assets.filter { it.name.endsWith(".dmg", ignoreCase = true) }
                if (isArm) {
                    dmgs.firstOrNull { it.name.contains("arm64", true) || it.name.contains("aarch64", true) }
                        ?: dmgs.firstOrNull()
                } else {
                    dmgs.firstOrNull { it.name.contains("x64", true) || it.name.contains("x86_64", true) || it.name.contains("intel", true) }
                        ?: dmgs.firstOrNull()
                }
            }
            else -> {
                assets.firstOrNull { it.name.endsWith(".AppImage", ignoreCase = true) }
                    ?: assets.firstOrNull { it.name.endsWith(".deb", ignoreCase = true) }
            }
        }
    }

    suspend fun downloadInstaller(
        asset: DesktopReleaseAsset,
        onProgress: (UpdateDownloadProgress) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val updatesDir = File(quasarDataDir(), "updates").apply { mkdirs() }
            val safeName = asset.name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            val target = File(updatesDir, safeName)
            val part = File(updatesDir, "$safeName.part")

            val req = Request.Builder()
                .url(asset.downloadUrl)
                .header("User-Agent", "QuasarPlayer-Desktop/$CURRENT_VERSION")
                .build()

            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) {
                    return@withContext Result.failure(IllegalStateException("Download failed (HTTP ${res.code})"))
                }
                val body = res.body ?: return@withContext Result.failure(IllegalStateException("Empty download body"))
                val total = body.contentLength().takeIf { it > 0L } ?: asset.sizeBytes
                var copied = 0L
                var lastEmit = 0L

                body.byteStream().use { input ->
                    FileOutputStream(part).use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val r = input.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                            copied += r
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 120L) {
                                lastEmit = now
                                onProgress(UpdateDownloadProgress(copied, total))
                            }
                        }
                    }
                }
                onProgress(UpdateDownloadProgress(copied, maxOf(total, copied)))
            }

            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            if (target.name.endsWith(".AppImage", ignoreCase = true)) {
                target.setExecutable(true)
            }
            Result.success(target)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Launches the downloaded installer natively. Returns `true` if the running app should
     * exit immediately so the installer can replace files cleanly (Windows MSI/EXE).
     */
    fun launchInstaller(file: File): Result<Boolean> {
        return try {
            val os = System.getProperty("os.name").orEmpty().lowercase()
            when {
                os.contains("win") && file.name.endsWith(".msi", ignoreCase = true) -> {
                    ProcessBuilder("msiexec", "/i", file.absolutePath).start()
                    Result.success(true)
                }
                os.contains("win") && file.name.endsWith(".exe", ignoreCase = true) -> {
                    ProcessBuilder(file.absolutePath).start()
                    Result.success(true)
                }
                os.contains("mac") || os.contains("darwin") -> {
                    ProcessBuilder("open", file.absolutePath).start()
                    Result.success(false)
                }
                else -> {
                    if (Desktop.isDesktopSupported()) {
                        Desktop.getDesktop().open(file)
                    } else {
                        ProcessBuilder("xdg-open", file.absolutePath).start()
                    }
                    Result.success(false)
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun isRemoteNewer(localVersion: String, remoteTag: String): Boolean {
        val localParts = parseParts(localVersion)
        val remoteParts = parseParts(remoteTag)
        val maxLen = maxOf(localParts.size, remoteParts.size)
        for (i in 0 until maxLen) {
            val l = localParts.getOrElse(i) { 0 }
            val r = remoteParts.getOrElse(i) { 0 }
            if (r != l) return r > l
        }
        return false
    }

    private fun parseParts(version: String): List<Int> {
        val cleaned = version.trim().removePrefix("v").removePrefix("V").substringBefore('-')
        return cleaned.split('.').map { it.toIntOrNull() ?: 0 }
    }

    fun openInBrowser(url: String) {
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().browse(URI(url))
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
