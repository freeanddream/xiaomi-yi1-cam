package com.prefree.yi1cam.service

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
import com.prefree.yi1cam.MainActivity
import com.prefree.yi1cam.R
import com.prefree.yi1cam.viewmodel.YiCameraSessionManager

/**
 * 백그라운드 전환 및 화면 꺼짐 상태에서도 Yi 1세대 카메라 Wi-Fi 바인딩,
 * TCP 7878 세션, 녹화 타이머, 파일 다운로드를 유지하는 포그라운드 서비스.
 */
class YiForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "yi_cam_session"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_START = "com.prefree.yi1cam.action.START"
        private const val ACTION_UPDATE = "com.prefree.yi1cam.action.UPDATE"
        private const val ACTION_STOP = "com.prefree.yi1cam.action.STOP"
        private const val ACTION_DISCONNECT = "com.prefree.yi1cam.action.DISCONNECT"
        private const val EXTRA_STATUS_TEXT = "extra_status_text"

        fun start(context: Context, statusText: String) {
            val intent = Intent(context, YiForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_STATUS_TEXT, statusText)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun updateStatus(context: Context, statusText: String) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            // 서비스가 이미 실행 중일 때 알림 텍스트만 가볍게 갱신
            val serviceIntent = Intent(context, YiForegroundService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_STATUS_TEXT, statusText)
            }
            runCatching { context.startService(serviceIntent) }
                .onFailure {
                    // 백그라운드 startService 제한 시 NotificationManager로 직접 갱신
                    runCatching { nm.notify(NOTIFICATION_ID, buildNotification(context, statusText)) }
                }
        }

        fun stop(context: Context) {
            val intent = Intent(context, YiForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.stopService(intent) }
        }

        private fun buildNotification(context: Context, statusText: String): Notification {
            ensureChannel(context)

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openPending = PendingIntent.getActivity(
                context,
                0,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val disconnectIntent = Intent(context, YiForegroundService::class.java).apply {
                action = ACTION_DISCONNECT
            }
            val disconnectPending = PendingIntent.getService(
                context,
                1,
                disconnectIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("샤오미 Yi 1세대 실행 중")
                .setContentText(statusText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(openPending)
                .addAction(0, "연결 해제", disconnectPending)
                .build()
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    val channel = NotificationChannel(
                        CHANNEL_ID,
                        "카메라 백그라운드 연결",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "샤오미 Yi 1세대 카메라 연결, 촬영 및 다운로드 상태를 백그라운드에서 유지합니다."
                        setShowBadge(false)
                    }
                    nm.createNotificationChannel(channel)
                }
            }
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                releaseLocks()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_DISCONNECT -> {
                YiCameraSessionManager.getInstance(applicationContext).disconnect()
                releaseLocks()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE -> {
                val text = intent.getStringExtra(EXTRA_STATUS_TEXT) ?: "카메라 연결 유지 중"
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, buildNotification(this, text))
                return START_STICKY
            }
            else -> {
                val text = intent?.getStringExtra(EXTRA_STATUS_TEXT) ?: "카메라 백그라운드 연결 유지 중"
                val notification = buildNotification(this, text)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
                acquireLocks()
                return START_STICKY
            }
        }
    }

    private fun acquireLocks() {
        if (wakeLock?.isHeld != true) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Yi1Cam::CameraSessionWakeLock").apply {
                setReferenceCounted(false)
                acquire(4 * 60 * 60 * 1000L) // 최대 4시간 안전 타임아웃
            }
        }
        if (wifiLock?.isHeld != true) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "Yi1Cam::CameraWifiLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        wifiLock = null
    }

    override fun onDestroy() {
        releaseLocks()
        super.onDestroy()
    }
}
