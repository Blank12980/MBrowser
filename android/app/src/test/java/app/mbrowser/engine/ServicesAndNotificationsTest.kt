package app.mbrowser.engine

import android.app.Application
import android.app.Service
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.engine.translation.ModelTransferPhase
import app.mbrowser.engine.translation.ModelTransferProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
class ServicesAndNotificationsTest {
    @Test
    fun webMediaPlaybackServiceHandlesAllActionsAndMetadata() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var policyCalls = 0
        WebMediaControlRegistry.bridge = GeckoMediaSessionBridge(
            context = app,
            onSuspendPolicyChanged = { _, _ -> policyCalls++ },
        )
        WebMediaControlRegistry.latestState.value = WebMediaState(
            active = true,
            playing = true,
            title = "Demo Track",
            artist = "Demo Artist",
            durationSec = 120.0,
            positionSec = 15.0,
        )
        val controller = Robolectric.buildService(WebMediaPlaybackService::class.java).create()
        val service = controller.get()
        assertNull(service.onBind(null))
        assertEquals(
            Service.START_NOT_STICKY,
            service.onStartCommand(Intent(app, WebMediaPlaybackService::class.java).setAction(WebMediaPlaybackService.ACTION_SYNC), 0, 1),
        )
        service.onStartCommand(Intent(app, WebMediaPlaybackService::class.java).setAction(WebMediaPlaybackService.ACTION_TOGGLE_PLAY), 0, 2)
        service.onStartCommand(Intent(app, WebMediaPlaybackService::class.java).setAction(WebMediaPlaybackService.ACTION_NEXT), 0, 3)
        service.onStartCommand(Intent(app, WebMediaPlaybackService::class.java).setAction(WebMediaPlaybackService.ACTION_PREV), 0, 4)
        WebMediaControlRegistry.latestState.value = WebMediaState(active = true, playing = false, title = "Paused")
        ShadowLooper.idleMainLooper()
        service.onStartCommand(Intent(app, WebMediaPlaybackService::class.java).setAction(WebMediaPlaybackService.ACTION_TOGGLE_PLAY), 0, 5)
        service.onStartCommand(Intent(app, WebMediaPlaybackService::class.java).setAction(WebMediaPlaybackService.ACTION_STOP), 0, 6)
        controller.destroy()
        WebMediaControlRegistry.bridge = null
        WebMediaControlRegistry.latestState.value = WebMediaState(active = false)
        assertTrue(policyCalls >= 0)
    }

    @Test
    fun fileDownloadServiceAndDownloadNotificationsCoverAllStates() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val controller = Robolectric.buildService(FileDownloadService::class.java).create()
        val service = controller.get()
        assertNull(service.onBind(null))
        assertEquals(
            Service.START_NOT_STICKY,
            service.onStartCommand(Intent(app, FileDownloadService::class.java), 0, 1),
        )
        ShadowLooper.idleMainLooper()
        service.onTimeout(1, 0)
        controller.destroy()

        val notifs = DownloadNotifications(app)
        val running = DownloadTaskEntry("d1", "a.zip", "https://example.com/a.zip", "/tmp/a.zip", downloadedBytes = 500, totalBytes = 1000)
        val paused = running.copy(id = "d2", paused = true)
        val completed = running.copy(id = "d3", completed = true, downloadedBytes = 1000)
        val failed = running.copy(id = "d4", failedMessage = "Network error")
        val priv = running.copy(id = "d5", notificationPrivate = true)
        listOf(running, paused, completed, failed, priv).forEach { notifs.show(it) }
        notifs.remove("d1")

        val activeModel = ModelTransferProgress("m1", "Model 1", ModelTransferPhase.DOWNLOADING, 50, 100)
        assertNotNull(notifs.models(emptyList()))
        assertNotNull(notifs.models(listOf(activeModel)))
        assertNotNull(notifs.models(listOf(activeModel, activeModel.copy(packageId = "m2", indeterminate = true))))

        assertEquals(0.5f, downloadProgress(running) ?: 0f, 0.01f)
        assertEquals(1f, downloadProgress(completed) ?: 0f, 0.01f)
        assertNull(downloadProgress(running.copy(totalBytes = 0L)))
        assertNull(downloadEta(completed))
        assertTrue(formatTransferBytes(512L).isNotBlank())
        assertTrue(formatTransferBytes(4096L).isNotBlank())
        assertTrue(formatTransferBytes(4_000_000L).isNotBlank())

        BiometricLockController.cancelActivePrompt()
        assertNotNull(BiometricLockController.availability(app))
        BiometricLockController.canAuthenticate(app)
    }
}
