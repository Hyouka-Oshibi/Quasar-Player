package com.hyouka.quasarplayer.ui.settings

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.hyouka.quasarplayer.EditionConfig
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class GitHubReleaseInfo(
    val tagName: String,
    val releaseName: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkDownloadUrl: String?
)

sealed class UpdateCheckResult {
    data class UpdateAvailable(val release: GitHubReleaseInfo) : UpdateCheckResult()
    data class UpToDate(val latestTag: String) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

sealed class InstallLaunchResult {
    data object Launched : InstallLaunchResult()
    data object NeedsUnknownSourcesPermission : InstallLaunchResult()
    data class Failed(val message: String) : InstallLaunchResult()
}

object AppUpdateChecker {
    private const val REPO_SLUG = "Hyouka-Oshibi/Quasar-Player"
    private const val RELEASES_API_URL =
        "https://api.github.com/repos/$REPO_SLUG/releases/latest"
    private const val RELEASES_WEB_LATEST_URL =
        "https://github.com/$REPO_SLUG/releases/latest"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    fun getInstalledVersion(context: Context): String {
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            info.versionName ?: "Unknown"
        } catch (_: Exception) {
            "Unknown"
        }
    }

    fun isOnWifi(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val activeNetwork = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            false
        }
    }

    suspend fun checkLatestRelease(
        currentVersion: String,
        preferBareApk: Boolean = !EditionConfig.HAS_DOWNLOADER
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(RELEASES_API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "QuasarPlayer-Android")
                .build()

            client.newCall(request).execute().use { response ->
                if (response.code == 403 || response.code == 429) {
                    return@withContext checkLatestReleaseViaWebFallback(currentVersion, preferBareApk)
                }
                if (response.code == 404) {
                    return@withContext UpdateCheckResult.Error("No GitHub releases published yet")
                }
                if (!response.isSuccessful) {
                    return@withContext UpdateCheckResult.Error("GitHub returned HTTP ${response.code}")
                }
                val body = response.body?.string()
                    ?: return@withContext UpdateCheckResult.Error("Empty response from GitHub")

                val release = parseReleaseJson(body, preferBareApk)
                    ?: return@withContext UpdateCheckResult.Error("Could not parse release info")

                if (isNewerVersion(release.tagName, currentVersion)) {
                    UpdateCheckResult.UpdateAvailable(release)
                } else {
                    UpdateCheckResult.UpToDate(release.tagName)
                }
            }
        } catch (e: Exception) {
            UpdateCheckResult.Error(e.message ?: "Network error while checking updates")
        }
    }

    /**
     * Fetches the latest GitHub release targeting a specific edition APK (e.g., switching from Bare to Full).
     */
    suspend fun fetchEditionRelease(preferBareApk: Boolean): Result<GitHubReleaseInfo> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(RELEASES_API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "QuasarPlayer-Android")
                .build()
            client.newCall(request).execute().use { response ->
                if (response.code == 403 || response.code == 429) {
                    return@withContext when (val web = checkLatestReleaseViaWebFallback("0.0.0", preferBareApk)) {
                        is UpdateCheckResult.UpdateAvailable -> Result.success(web.release)
                        is UpdateCheckResult.Error -> Result.failure(IllegalStateException(web.message))
                        is UpdateCheckResult.UpToDate -> Result.failure(IllegalStateException("No release found"))
                    }
                }
                if (!response.isSuccessful) {
                    return@withContext Result.failure(IllegalStateException("GitHub returned HTTP ${response.code}"))
                }
                val body = response.body?.string()
                    ?: return@withContext Result.failure(IllegalStateException("Empty response from GitHub"))
                val release = parseReleaseJson(body, preferBareApk)
                    ?: return@withContext Result.failure(IllegalStateException("Could not parse release info"))
                Result.success(release)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun checkLatestReleaseViaWebFallback(
        currentVersion: String,
        preferBareApk: Boolean = !EditionConfig.HAS_DOWNLOADER
    ): UpdateCheckResult {
        return try {
            val req = Request.Builder()
                .url(RELEASES_WEB_LATEST_URL)
                .header("User-Agent", "QuasarPlayer-Android")
                .build()
            val finalUrl = client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) {
                    return UpdateCheckResult.Error("GitHub returned HTTP ${res.code}")
                }
                res.request.url.toString()
            }
            val tag = finalUrl.substringAfter("/releases/tag/", "").substringBefore('?').trim()
            if (tag.isBlank()) {
                return UpdateCheckResult.Error("Could not determine latest release tag")
            }
            val cleanVer = tag.removePrefix("v").removePrefix("V")
            val defaultName = if (preferBareApk) "QuasarPlayer-bare.$cleanVer.apk" else "QuasarPlayer.$cleanVer.apk"
            var apkUrl: String? = "https://github.com/$REPO_SLUG/releases/download/$tag/$defaultName"
            try {
                val assetsReq = Request.Builder()
                    .url("https://github.com/$REPO_SLUG/releases/expanded_assets/$tag")
                    .header("User-Agent", "QuasarPlayer-Android")
                    .build()
                client.newCall(assetsReq).execute().use { aRes ->
                    if (aRes.isSuccessful) {
                        val html = aRes.body?.string().orEmpty()
                        val apkHrefs = Regex("""href="(/${REPO_SLUG}/releases/download/[^"]+\.apk)"""")
                            .findAll(html)
                            .map { it.groupValues[1] }
                            .toList()
                        val picked = selectApkHref(apkHrefs, preferBareApk)
                        if (picked != null) {
                            apkUrl = "https://github.com$picked"
                        }
                    }
                }
            } catch (_: Exception) {}

            val release = GitHubReleaseInfo(
                tagName = tag,
                releaseName = "Version $tag",
                releaseNotes = "New release $tag available on GitHub.",
                htmlUrl = finalUrl,
                apkDownloadUrl = apkUrl
            )
            if (isNewerVersion(release.tagName, currentVersion)) {
                UpdateCheckResult.UpdateAvailable(release)
            } else {
                UpdateCheckResult.UpToDate(release.tagName)
            }
        } catch (e: Exception) {
            UpdateCheckResult.Error(e.message ?: "Network error while checking updates")
        }
    }

    suspend fun downloadApk(
        context: Context,
        url: String,
        tagName: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val sanitizedTag = tagName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val targetFile = File(updatesDir, "QuasarPlayer.$sanitizedTag.apk")
        val tempFile = File(updatesDir, "QuasarPlayer.$sanitizedTag.apk.part")

        // Remove stale APKs from previous update attempts
        updatesDir.listFiles()?.forEach { existing ->
            if (existing.absolutePath != targetFile.absolutePath) {
                existing.delete()
            }
        }
        if (tempFile.exists()) tempFile.delete()

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "QuasarPlayer-Android")
            .build()

        try {
            downloadClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("Download failed (HTTP ${response.code})")
                }
                val body = response.body ?: throw IllegalStateException("Empty APK response")
                val totalBytes = body.contentLength()

                // Reuse already-complete cached APK for this exact release if size matches
                if (targetFile.exists() && totalBytes > 0L && targetFile.length() == totalBytes) {
                    onProgress(totalBytes, totalBytes)
                    return@withContext targetFile
                }
                if (targetFile.exists()) targetFile.delete()

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(32 * 1024)
                        var downloaded = 0L
                        var lastReportTime = 0L

                        while (true) {
                            ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastReportTime >= 150L || (totalBytes > 0L && downloaded >= totalBytes)) {
                                lastReportTime = now
                                onProgress(downloaded, totalBytes)
                            }
                        }
                        output.flush()
                        onProgress(downloaded, totalBytes)
                    }
                }
            }

            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            targetFile
        } catch (e: Exception) {
            if (tempFile.exists()) tempFile.delete()
            throw e
        }
    }

    fun installApk(context: Context, apkFile: File): InstallLaunchResult {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return InstallLaunchResult.Failed("Downloaded APK file is missing")
        }

        if (!context.packageManager.canRequestPackageInstalls()) {
            return try {
                val settingsIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(settingsIntent)
                InstallLaunchResult.NeedsUnknownSourcesPermission
            } catch (_: Exception) {
                InstallLaunchResult.Failed("Please enable 'Install unknown apps' for Quasar Player in Android Settings")
            }
        }

        return try {
            val apkUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(installIntent)
            InstallLaunchResult.Launched
        } catch (e: Exception) {
            InstallLaunchResult.Failed(e.message ?: "Unable to launch package installer")
        }
    }

    fun parseReleaseJson(
        json: String,
        preferBareApk: Boolean = !EditionConfig.HAS_DOWNLOADER
    ): GitHubReleaseInfo? {
        return try {
            val map = moshi.adapter(Map::class.java).fromJson(json) as? Map<*, *> ?: return null
            val tagName = map["tag_name"]?.toString()?.trim().orEmpty()
            if (tagName.isEmpty()) return null

            val releaseName = map["name"]?.toString()?.trim()?.ifEmpty { tagName } ?: tagName
            val releaseNotes = map["body"]?.toString()?.trim().orEmpty()
            val htmlUrl = map["html_url"]?.toString()?.trim()
                ?: "https://github.com/Hyouka-Oshibi/Quasar-Player/releases"

            val apkAssets = (map["assets"] as? List<*>)
                ?.filterIsInstance<Map<*, *>>()
                ?.mapNotNull { asset ->
                    val name = asset["name"]?.toString()?.trim().orEmpty()
                    val url = asset["browser_download_url"]?.toString()?.trim().orEmpty()
                    if (name.lowercase().endsWith(".apk") && url.isNotEmpty()) name to url else null
                }
                .orEmpty()

            val apkUrl = selectApkUrl(apkAssets, preferBareApk)

            GitHubReleaseInfo(
                tagName = tagName,
                releaseName = releaseName,
                releaseNotes = releaseNotes,
                htmlUrl = htmlUrl,
                apkDownloadUrl = apkUrl
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun selectApkUrl(apkAssets: List<Pair<String, String>>, preferBareApk: Boolean): String? {
        if (apkAssets.isEmpty()) return null
        val exactMatch = apkAssets.firstOrNull { (name, _) ->
            val lower = name.lowercase()
            val isBareAsset = lower.contains("-bare") || lower.contains("_bare")
            isBareAsset == preferBareApk
        }
        return (exactMatch ?: apkAssets.first()).second
    }

    private fun selectApkHref(hrefs: List<String>, preferBareApk: Boolean): String? {
        if (hrefs.isEmpty()) return null
        val exactMatch = hrefs.firstOrNull { href ->
            val file = href.substringAfterLast('/').lowercase()
            val isBareAsset = file.contains("-bare") || file.contains("_bare")
            isBareAsset == preferBareApk
        }
        return exactMatch ?: hrefs.first()
    }

    fun normalizeVersionDisplay(version: String): String {
        val clean = version.trim().removePrefix("v").removePrefix("V")
        return if (clean.isEmpty()) "Unknown" else "v$clean"
    }

    fun isNewerVersion(latest: String, current: String): Boolean {
        val latestParts = parseNumericParts(latest)
        val currentParts = parseNumericParts(current)
        if (latestParts.isEmpty() || currentParts.isEmpty()) return false

        val maxLen = maxOf(latestParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val l = latestParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (l != c) return l > c
        }
        return false
    }

    private fun parseNumericParts(raw: String): List<Int> {
        val cleaned = raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
        if (cleaned.isEmpty()) return emptyList()
        return cleaned.split('.').mapNotNull { it.trim().toIntOrNull() }
    }
}
