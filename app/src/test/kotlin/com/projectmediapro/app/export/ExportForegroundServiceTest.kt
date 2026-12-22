package com.projectmediapro.app.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportForegroundServiceTest {

    @Test
    fun shouldDispatchProgressUpdate_throttlesSmallRapidChangesAndAllowsMilestones() {
        assertTrue(AndroidExportForegroundController.shouldDispatchProgressUpdate(-1, 0, 0L, 0L))
        assertFalse(AndroidExportForegroundController.shouldDispatchProgressUpdate(10, 11, 1_000L, 1_200L))
        assertFalse(
            AndroidExportForegroundController.shouldDispatchProgressUpdate(
                previousPercent = 10,
                nextPercent = 11,
                previousMs = 1_000L,
                nowMs = 1_000L + AndroidExportForegroundController.MIN_UPDATE_INTERVAL_MS - 1L,
            ),
        )
        assertTrue(
            AndroidExportForegroundController.shouldDispatchProgressUpdate(
                previousPercent = 10,
                nextPercent = 11,
                previousMs = 1_000L,
                nowMs = 1_000L + AndroidExportForegroundController.MIN_UPDATE_INTERVAL_MS,
            ),
        )
        assertTrue(
            AndroidExportForegroundController.shouldDispatchProgressUpdate(
                previousPercent = 10,
                nextPercent = 10 + AndroidExportForegroundController.MIN_PROGRESS_STEP,
                previousMs = 1_000L,
                nowMs = 1_050L,
            ),
        )
        assertFalse(AndroidExportForegroundController.shouldDispatchProgressUpdate(10, 10, 1_000L, 2_000L))
    }

    @Test
    fun serviceTimeoutCallback_firesOnceAndClearsOnNotifyOrReset() {
        var timeoutCount = 0
        try {
            ExportForegroundService.setTimeoutCallback { timeoutCount += 1 }
            ExportForegroundService.notifyTimeout()
            assertEquals(1, timeoutCount)

            // Second timeout without re-registering must be a no-op
            ExportForegroundService.notifyTimeout()
            assertEquals(1, timeoutCount)

            // Clearing callback before timeout prevents invocation
            ExportForegroundService.setTimeoutCallback { timeoutCount += 1 }
            ExportForegroundService.setTimeoutCallback(null)
            ExportForegroundService.notifyTimeout()
            assertEquals(1, timeoutCount)
        } finally {
            ExportForegroundService.setTimeoutCallback(null)
        }
    }

    @Test
    fun noOpController_staysInactiveAcrossFullLifecycle() {
        var timeoutFired = false
        assertFalse(NoOpExportForegroundController.isActive)
        assertFalse(ExportForegroundService.isActive)
        NoOpExportForegroundController.setOnTimeoutListener { timeoutFired = true }
        NoOpExportForegroundController.start()
        assertFalse(NoOpExportForegroundController.isActive)
        NoOpExportForegroundController.updateProgress(50)
        assertFalse(NoOpExportForegroundController.isActive)
        NoOpExportForegroundController.stop()
        assertFalse(NoOpExportForegroundController.isActive)
        assertFalse(timeoutFired)
    }
}
