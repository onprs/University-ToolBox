package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.service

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
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.api.CHAOXING_STUDY_TOOL_ID
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.R
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyForegroundCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyForegroundServiceController
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyPlanCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyServiceStatus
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
internal interface ChaoxingStudyServiceEntryPoint {
    fun coordinator(): StudyPlanCoordinator
}

/**
 * 按需启动的学习通后台学习前台服务：
 * - 仅存在运行中学习计划时保活，全部完成或暂停后立即退出，遵守零后台常驻原则；
 * - 完整适配 Android 15/16 (`targetSdk = 36`) `dataSync` 前台服务 `onTimeout` 回调，
 *   超时瞬间在 `NonCancellable` 限时窗口内落盘断点检查点并经独立高优先级渠道发送恢复通知。
 */
class ChaoxingStudyForegroundService : Service() {

    internal var coordinatorOverride: StudyForegroundCoordinator? = null

    private val coordinator: StudyForegroundCoordinator by lazy(LazyThreadSafetyMode.NONE) {
        coordinatorOverride ?: EntryPointAccessors.fromApplication(
            applicationContext,
            ChaoxingStudyServiceEntryPoint::class.java,
        ).coordinator()
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var sawActivePlan: Boolean = false

    @Volatile
    private var stoppingManaged: Boolean = false

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannels()
        val initialStatus = coordinator.serviceStatus.value
        sawActivePlan = initialStatus.activePlanCount > 0
        startForegroundCompat(buildNotification(initialStatus))
        serviceScope.launch {
            coordinator.serviceStatus.collectLatest { status ->
                if (status.activePlanCount > 0) {
                    sawActivePlan = true
                    val manager = getSystemService(NotificationManager::class.java)
                    manager?.notify(NOTIFICATION_ID, buildNotification(status))
                } else if (sawActivePlan && !stoppingManaged) {
                    stopSelf()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE_ALL -> {
                stoppingManaged = true
                serviceScope.launch {
                    withContext(NonCancellable) {
                        try {
                            coordinator.pauseAllPlans(reason = "已从通知栏暂停全部学习计划")
                        } finally {
                            stopSelf(startId)
                        }
                    }
                }
            }

            ACTION_STOP_SERVICE -> {
                stopSelf(startId)
            }

            else -> {
                stoppingManaged = false
                val status = coordinator.serviceStatus.value
                sawActivePlan = sawActivePlan || status.activePlanCount > 0
                startForegroundCompat(buildNotification(status))
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        if (stoppingManaged) return
        stoppingManaged = true
        serviceScope.launch {
            withContext(NonCancellable) {
                try {
                    withTimeoutOrNull(TIMEOUT_SAVE_BUDGET_MS) {
                        coordinator.pauseAllPlans(
                            reason = "已达系统后台单次运行时长上限，已保存断点",
                            isSystemTimeout = true,
                        )
                    }
                } finally {
                    notifyTimeoutResume()
                    stopSelf(startId)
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

    private fun buildNotification(status: StudyServiceStatus): Notification {
        val openIntent = Intent(Intent.ACTION_VIEW, Uri.parse("universitytoolbox://tool/$CHAOXING_STUDY_TOOL_ID"))
            .setPackage(packageName)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val openPending = PendingIntent.getActivity(
            this,
            REQ_OPEN_APP,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val pauseIntent = Intent(this, ChaoxingStudyForegroundService::class.java).setAction(ACTION_PAUSE_ALL)
        val pausePending = PendingIntent.getService(
            this,
            REQ_PAUSE_ALL,
            pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = status.activeCourseTitle.ifBlank { getString(R.string.chaoxing_study_notification_title) }
        val content = if (status.totalTasks > 0) {
            getString(
                R.string.chaoxing_study_notification_progress,
                status.completedTasks,
                status.totalTasks,
                status.activeTaskTitle,
            )
        } else {
            getString(R.string.chaoxing_study_notification_running)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .setProgress(status.totalTasks.coerceAtLeast(1), status.completedTasks, status.totalTasks <= 0)
            .addAction(
                android.R.drawable.ic_media_pause,
                getString(R.string.chaoxing_study_action_pause),
                pausePending,
            )
            .build()
    }

    private fun notifyTimeoutResume() {
        val openIntent = Intent(Intent.ACTION_VIEW, Uri.parse("universitytoolbox://tool/$CHAOXING_STUDY_TOOL_ID"))
            .setPackage(packageName)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val openPending = PendingIntent.getActivity(
            this,
            REQ_TIMEOUT_RESUME,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, TIMEOUT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(getString(R.string.chaoxing_study_timeout_title))
            .setContentText(getString(R.string.chaoxing_study_timeout_desc))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .build()
        getSystemService(NotificationManager::class.java)?.notify(TIMEOUT_NOTIFICATION_ID, notification)
    }

    private fun ensureNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            val progressChannel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.chaoxing_study_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            )
            val timeoutChannel = NotificationChannel(
                TIMEOUT_CHANNEL_ID,
                getString(R.string.chaoxing_study_timeout_channel_name),
                NotificationManager.IMPORTANCE_HIGH,
            )
            manager.createNotificationChannel(progressChannel)
            manager.createNotificationChannel(timeoutChannel)
        }
    }

    companion object {
        const val ACTION_START = "io.github.onprs.universitytoolbox.chaoxingstudy.START"
        const val ACTION_PAUSE_ALL = "io.github.onprs.universitytoolbox.chaoxingstudy.PAUSE_ALL"
        const val ACTION_STOP_SERVICE = "io.github.onprs.universitytoolbox.chaoxingstudy.STOP"

        internal const val CHANNEL_ID = "chaoxing_study_progress"
        internal const val TIMEOUT_CHANNEL_ID = "chaoxing_study_timeout"
        internal const val NOTIFICATION_ID = 41_001
        internal const val TIMEOUT_NOTIFICATION_ID = 41_002
        private const val REQ_OPEN_APP = 4101
        private const val REQ_PAUSE_ALL = 4102
        private const val REQ_TIMEOUT_RESUME = 4103
        private const val TIMEOUT_SAVE_BUDGET_MS = 3_000L
    }
}

@Singleton
class AndroidStudyForegroundServiceController @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : StudyForegroundServiceController {
    override fun ensureRunning() {
        val intent = Intent(context, ChaoxingStudyForegroundService::class.java)
            .setAction(ChaoxingStudyForegroundService.ACTION_START)
        runCatching { ContextCompat.startForegroundService(context, intent) }
    }

    override fun stopIfIdle() {
        val intent = Intent(context, ChaoxingStudyForegroundService::class.java)
            .setAction(ChaoxingStudyForegroundService.ACTION_STOP_SERVICE)
        runCatching { context.stopService(intent) }
    }
}
