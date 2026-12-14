package com.hyouka.quasarplayer.source

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL

object YtDlpUpdaterBridge {
    const val isAvailable: Boolean = true

    fun getVersion(context: Context): String? {
        return try {
            YoutubeDL.getInstance().version(context)
        } catch (_: Exception) {
            null
        }
    }

    fun update(context: Context): String? {
        val status = YoutubeDL.getInstance().updateYoutubeDL(
            context,
            YoutubeDL.UpdateChannel.STABLE
        )
        return status?.name
    }
}
