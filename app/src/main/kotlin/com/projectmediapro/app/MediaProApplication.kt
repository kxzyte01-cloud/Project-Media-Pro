package com.projectmediapro.app


import android.app.Application
import com.projectmediapro.app.di.AppContainer
import com.projectmediapro.app.qa.QaCrashBlackBox


/**
 * Application entry point holding manual dependency wiring in [AppContainer].
 * Construction is disk-I/O-free; repositories and engines own their own IO dispatchers.
 */
class MediaProApplication : Application() {


    lateinit var container: AppContainer
        private set


    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            QaCrashBlackBox.install(applicationContext, BuildConfig.VERSION_NAME)
        }
        container = AppContainer(applicationContext)
    }
}
