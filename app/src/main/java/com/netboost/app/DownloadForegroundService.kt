package com.netboost.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*

class DownloadForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var monitorJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notif = buildNotification("ડાઉનલોડ શરૂ થઈ રહ્યું છે...", 0, true)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Exception) {
            try { startForeground(NOTIF_ID, notif) } catch (_: Exception) {}
        }

        if (monitorJob == null || monitorJob?.isActive != true) {
            monitorJob = scope.launch {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                while (isActive) {
                    val active = DownloadManagerEngine.downloads.value.filter {
                        it.status == DownloadStatus.DOWNLOADING ||
                            it.status == DownloadStatus.CONNECTING ||
                            it.status == DownloadStatus.SCHEDULED
                    }
                    if (active.isEmpty()) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        break
                    }
                    val downloading = active.filter { it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.CONNECTING }
                    if (downloading.isEmpty()) {
                        val next = active.first()
                        val remMin = ((next.scheduledAtMillis - System.currentTimeMillis()).coerceAtLeast(0L) / 60000L) + 1
                        nm.notify(NOTIF_ID, buildNotification("શેડ્યૂલ: ${next.fileName} (${remMin}m બાકી)", 0, true))
                    } else {
                        val totalSpeed = downloading.sumOf { it.speedBytesPerSec }
                        val first = downloading.first()
                        val pct = if (first.totalBytes > 0) {
                            ((first.downloadedBytes * 100L) / first.totalBytes).toInt().coerceIn(0, 100)
                        } else -1
                        val title = if (downloading.size == 1) first.fileName else "${downloading.size} ફાઈલો ડાઉનલોડ થાય છે"
                        val sub = "${formatBytes(totalSpeed)}/s" + if (pct >= 0) " • $pct%" else ""
                        nm.notify(NOTIF_ID, buildNotification("$title • $sub", pct.coerceAtLeast(0), pct < 0))
                    }
                    delay(800)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        monitorJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "NetBoost IDM Downloads", NotificationManager.IMPORTANCE_LOW)
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String, progress: Int, indeterminate: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("NetBoost IDM Pro")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress, indeterminate)
            .setContentIntent(pi)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "netboost_downloads"
        private const val NOTIF_ID = 1001

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, DownloadForegroundService::class.java))
            } catch (_: Exception) {
            }
        }
    }
}
