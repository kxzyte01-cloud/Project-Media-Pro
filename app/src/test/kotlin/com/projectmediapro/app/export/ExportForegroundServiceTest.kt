package com.projectmediapro.app.export

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportForegroundServiceTest {

    @Test
    fun shouldDispatchProgressUpdate_throttlesSmallRapidChangesAndAllowsMilestones() {
        assertTrue(AndroidExportForegroundController.shouldDispatchProgressUpdate(-1, 0, 0L, 0L))
        assertFalse(AndroidExportForegroundController.shouldDispatchProgressUpdate(10, 11, 1_000L, 1_200L))
        assertTrue(AndroidExportForegroundController.shouldDispatchProgressUpdate(10, 12, 1_000L, 1_050L))
        assertTrue(AndroidExportForegroundController.shouldDispatchProgressUpdate(10, 11, 1_000L, 1_450L))
        assertFalse(AndroidExportForegroundController.shouldDispatchProgressUpdate(10, 10, 1_000L, 2_000L))
    }

    @Test
    fun noOpController_acceptsFullLifecycleWithoutSideEffects() {
        NoOpExportForegroundController.start()
        NoOpExportForegroundController.updateProgress(50)
        NoOpExportForegroundController.stop()
    }
}
