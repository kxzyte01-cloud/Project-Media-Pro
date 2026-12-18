package com.projectmediapro.app

import android.app.Application
import com.projectmediapro.app.data.OrphanedTempFileCleaner
import com.projectmediapro.app.di.AppContainer
import com.projectmediapro.app.export.ExportForegroundService
import com.projectmediapro.app.qa.QaCrashBlackBox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Application entry point holding manual dependency wiring in [AppContainer].
 * Construction is disk-I/O-free; repositories, engines, and the startup temp-file
 * sweep run on their own IO dispatchers.
 */
class MediaProApplication : Application() {

    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            QaCrashBlackBox.install(applicationContext, BuildConfig.VERSION_NAME)
        }
        container = AppContainer(applicationContext)
        appScope.launch {
            runCatching {
                OrphanedTempFileCleaner.clean(
                    cacheDir = applicationContext.cacheDir,
                    filesDir = applicationContext.filesDir,
                    isExportActive = {
                        container.exportForegroundController.isActive || ExportForegroundService.isActive
                    },
                )
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::container.isInitialized) {
            container.onTrimMemory(level)
        }
    }
}
