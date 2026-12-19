package io.github.onprs.universitytoolbox.feature.pocketuni.impl.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.onprs.universitytoolbox.feature.pocketuni.api.POCKETUNI_TOOL_ID
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.R
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabCoordinator
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabForegroundCoordinator
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabForegroundServiceController
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabMessageCodec
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabServiceStatus
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface PocketUniServiceEntryPoint {
    fun pocketUniGrabCoordinator(): PocketUniGrabCoordinator
}

/**
 * 按需启动的第二课堂自动抢活动前台服务：
 * - 仅在存在运行中的抢活动任务时保活，全部结束或停止后立即退出；
 * - 适配 Android 15/16 (`targetSdk = 36`) `dataSync` 前台服务 `onTimeout` 回调，
 *   达到系统时长上限时安全停止后台任务并向用户推送提醒通知。
 */
class PocketUniGrabForegroundService : Service() {

    internal var coordinatorOverride: PocketUniGrabForegroundCoordinator? = null

    private val coordinator: PocketUniGrabForegroundCoordinator by lazy(LazyThreadSafetyMode.NONE) {
        coordinatorOverride ?: EntryPointAccessors.fromApplication(
            applicationContext,
            PocketUniServiceEntryPoint::class.java,
        ).pocketUniGrabCoordinator()
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var sawActiveTask: Boolean = false

    @Volatile
    private var stoppingManaged: Boolean = false

    @Volatile
    private var timedOut: Boolean = false

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannels()
        val initialStatus = coordinator.serviceStatus.value
        sawActiveTask = initialStatus.activeTaskCount > 0
        startForegroundCompat(buildNotification(initialStatus))
        serviceScope.launch {
            coordinator.serviceStatus.collectLatest { status ->
                if (timedOut || stoppingManaged) return@collectLatest
                if (status.activeTaskCount > 0) {
                    sawActiveTask = true
                    val manager = getSystemService(NotificationManager::class.java)
                    manager?.notify(NOTIFICATION_ID, buildNotification(status))
                } else if (sawActiveTask) {
                    stopSelf()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_ALL -> {
                stoppingManaged = true
                startForegroundCompat(buildNotification(coordinator.serviceStatus.value))
                serviceScope.launch {
                    withContext(NonCancellable) {
                        try {
                            coordinator.stopAllTasks(
                                reason = PocketUniGrabMessageCodec.STOPPED_FROM_NOTIFICATION,
                            )
                        } finally {
                            stopSelf()
                        }
                    }
                }
            }

            ACTION_STOP_SERVICE -> {
                if (!stoppingManaged) {
                    stopSelf()
                }
            }

            else -> {
                val status = coordinator.serviceStatus.value
                startForegroundCompat(buildNotification(status))
                if (timedOut || stoppingManaged || status.activeTaskCount <= 0) {
                    stopSelf()
                } else {
                    sawActiveTask = true
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        if (timedOut) {
            stopSelf()
            return
        }
        timedOut = true
        stoppingManaged = true
        serviceScope.launch {
            withContext(NonCancellable) {
                try {
                    withTimeoutOrNull(TIMEOUT_SAVE_BUDGET_MS) {
                        coordinator.stopAllTasks(
                            reason = PocketUniGrabMessageCodec.STOPPED_SYSTEM_TIMEOUT,
                            isSystemTimeout = true,
                        )
                    }
                } finally {
                    notifyTimeoutStopped()
                    stopSelf()
                }
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun buildNotification(status: PocketUniGrabServiceStatus): Notification {
        val openIntent = Intent(Intent.ACTION_VIEW, Uri.parse("universitytoolbox://tool/$POCKETUNI_TOOL_ID"))
            .setPackage(packageName)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val openPending = PendingIntent.getActivity(
            this,
            REQ_OPEN_APP,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, PocketUniGrabForegroundService::class.java).setAction(ACTION_STOP_ALL)
        val stopPending = PendingIntent.getService(
            this,
            REQ_STOP_ALL,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val resolvedTitle = PocketUniGrabMessageCodec.resolve(this, status.primaryTaskTitle)
        val resolvedSummary = PocketUniGrabMessageCodec.resolve(this, status.latestSummary)
        val title = resolvedTitle.ifBlank { getString(R.string.pocketuni_notification_title) }
        val content = if (status.activeTaskCount > 0) {
            getString(
                R.string.pocketuni_notification_status,
                status.activeTaskCount,
                status.joinedCount,
                resolvedSummary.ifBlank { getString(R.string.pocketuni_notification_running) },
            )
        } else {
            getString(R.string.pocketuni_notification_running)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(
                android.R.drawable.ic_media_pause,
                getString(R.string.pocketuni_action_stop_all),
                stopPending,
            )
            .build()
    }

    private fun notifyTimeoutStopped() {
        val openIntent = Intent(Intent.ACTION_VIEW, Uri.parse("universitytoolbox://tool/$POCKETUNI_TOOL_ID"))
            .setPackage(packageName)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val openPending = PendingIntent.getActivity(
            this,
            REQ_TIMEOUT_OPEN,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, TIMEOUT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(getString(R.string.pocketuni_timeout_title))
            .setContentText(getString(R.string.pocketuni_timeout_desc))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .build()
        getSystemService(NotificationManager::class.java)?.notify(TIMEOUT_NOTIFICATION_ID, notification)
    }

    private fun ensureNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.pocketuni_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
            manager.createNotificationChannel(
                NotificationChannel(
                    TIMEOUT_CHANNEL_ID,
                    getString(R.string.pocketuni_timeout_channel_name),
                    NotificationManager.IMPORTANCE_HIGH,
                ),
            )
        }
    }

    companion object {
        const val ACTION_START = "io.github.onprs.universitytoolbox.pocketuni.GRAB_START"
        const val ACTION_STOP_ALL = "io.github.onprs.universitytoolbox.pocketuni.GRAB_STOP_ALL"
        const val ACTION_STOP_SERVICE = "io.github.onprs.universitytoolbox.pocketuni.GRAB_STOP"

        internal const val CHANNEL_ID = "pocketuni_grab_progress"
        internal const val TIMEOUT_CHANNEL_ID = "pocketuni_grab_timeout"
        internal const val NOTIFICATION_ID = 42_001
        internal const val TIMEOUT_NOTIFICATION_ID = 42_002
        private const val REQ_OPEN_APP = 4201
        private const val REQ_STOP_ALL = 4202
        private const val REQ_TIMEOUT_OPEN = 4203
        private const val TIMEOUT_SAVE_BUDGET_MS = 3_000L
    }
}

@Singleton
class AndroidPocketUniGrabForegroundServiceController @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : PocketUniGrabForegroundServiceController {
    override fun ensureRunning() {
        val intent = Intent(context, PocketUniGrabForegroundService::class.java)
            .setAction(PocketUniGrabForegroundService.ACTION_START)
        runCatching { ContextCompat.startForegroundService(context, intent) }
    }

    override fun stopIfIdle() {
        val intent = Intent(context, PocketUniGrabForegroundService::class.java)
            .setAction(PocketUniGrabForegroundService.ACTION_STOP_SERVICE)
        runCatching { context.stopService(intent) }
    }
}
