package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyForegroundCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyServiceStatus
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.service.ChaoxingStudyForegroundService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class ChaoxingStudyForegroundServiceTest {

    @Test
    fun `service does not self-stop on initial zero count and stops cleanly after active plan finishes`() {
        val fakeCoordinator = FakeForegroundCoordinator(StudyServiceStatus(activePlanCount = 0))
        val controller = Robolectric.buildService(ChaoxingStudyForegroundService::class.java)
        val service = controller.get()
        service.coordinatorOverride = fakeCoordinator
        controller.create()

        val shadowService = Shadows.shadowOf(service)
        assertFalse(shadowService.isStoppedBySelf)

        fakeCoordinator.statusFlow.value = StudyServiceStatus(
            activePlanCount = 1,
            activeCourseTitle = "高等数学",
            activeTaskTitle = "1.1 极限",
            completedTasks = 1,
            totalTasks = 3,
        )
        assertFalse(shadowService.isStoppedBySelf)

        fakeCoordinator.statusFlow.value = StudyServiceStatus(activePlanCount = 0)
        assertTrue(shadowService.isStoppedBySelf)
        controller.destroy()
    }

    @Test
    fun `onTimeout pauses active plans posts high-importance resume notification and stops service`() {
        val fakeCoordinator = FakeForegroundCoordinator(
            StudyServiceStatus(
                activePlanCount = 1,
                activeCourseTitle = "线性代数",
                activeTaskTitle = "矩阵乘法",
                completedTasks = 0,
                totalTasks = 2,
            ),
        )
        val controller = Robolectric.buildService(ChaoxingStudyForegroundService::class.java)
        val service = controller.get()
        service.coordinatorOverride = fakeCoordinator
        controller.create()

        service.onTimeout(TIMEOUT_START_ID, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

        assertEquals(1, fakeCoordinator.pauseAllCalls)
        assertTrue(fakeCoordinator.lastSystemTimeoutFlag)
        assertTrue(Shadows.shadowOf(service).isStoppedBySelf)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val nm = context.getSystemService(NotificationManager::class.java)
        val shadowNm = Shadows.shadowOf(nm)
        val timeoutNotif = shadowNm.getNotification(ChaoxingStudyForegroundService.TIMEOUT_NOTIFICATION_ID)
        assertNotNull(timeoutNotif)
        assertEquals(ChaoxingStudyForegroundService.TIMEOUT_CHANNEL_ID, timeoutNotif.channelId)
        controller.destroy()
    }

    @Test
    fun `ACTION_START resets stoppingManaged after ACTION_PAUSE_ALL so later onTimeout still stops service`() {
        val fakeCoordinator = FakeForegroundCoordinator(StudyServiceStatus(activePlanCount = 1))
        val controller = Robolectric.buildService(ChaoxingStudyForegroundService::class.java)
        val service = controller.get()
        service.coordinatorOverride = fakeCoordinator
        controller.create()

        service.onStartCommand(
            Intent(ChaoxingStudyForegroundService.ACTION_PAUSE_ALL),
            0,
            PAUSE_START_ID,
        )
        assertEquals(1, fakeCoordinator.pauseAllCalls)

        // 复用同一 Service 实例重启学习计划
        fakeCoordinator.statusFlow.value = StudyServiceStatus(activePlanCount = 1)
        service.onStartCommand(
            Intent(ChaoxingStudyForegroundService.ACTION_START),
            0,
            RESUME_START_ID,
        )

        service.onTimeout(TIMEOUT_START_ID, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        assertEquals(2, fakeCoordinator.pauseAllCalls)
        assertTrue(fakeCoordinator.lastSystemTimeoutFlag)
        assertTrue(Shadows.shadowOf(service).isStoppedBySelf)
        controller.destroy()
    }

    private class FakeForegroundCoordinator(initial: StudyServiceStatus) : StudyForegroundCoordinator {
        val statusFlow = MutableStateFlow(initial)
        override val serviceStatus: StateFlow<StudyServiceStatus> = statusFlow.asStateFlow()

        var pauseAllCalls: Int = 0
        var lastSystemTimeoutFlag: Boolean = false

        override suspend fun pauseAllPlans(reason: String, isSystemTimeout: Boolean) {
            pauseAllCalls++
            lastSystemTimeoutFlag = isSystemTimeout
            statusFlow.value = StudyServiceStatus(
                activePlanCount = 0,
                pausedBySystemTimeout = isSystemTimeout,
            )
        }
    }

    private companion object {
        const val PAUSE_START_ID = 5
        const val RESUME_START_ID = 6
        const val TIMEOUT_START_ID = 7
    }
}
