package com.example.service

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
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import kotlin.math.roundToInt

/**
 * Play-Policy compliant `dataSync` foreground service keeping audio conversions alive
 * when the user switches tabs or backgrounds the app.
 */
class ConversionService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannels(this)
        when (intent?.action) {
            ACTION_CANCEL_ALL -> {
                ConversionManager.getInstance(applicationContext).cancelAll()
                stopForegroundSafely()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopForegroundSafely()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE_PROGRESS -> {
                val activeCount = intent.getIntExtra(EXTRA_ACTIVE_COUNT, 1).coerceAtLeast(1)
                val progressPct = intent.getIntExtra(EXTRA_PROGRESS_PCT, 0).coerceIn(0, 100)
                val detail = intent.getStringExtra(EXTRA_DETAIL).orEmpty()
                val notification = buildProgressNotification(this, activeCount, progressPct, detail)
                val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                } else {
                    0
                }
                val started = runCatching {
                    ServiceCompat.startForeground(this, NOTIF_ID_PROGRESS, notification, fgType)
                }.isSuccess
                if (!started) {
                    notifyIfAllowed(this, NOTIF_ID_PROGRESS, notification)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun stopForegroundSafely() {
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
    }

    companion object {
        const val CHANNEL_PROGRESS = "conversion_progress"
        const val CHANNEL_DONE = "conversion_done"

        private const val NOTIF_ID_PROGRESS = 2001
        private const val ACTION_UPDATE_PROGRESS = "com.example.service.UPDATE_PROGRESS"
        private const val ACTION_CANCEL_ALL = "com.example.service.CANCEL_ALL"
        private const val ACTION_STOP = "com.example.service.STOP"

        private const val EXTRA_ACTIVE_COUNT = "extra_active_count"
        private const val EXTRA_PROGRESS_PCT = "extra_progress_pct"
        private const val EXTRA_DETAIL = "extra_detail"

        const val EXTRA_OPEN_TASKS_TAB = "extra_open_tasks_tab"
        const val EXTRA_TASKS_SUB_TAB = "extra_tasks_sub_tab"

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val progressChannel = NotificationChannel(
                CHANNEL_PROGRESS,
                context.getString(R.string.notif_channel_progress),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
            }
            val doneChannel = NotificationChannel(
                CHANNEL_DONE,
                context.getString(R.string.notif_channel_done),
                NotificationManager.IMPORTANCE_DEFAULT,
            )
            nm.createNotificationChannel(progressChannel)
            nm.createNotificationChannel(doneChannel)
        }

        fun startOrUpdateProgress(
            context: Context,
            localizedContext: Context,
            activeCount: Int,
            overallProgress: Float,
            detail: String,
        ) {
            ensureChannels(localizedContext)
            val pct = (overallProgress * 100f).roundToInt().coerceIn(0, 100)
            val intent = Intent(context, ConversionService::class.java).apply {
                action = ACTION_UPDATE_PROGRESS
                putExtra(EXTRA_ACTIVE_COUNT, activeCount.coerceAtLeast(1))
                putExtra(EXTRA_PROGRESS_PCT, pct)
                putExtra(EXTRA_DETAIL, detail)
            }
            val started = runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.isSuccess
            if (!started) {
                // Android 12+ may restrict starting a foreground service from background;
                // update notification directly without crashing.
                val notification = buildProgressNotification(localizedContext, activeCount, pct, detail)
                notifyIfAllowed(localizedContext, NOTIF_ID_PROGRESS, notification)
            }
        }

        fun stop(context: Context) {
            runCatching {
                val nm = NotificationManagerCompat.from(context)
                nm.cancel(NOTIF_ID_PROGRESS)
            }
            runCatching {
                context.stopService(Intent(context, ConversionService::class.java))
            }
        }

        fun notifyCompleted(localizedContext: Context, fileName: String, notifId: Int) {
            ensureChannels(localizedContext)
            val openIntent = Intent(localizedContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_TASKS_TAB, true)
                putExtra(EXTRA_TASKS_SUB_TAB, "COMPLETED")
            }
            val pi = PendingIntent.getActivity(
                localizedContext,
                notifId,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = NotificationCompat.Builder(localizedContext, CHANNEL_DONE)
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentTitle(localizedContext.getString(R.string.notif_complete_title))
                .setContentText(fileName)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            notifyIfAllowed(localizedContext, notifId, notification)
        }

        fun notifyFailed(localizedContext: Context, fileName: String, reason: String, notifId: Int) {
            ensureChannels(localizedContext)
            val openIntent = Intent(localizedContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_TASKS_TAB, true)
                putExtra(EXTRA_TASKS_SUB_TAB, "FAILED")
            }
            val pi = PendingIntent.getActivity(
                localizedContext,
                notifId,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = NotificationCompat.Builder(localizedContext, CHANNEL_DONE)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(localizedContext.getString(R.string.notif_failed_title))
                .setContentText("$fileName · $reason")
                .setStyle(NotificationCompat.BigTextStyle().bigText("$fileName\n$reason"))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            notifyIfAllowed(localizedContext, notifId, notification)
        }

        private fun buildProgressNotification(
            context: Context,
            activeCount: Int,
            progressPct: Int,
            detail: String,
        ): Notification {
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_TASKS_TAB, true)
                putExtra(EXTRA_TASKS_SUB_TAB, "IN_PROGRESS")
            }
            val openPi = PendingIntent.getActivity(
                context,
                NOTIF_ID_PROGRESS,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val cancelIntent = Intent(context, ConversionService::class.java).apply {
                action = ACTION_CANCEL_ALL
            }
            val cancelPi = PendingIntent.getService(
                context,
                NOTIF_ID_PROGRESS + 1,
                cancelIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            return NotificationCompat.Builder(context, CHANNEL_PROGRESS)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle(context.getString(R.string.notif_converting_title, activeCount))
                .setContentText(detail.ifBlank { "$progressPct%" })
                .setProgress(100, progressPct, false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPi)
                .addAction(0, context.getString(R.string.action_cancel), cancelPi)
                .build()
        }

        private fun notifyIfAllowed(context: Context, id: Int, notification: Notification) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            runCatching {
                NotificationManagerCompat.from(context).notify(id, notification)
            }
        }
    }
}
