package com.netboost.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.TrafficStats
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

object SpeedMonitorState {
    private val _isNotificationActive = MutableStateFlow(false)
    val isNotificationActive: StateFlow<Boolean> = _isNotificationActive.asStateFlow()

    private val _isOverlayActive = MutableStateFlow(false)
    val isOverlayActive: StateFlow<Boolean> = _isOverlayActive.asStateFlow()

    private val _downBytesPerSec = MutableStateFlow(0L)
    val downBytesPerSec: StateFlow<Long> = _downBytesPerSec.asStateFlow()

    private val _upBytesPerSec = MutableStateFlow(0L)
    val upBytesPerSec: StateFlow<Long> = _upBytesPerSec.asStateFlow()

    private val _sessionBytes = MutableStateFlow(0L)
    val sessionBytes: StateFlow<Long> = _sessionBytes.asStateFlow()

    private val _history = MutableStateFlow<List<Long>>(List(24) { 0L })
    val history: StateFlow<List<Long>> = _history.asStateFlow()

    internal fun setFlags(notif: Boolean, overlay: Boolean) {
        _isNotificationActive.value = notif
        _isOverlayActive.value = overlay
    }

    internal fun pushSample(down: Long, up: Long, deltaTotal: Long) {
        _downBytesPerSec.value = down
        _upBytesPerSec.value = up
        _sessionBytes.value += deltaTotal
        val list = _history.value.toMutableList()
        if (list.size >= 24) list.removeAt(0)
        list.add(down)
        _history.value = list
    }
}

