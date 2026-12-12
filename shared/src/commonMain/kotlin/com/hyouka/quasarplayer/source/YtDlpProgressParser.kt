package com.hyouka.quasarplayer.source

data class YtDlpProgressUpdate(
    /** Normalized progress in 0f..0.99f, or -1f when indeterminate (e.g. resolving/retrying). */
    val progress: Float,
    val statusText: String
)

object YtDlpProgressParser {
    private val downloadPercentRegex = Regex("""\[download\]\s+(\d+(?:\.\d+)?)%""")
    private val ffmpegTimeRegex = Regex("""time=(\d+):(\d+):(\d+(?:\.\d+)?)""")

    /**
     * Parses a single yt-dlp / ffmpeg output line into a monotonic progress update.
     *
     * @param line Raw stdout/stderr line from yt-dlp
     * @param currentProgress Last reported progress (-1f if still indeterminate)
     * @param fallbackPercent Optional percentage (0..100) from wrapper callbacks, or < 0 if unavailable
     * @param expectedDurationMs Optional known track duration in ms, used to estimate ffmpeg HLS progress
     */
    fun parse(
        line: String,
        currentProgress: Float = -1f,
        fallbackPercent: Float = -1f,
        expectedDurationMs: Long = 0L
    ): YtDlpProgressUpdate? {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return null

        // 1. Direct yt-dlp download progress (handles decimals, integers like 100%, ETA Unknown, fragments, ~)
        val dlMatch = downloadPercentRegex.find(trimmed)
        if (dlMatch != null) {
            val rawPct = dlMatch.groupValues[1].toFloatOrNull()
            if (rawPct != null) {
                val clampedPct = rawPct.coerceIn(0f, 100f)
                val scaled = (clampedPct / 100f) * 0.94f
                if (scaled < currentProgress) return null
                return YtDlpProgressUpdate(scaled, "${clampedPct.toInt()}%")
            }
        }

        // 2. Post-processing stages
        if (trimmed.contains("[ExtractAudio]") ||
            trimmed.contains("[Metadata]") ||
            trimmed.contains("[EmbedThumbnail]") ||
            trimmed.contains("[Fixup") ||
            trimmed.contains("[ModifyChapters]")
        ) {
            val next = maxOf(currentProgress.coerceAtLeast(0f), 0.96f)
            return YtDlpProgressUpdate(next, "Processing...")
        }

        // 3. FFmpeg direct stream download progress (e.g. HLS/m3u8)
        if (trimmed.contains("size=") && trimmed.contains("time=")) {
            val timeMatch = ffmpegTimeRegex.find(trimmed)
            if (timeMatch != null && expectedDurationMs > 0L) {
                val h = timeMatch.groupValues[1].toLongOrNull() ?: 0L
                val m = timeMatch.groupValues[2].toLongOrNull() ?: 0L
                val s = timeMatch.groupValues[3].toDoubleOrNull() ?: 0.0
                val elapsedMs = ((h * 3600 + m * 60) + s) * 1000.0
                val frac = (elapsedMs / expectedDurationMs.toDouble()).toFloat().coerceIn(0f, 1f)
                val scaled = frac * 0.94f
                if (scaled < currentProgress) return null
                return YtDlpProgressUpdate(scaled, "${(frac * 100f).toInt()}%")
            }
            return if (currentProgress < 0f) {
                YtDlpProgressUpdate(-1f, "Downloading...")
            } else {
                null
            }
        }

        // 4. Download destination announced (bytes about to start)
        if (trimmed.startsWith("[download] Destination:") && currentProgress < 0f) {
            return YtDlpProgressUpdate(0f, "0%")
        }

        // 5. Retry notices
        if (trimmed.contains("Retrying", ignoreCase = true) ||
            trimmed.contains("fragment not found", ignoreCase = true)
        ) {
            return YtDlpProgressUpdate(currentProgress, "Retrying...")
        }

        // 6. Extraction / JS challenge solving before bytes start
        if (currentProgress < 0f && (
                trimmed.startsWith("[youtube]") ||
                trimmed.startsWith("[soundcloud]") ||
                trimmed.startsWith("[generic]") ||
                trimmed.startsWith("[info]") ||
                trimmed.contains("Extracting URL", ignoreCase = true)
            )
        ) {
            return YtDlpProgressUpdate(-1f, "Resolving...")
        }

        // 7. Fallback to wrapper-parsed percentage if positive and higher than current
        if (fallbackPercent >= 0f) {
            val clampedPct = fallbackPercent.coerceIn(0f, 100f)
            val scaled = (clampedPct / 100f) * 0.94f
            if (scaled > currentProgress) {
                return YtDlpProgressUpdate(scaled, "${clampedPct.toInt()}%")
            }
        }

        return null
    }
}
