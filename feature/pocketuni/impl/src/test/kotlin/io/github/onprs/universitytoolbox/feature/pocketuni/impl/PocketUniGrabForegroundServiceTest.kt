package io.github.onprs.universitytoolbox.feature.pocketuni.impl

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabForegroundCoordinator
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabServiceStatus
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.service.PocketUniGrabForegroundService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class PocketUniGrabForegroundServiceTest {
    @Test
    fun `onTimeout stops all running grab tasks, posts alert notification, and stops self even after newer startId`() {
        val fakeCoordinator = FakeGrabForegroundCoordinator(activeTaskCount = 1)
        val controller = Robolectric.buildService(PocketUniGrabForegroundService::class.java)
        val service = controller.get()
        service.coordinatorOverride = fakeCoordinator
        controller.create().startCommand(0, 1)

        service.onTimeout(startId = 1, fgsType = 1)
        // 模拟超时清理窗口内又到达更新的 ACTION_START (startId = 2)
        val startIntent = Intent(
            ApplicationProvider.getApplicationContext(),
            PocketUniGrabForegroundService::class.java,
        ).setAction(PocketUniGrabForegroundService.ACTION_START)
        service.onStartCommand(startIntent, 0, 2)
        Shadows.shadowOf(service.mainLooper).idle()

        assertEquals(1, fakeCoordinator.stopAllCalls)
        assertTrue(fakeCoordinator.lastWasSystemTimeout)
        assertTrue(Shadows.shadowOf(service).isStoppedBySelf)

        val nm = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(NotificationManager::class.java)
        val shadowNm = Shadows.shadowOf(nm)
        assertTrue(
            shadowNm.allNotifications.any {
                it.channelId == PocketUniGrabForegroundService.TIMEOUT_CHANNEL_ID
            },
        )
    }

    @Test
    fun `action start stops service immediately when activeTaskCount already dropped to zero`() {
        val fakeCoordinator = FakeGrabForegroundCoordinator(activeTaskCount = 0)
        val startIntent = Intent(
            ApplicationProvider.getApplicationContext(),
            PocketUniGrabForegroundService::class.java,
        ).setAction(PocketUniGrabForegroundService.ACTION_START)

        val controller = Robolectric.buildService(PocketUniGrabForegroundService::class.java, startIntent)
        val service = controller.get()
        service.coordinatorOverride = fakeCoordinator
        controller.create().startCommand(0, 1)
        Shadows.shadowOf(service.mainLooper).idle()

        assertTrue(Shadows.shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `notification stop all action stops coordinator tasks and shuts down service`() {
        val fakeCoordinator = FakeGrabForegroundCoordinator(activeTaskCount = 1)
        val stopIntent = Intent(
            ApplicationProvider.getApplicationContext(),
            PocketUniGrabForegroundService::class.java,
        ).setAction(PocketUniGrabForegroundService.ACTION_STOP_ALL)

        val controller = Robolectric.buildService(PocketUniGrabForegroundService::class.java, stopIntent)
        val service = controller.get()
        service.coordinatorOverride = fakeCoordinator
        controller.create().startCommand(0, 2)
        Shadows.shadowOf(service.mainLooper).idle()

        assertEquals(1, fakeCoordinator.stopAllCalls)
        assertTrue(Shadows.shadowOf(service).isStoppedBySelf)
    }

    private class FakeGrabForegroundCoordinator(activeTaskCount: Int) : PocketUniGrabForegroundCoordinator {
        var stopAllCalls: Int = 0
        var lastWasSystemTimeout: Boolean = false
        override val serviceStatus: StateFlow<PocketUniGrabServiceStatus> = MutableStateFlow(
            PocketUniGrabServiceStatus(
                activeTaskCount = activeTaskCount,
                primaryTaskTitle = "学术讲座",
                joinedCount = 0,
                attemptsCount = 3,
                latestSummary = "等待触发",
            ),
        )

        override suspend fun stopAllTasks(reason: String, isSystemTimeout: Boolean) {
            stopAllCalls++
            lastWasSystemTimeout = isSystemTimeout
        }
    }
}
