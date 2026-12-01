package com.insav.app.download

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
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.insav.app.InsavApp
import com.insav.app.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * 离线下载前台服务：
 * - 展示实时通知栏下载进度与网速，提供「全部暂停」快捷按钮
 * - 持有 PARTIAL_WAKE_LOCK 防止锁屏息屏后系统冻结 CPU 或切断后台网络
 * - 所有活跃下载完成或暂停后立即释放唤醒锁并自动退出服务，零多余耗电
 */
class DownloadForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        acquireWakeLock()
        startForegroundCompat(buildProgressNotification(emptyList()))

        monitorJob = serviceScope.launch {
            InsavApp.store.downloads.collectLatest { allTasks ->
                val active = allTasks.filter { it.isActive }
                if (active.isEmpty()) {
                    releaseWakeLock()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    runCatching {
                        nm.notify(NOTIFICATION_ID, buildProgressNotification(active))
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PAUSE_ALL) {
            InsavApp.downloader.pauseAll()
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        monitorJob?.cancel()
        serviceScope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }
    }

    private fun buildProgressNotification(activeTasks: List<DownloadTask>): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val pauseIntent = Intent(this, DownloadForegroundService::class.java).apply {
            action = ACTION_PAUSE_ALL
        }
        val pausePending = PendingIntent.getService(
            this,
            1,
            pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val primary = activeTasks.firstOrNull()
        val avgProgress = if (activeTasks.isNotEmpty()) {
            activeTasks.sumOf { it.progress } / activeTasks.size
        } else 0
        val totalSpeed = activeTasks.sumOf { it.speedBytesPerSec }
        val speedText = if (totalSpeed > 0L) " · ${DownloadNaming.formatBytes(totalSpeed)}/s" else ""

        val title = if (activeTasks.size <= 1 && primary != null) {
            "正在缓存 ${DownloadNaming.resolveBaseName(primary.card)}"
        } else {
            "正在并行缓存 ${activeTasks.size} 部影片"
        }
        val subtitle = if (primary != null) {
            "${avgProgress}%$speedText · ${primary.card.title.take(36)}"
        } else {
            "准备下载中…"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setProgress(100, avgProgress.coerceIn(0, 100), activeTasks.isEmpty())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPending)
            .addAction(0, "全部暂停", pausePending)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "INSAV 离线下载进度",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "保持后台多线程下载不断流并展示实时进度"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "INSAV::DownloadWakeLock").apply {
                setReferenceCounted(false)
                // 最长 3 小时自动超时兜底，防止异常挂起耗电
                acquire(3L * 3600L * 1000L)
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
    }

    companion object {
        private const val CHANNEL_ID = "insav_download_channel"
        private const val NOTIFICATION_ID = 38801
        private const val ACTION_PAUSE_ALL = "com.insav.app.action.PAUSE_ALL_DOWNLOADS"

        fun ensureRunning(context: Context) {
            runCatching {
                val intent = Intent(context, DownloadForegroundService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }
    }
}
