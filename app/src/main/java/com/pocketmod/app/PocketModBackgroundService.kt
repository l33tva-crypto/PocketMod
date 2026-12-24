package com.pocketmod.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

object PocketModWorkManager {
    const val CHANNEL_ID = "pocketmod_bg_work"
    const val ONGOING_NOTIFICATION_ID = 4101
    const val RESULT_NOTIFICATION_ID = 4102

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    var activeTaskLabel by mutableStateOf<String?>(null)
        private set

    var activeTaskDetail by mutableStateOf<String?>(null)
        private set

    internal val activeCount = AtomicInteger(0)
    private var currentTrackedJob: Job? = null

    private fun setUiTaskState(label: String?, detail: String?) {
        Snapshot.withMutableSnapshot {
            activeTaskLabel = label
            activeTaskDetail = detail
        }
    }

    private fun updateUiTaskDetail(detail: String?) {
        Snapshot.withMutableSnapshot {
            activeTaskDetail = detail
        }
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val existing = nm.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Background Scans & Patching",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Keeps game scans, save parsing, and APK patching running smoothly in the background."
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    fun launchTrackedTask(
        context: Context,
        title: String,
        initialDetail: String,
        trackForCancel: Boolean = true,
        block: suspend (updateProgress: (String) -> Unit) -> String?
    ): Job {
        val appCtx = context.applicationContext
        ensureChannel(appCtx)

        if (trackForCancel) {
            currentTrackedJob?.cancel()
        }

        val count = activeCount.incrementAndGet()
        setUiTaskState(title, initialDetail)
        startOrUpdateService(appCtx, title, initialDetail)

        val job = appScope.launch {
            var finalSummary: String? = null
            try {
                finalSummary = block { detail ->
                    updateUiTaskDetail(detail)
                    updateOngoingNotification(appCtx, title, detail)
                }
            } finally {
                val remaining = activeCount.decrementAndGet().coerceAtLeast(0)
                if (remaining == 0) {
                    setUiTaskState(null, null)
                    stopServiceSafely(appCtx)
                    if (!finalSummary.isNullOrBlank()) {
                        postCompletionNotification(appCtx, title, finalSummary)
                    }
                } else if (count > 0 && !finalSummary.isNullOrBlank()) {
                    postCompletionNotification(appCtx, title, finalSummary)
                }
            }
        }
        if (trackForCancel) {
            currentTrackedJob = job
        }
        return job
    }

    fun cancelActiveTask(context: Context) {
        currentTrackedJob?.cancel()
        currentTrackedJob = null
        activeCount.set(0)
        setUiTaskState(null, null)
        stopServiceSafely(context.applicationContext)
    }

    fun buildNotification(
        context: Context,
        title: String,
        detail: String,
        ongoing: Boolean
    ): Notification {
        ensureChannel(context)
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(context, MainActivity::class.java)
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pending = PendingIntent.getActivity(context, 0, launchIntent, flags)

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }

        return builder
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentText(detail)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
            .setContentIntent(pending)
            .build()
    }

    private fun canPostNotifications(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun startOrUpdateService(context: Context, title: String, detail: String) {
        runCatching {
            val intent = Intent(context, PocketModBackgroundService::class.java).apply {
                putExtra(PocketModBackgroundService.EXTRA_TITLE, title)
                putExtra(PocketModBackgroundService.EXTRA_DETAIL, detail)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private fun updateOngoingNotification(context: Context, title: String, detail: String) {
        if (!canPostNotifications(context)) return
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.notify(ONGOING_NOTIFICATION_ID, buildNotification(context, title, detail, ongoing = true))
        }
    }

    private fun postCompletionNotification(context: Context, title: String, summary: String) {
        if (!canPostNotifications(context)) return
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.notify(RESULT_NOTIFICATION_ID, buildNotification(context, "$title — Done", summary, ongoing = false))
        }
    }

    private fun stopServiceSafely(context: Context) {
        runCatching {
            context.stopService(Intent(context, PocketModBackgroundService::class.java))
        }
    }
}

class PocketModBackgroundService : Service() {

    companion object {
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_DETAIL = "extra_detail"
    }

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketMod:BgScanLock")?.apply {
                setReferenceCounted(false)
                acquire(10 * 60 * 1000L)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "PocketMod Working"
        val detail = intent?.getStringExtra(EXTRA_DETAIL) ?: "Running background scan..."
        val notification = PocketModWorkManager.buildNotification(this, title, detail, ongoing = true)

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    PocketModWorkManager.ONGOING_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(PocketModWorkManager.ONGOING_NOTIFICATION_ID, notification)
            }
        }

        if (PocketModWorkManager.activeCount.get() <= 0) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                } else {
                    @Suppress("DEPRECATION")
                    stopForeground(true)
                }
            }
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching {
            val wl = wakeLock
            if (wl != null && wl.isHeld) {
                wl.release()
            }
        }
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
