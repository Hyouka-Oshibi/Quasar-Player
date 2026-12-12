package com.hyouka.quasarplayer.source

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.hyouka.quasarplayer.MainActivity
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps audio downloads and playlist imports alive when the screen is off by holding
 * a dataSync Foreground Service, partial CPU WakeLock, and Wi-Fi Lock.
 */
class DownloadForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            releaseLocks()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            isRunning.set(false)
            stopSelf()
            return START_NOT_STICKY
        }

        val title = intent?.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: "Downloading audio"
        val text = intent?.getStringExtra(EXTRA_TEXT).orEmpty()
        val progress = intent?.getIntExtra(EXTRA_PROGRESS, -1) ?: -1

        val notification = buildNotification(title, text, progress)
        try {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            isRunning.set(true)
            acquireOrRefreshLocks()
        } catch (e: Exception) {
            e.printStackTrace()
            releaseLocks()
            isRunning.set(false)
            stopSelf()
        }

        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ enforces a dataSync foreground time budget; stop cleanly instead of crashing.
        releaseLocks()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        isRunning.set(false)
        stopSelf(startId)
    }

    override fun onDestroy() {
        releaseLocks()
        isRunning.set(false)
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Downloads",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Shows progress while downloading tracks and playlists"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(title: String, text: String, progressPercent: Int): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            2002,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val indeterminate = progressPercent < 0
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setProgress(100, progressPercent.coerceIn(0, 100), indeterminate)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun acquireOrRefreshLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (wakeLock == null && pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "QuasarPlayer:DownloadWakeLock").apply {
                    setReferenceCounted(false)
                }
            }
            // Refresh 30-minute safety timeout on every track/progress update
            wakeLock?.acquire(30 * 60 * 1000L)
        } catch (_: Exception) {}

        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wifiLock == null && wm != null) {
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, "QuasarPlayer:DownloadWifiLock").apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        } catch (_: Exception) {}
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
        wakeLock = null

        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {}
        wifiLock = null
    }

    companion object {
        private const val CHANNEL_ID = "quasar_downloads"
        private const val NOTIFICATION_ID = 2002
        private const val ACTION_UPDATE = "com.hyouka.quasarplayer.DOWNLOAD_FGS_UPDATE"
        private const val ACTION_STOP = "com.hyouka.quasarplayer.DOWNLOAD_FGS_STOP"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_PROGRESS = "progress"

        private val isRunning = AtomicBoolean(false)
        @Volatile
        private var lastNotifyMs = 0L
        @Volatile
        private var lastTitle: String = ""
        @Volatile
        private var lastProgress: Int = Int.MIN_VALUE

        fun startOrUpdate(
            context: Context,
            title: String,
            text: String,
            progressPercent: Int,
            force: Boolean = false
        ) {
            val now = System.currentTimeMillis()
            val titleChanged = title != lastTitle
            val progressChangedSignificantly = kotlin.math.abs(progressPercent - lastProgress) >= 2 ||
                (progressPercent < 0) != (lastProgress < 0)
            if (!force && isRunning.get() && !titleChanged && (!progressChangedSignificantly || now - lastNotifyMs < 450L)) {
                return
            }
            lastNotifyMs = now
            lastTitle = title
            lastProgress = progressPercent

            val appCtx = context.applicationContext
            val intent = Intent(appCtx, DownloadForegroundService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_TEXT, text)
                putExtra(EXTRA_PROGRESS, progressPercent)
            }
            try {
                if (isRunning.get()) {
                    appCtx.startService(intent)
                } else {
                    ContextCompat.startForegroundService(appCtx, intent)
                }
            } catch (_: Exception) {
                // e.g. ForegroundServiceStartNotAllowedException if started from background without exemption
            }
        }

        fun stop(context: Context) {
            lastNotifyMs = 0L
            lastTitle = ""
            lastProgress = Int.MIN_VALUE
            if (!isRunning.get()) return
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, DownloadForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                appCtx.startService(intent)
            } catch (_: Exception) {
                try {
                    appCtx.stopService(Intent(appCtx, DownloadForegroundService::class.java))
                } catch (_: Exception) {}
            }
        }
    }
}