class SpeedMonitorService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var monitorJob: Job? = null
    private var windowManager: WindowManager? = null
    private var overlayView: TextView? = null
    private var overlayParams: WindowManager.LayoutParams? = null

    private var wantNotif = false
    private var wantOverlay = false

    override fun onCreate() {
        super.onCreate()
        createChannel()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_NOTIF -> wantNotif = intent.getBooleanExtra(EXTRA_ENABLED, !wantNotif)
            ACTION_TOGGLE_OVERLAY -> wantOverlay = intent.getBooleanExtra(EXTRA_ENABLED, !wantOverlay)
            ACTION_STOP_ALL -> {
                wantNotif = false
                wantOverlay = false
            }
        }

        if (wantOverlay && !Settings.canDrawOverlays(this)) {
            wantOverlay = false
        }

        if (!wantNotif && !wantOverlay) {
            removeOverlay()
            SpeedMonitorState.setFlags(false, false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildNotification("↓ 0 B/s  •  ↑ 0 B/s", "સેશન ડેટા: 0 B")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Exception) {
            try { startForeground(NOTIF_ID, notif) } catch (_: Exception) {}
        }

        if (wantOverlay) showOverlay() else removeOverlay()
        SpeedMonitorState.setFlags(wantNotif, wantOverlay)
        ensureMonitorLoop()

        return START_STICKY
    }

    private fun ensureMonitorLoop() {
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            var lastRx = TrafficStats.getTotalRxBytes().coerceAtLeast(0L)
            var lastTx = TrafficStats.getTotalTxBytes().coerceAtLeast(0L)
            var lastTime = System.currentTimeMillis()

            while (isActive) {
                delay(1000)
                val nowRx = TrafficStats.getTotalRxBytes().coerceAtLeast(0L)
                val nowTx = TrafficStats.getTotalTxBytes().coerceAtLeast(0L)
                val nowTime = System.currentTimeMillis()
                val dt = (nowTime - lastTime).coerceAtLeast(1L)

                val dRx = (nowRx - lastRx).coerceAtLeast(0L)
                val dTx = (nowTx - lastTx).coerceAtLeast(0L)
                val downRate = dRx * 1000L / dt
                val upRate = dTx * 1000L / dt

                lastRx = nowRx
                lastTx = nowTx
                lastTime = nowTime

                SpeedMonitorState.pushSample(downRate, upRate, dRx + dTx)
                val pillText = "↓ ${formatCompactSpeed(downRate)}  ↑ ${formatCompactSpeed(upRate)}"
                val subText = "સેશન વપરાશ: ${formatBytes(SpeedMonitorState.sessionBytes.value)}"

                nm.notify(NOTIF_ID, buildNotification(pillText, subText))
                mainHandler.post {
                    overlayView?.text = pillText
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showOverlay() {
        mainHandler.post {
            if (overlayView != null) return@post
            try {
                val tv = TextView(this).apply {
                    text = "↓ 0 KB/s  ↑ 0 KB/s"
                    setTextColor(Color.parseColor("#E0F2FE"))
                    textSize = 11f
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(24, 10, 24, 10)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 50f
                        setColor(Color.parseColor("#CC0B1221"))
                        setStroke(2, Color.parseColor("#8038BDF8"))
                    }
                }

                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                }

                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = 30
                    y = 140
                }

                var initX = 0
                var initY = 0
                var touchX = 0f
                var touchY = 0f
                var moved = false

                tv.setOnTouchListener { _: View, event: MotionEvent ->
                    when (event.action) {
                        MotionEvent.ACTION_DOWN -> {
                            initX = params.x
                            initY = params.y
                            touchX = event.rawX
                            touchY = event.rawY
                            moved = false
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val dx = (event.rawX - touchX).toInt()
                            val dy = (event.rawY - touchY).toInt()
                            if (abs(dx) > 6 || abs(dy) > 6) moved = true
                            params.x = initX + dx
                            params.y = initY + dy
                            try { windowManager?.updateViewLayout(tv, params) } catch (_: Exception) {}
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            if (!moved) {
                                val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                try { startActivity(open) } catch (_: Exception) {}
                            }
                            true
                        }
                        else -> false
                    }
                }

                windowManager?.addView(tv, params)
                overlayView = tv
                overlayParams = params
            } catch (_: Exception) {
                wantOverlay = false
                SpeedMonitorState.setFlags(wantNotif, false)
            }
        }
    }

    private fun removeOverlay() {
        mainHandler.post {
            overlayView?.let {
                try { windowManager?.removeView(it) } catch (_: Exception) {}
            }
            overlayView = null
            overlayParams = null
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "NetBoost Live Speed", NotificationManager.IMPORTANCE_LOW)
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(title: String, sub: String): Notification {
        val openPi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, SpeedMonitorService::class.java).setAction(ACTION_STOP_ALL)
        val stopPi = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(sub)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)
            .addAction(0, "બંધ કરો", stopPi)
            .build()
    }

    override fun onDestroy() {
        monitorJob?.cancel()
        removeOverlay()
        SpeedMonitorState.setFlags(false, false)
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "netboost_speed_monitor"
        private const val NOTIF_ID = 1002
        const val ACTION_TOGGLE_NOTIF = "com.netboost.app.TOGGLE_NOTIF"
        const val ACTION_TOGGLE_OVERLAY = "com.netboost.app.TOGGLE_OVERLAY"
        const val ACTION_STOP_ALL = "com.netboost.app.STOP_SPEED"
        const val EXTRA_ENABLED = "enabled"

        fun toggleNotification(context: Context, enabled: Boolean) {
            val i = Intent(context, SpeedMonitorService::class.java)
                .setAction(ACTION_TOGGLE_NOTIF)
                .putExtra(EXTRA_ENABLED, enabled)
            try {
                if (enabled) ContextCompat.startForegroundService(context, i) else context.startService(i)
            } catch (_: Exception) {}
        }

        fun toggleOverlay(context: Context, enabled: Boolean) {
            val i = Intent(context, SpeedMonitorService::class.java)
                .setAction(ACTION_TOGGLE_OVERLAY)
                .putExtra(EXTRA_ENABLED, enabled)
            try {
                if (enabled) ContextCompat.startForegroundService(context, i) else context.startService(i)
            } catch (_: Exception) {}
        }
    }
}

fun formatCompactSpeed(bytesPerSec: Long): String {
    val kb = 1024.0
    val mb = kb * 1024.0
    return when {
        bytesPerSec >= mb -> String.format("%.1f MB/s", bytesPerSec / mb)
        bytesPerSec >= kb -> String.format("%.0f KB/s", bytesPerSec / kb)
        else -> "$bytesPerSec B/s"
    }
}
