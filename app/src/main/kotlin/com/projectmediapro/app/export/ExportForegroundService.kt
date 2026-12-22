package com.projectmediapro.app.export

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.projectmediapro.app.MainActivity
import com.projectmediapro.app.R

interface ExportForegroundController {
    val isActive: Boolean get() = false
    fun start()
    fun updateProgress(percent: Int)
    fun stop()
    fun setOnTimeoutListener(listener: (() -> Unit)?) = Unit
}

object NoOpExportForegroundController : ExportForegroundController {
    override fun start() = Unit
    override fun updateProgress(percent: Int) = Unit
    override fun stop() = Unit
}

class AndroidExportForegroundController(
    context: Context,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val dispatchIntent: ((Context, Intent, Boolean) -> Unit)? = null,
) : ExportForegroundController {

    private val appContext = context.applicationContext
    private val lock = Any()
    private var active = false
    override val isActive: Boolean
        get() = synchronized(lock) { active }
    private var sessionId = 0L
    private var lastDispatchedPercent = -1
    private var lastDispatchedAtMs = 0L
    @Volatile
    private var onTimeoutListener: (() -> Unit)? = null

    override fun setOnTimeoutListener(listener: (() -> Unit)?) {
        onTimeoutListener = listener
    }

    internal fun handleServiceTimeout() {
        val wasActive = synchronized(lock) {
            val prev = active
            active = false
            lastDispatchedPercent = -1
            prev
        }
        if (wasActive) {
            onTimeoutListener?.invoke()
        }
    }

    override fun start() {
        val currentSession: Long
        synchronized(lock) {
            active = true
            sessionId += 1L
            currentSession = sessionId
            lastDispatchedPercent = 0
            lastDispatchedAtMs = clockMs()
        }
        ExportForegroundService.setTimeoutCallback { handleServiceTimeout() }
        val intent = Intent(appContext, ExportForegroundService::class.java).apply {
            action = ExportForegroundService.ACTION_START
            putExtra(ExportForegroundService.EXTRA_PROGRESS, 0)
            putExtra(ExportForegroundService.EXTRA_SESSION_ID, currentSession)
        }
        send(intent, foreground = true)
    }

    override fun updateProgress(percent: Int) {
        val clamped = percent.coerceIn(0, 99)
        // Labeled returns inside the inline synchronized lambda keep the non-local-return
        // discipline (bare `return` out of inline lambdas is what D8 $NON_LOCAL_RETURN$ flags).
        val sessionOrNull: Long? = synchronized(lock) {
            if (!active) return@synchronized null
            val now = clockMs()
            if (!shouldDispatchProgressUpdate(lastDispatchedPercent, clamped, lastDispatchedAtMs, now)) {
                return@synchronized null
            }
            lastDispatchedPercent = clamped
            lastDispatchedAtMs = now
            sessionId
        }
        val currentSession = sessionOrNull ?: return
        val intent = Intent(appContext, ExportForegroundService::class.java).apply {
            action = ExportForegroundService.ACTION_PROGRESS
            putExtra(ExportForegroundService.EXTRA_PROGRESS, clamped)
            putExtra(ExportForegroundService.EXTRA_SESSION_ID, currentSession)
        }
        send(intent, foreground = false)
    }

    override fun stop() {
        ExportForegroundService.setTimeoutCallback(null)
        val sessionOrNull: Long? = synchronized(lock) {
            if (!active) return@synchronized null
            active = false
            lastDispatchedPercent = -1
            sessionId
        }
        val currentSession = sessionOrNull ?: return
        val intent = Intent(appContext, ExportForegroundService::class.java).apply {
            action = ExportForegroundService.ACTION_STOP
            putExtra(ExportForegroundService.EXTRA_SESSION_ID, currentSession)
        }
        send(intent, foreground = false)
    }

    private fun send(intent: Intent, foreground: Boolean) {
        val custom = dispatchIntent
        if (custom != null) {
            custom(appContext, intent, foreground)
            return
        }
        try {
            if (foreground) {
                ContextCompat.startForegroundService(appContext, intent)
            } else {
                appContext.startService(intent)
            }
        } catch (_: IllegalStateException) {
            if (!foreground && intent.action == ExportForegroundService.ACTION_STOP) {
                runCatching { appContext.stopService(Intent(appContext, ExportForegroundService::class.java)) }
            }
        } catch (_: SecurityException) {
            if (!foreground && intent.action == ExportForegroundService.ACTION_STOP) {
                runCatching { appContext.stopService(Intent(appContext, ExportForegroundService::class.java)) }
            }
        }
    }

    internal companion object {
        const val MIN_UPDATE_INTERVAL_MS = 400L
        const val MIN_PROGRESS_STEP = 2

        fun shouldDispatchProgressUpdate(
            previousPercent: Int,
            nextPercent: Int,
            previousMs: Long,
            nowMs: Long,
        ): Boolean {
            if (previousPercent < 0) return true
            if (nextPercent - previousPercent >= MIN_PROGRESS_STEP) return true
            return (nowMs - previousMs) >= MIN_UPDATE_INTERVAL_MS && nextPercent != previousPercent
        }
    }
}

class ExportForegroundService : Service() {

    private var isForegroundActive = false
    private var activeSessionId = -1L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val intentSession = intent?.getLongExtra(EXTRA_SESSION_ID, -1L) ?: -1L
        when (intent?.action) {
            ACTION_STOP -> {
                if (intentSession < 0L || activeSessionId < 0L || intentSession == activeSessionId) {
                    if (!isForegroundActive) {
                        // Satisfy Android 8+ startForegroundService() contract even if STOP arrives first.
                        ensureChannel()
                        startAsForeground(buildNotification(0))
                    }
                    activeSessionId = -1L
                    stopForegroundSafely()
                    stopSelfResult(startId)
                }
                return START_NOT_STICKY
            }
            ACTION_PROGRESS -> {
                if (!isForegroundActive || (intentSession >= 0L && intentSession != activeSessionId)) {
                    return START_NOT_STICKY
                }
                val percent = intent.getIntExtra(EXTRA_PROGRESS, 0).coerceIn(0, 99)
                ensureChannel()
                startAsForeground(buildNotification(percent))
            }
            else -> {
                val percent = intent?.getIntExtra(EXTRA_PROGRESS, 0)?.coerceIn(0, 99) ?: 0
                activeSessionId = intentSession
                ensureChannel()
                startAsForeground(buildNotification(percent))
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        activeSessionId = -1L
        stopForegroundSafely()
        notifyTimeout()
        stopSelf(startId)
    }

    override fun onDestroy() {
        isForegroundActive = false
        isActive = false
        activeSessionId = -1L
        super.onDestroy()
    }

    private fun startAsForeground(notification: Notification) {
        val fgsType = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            else -> 0
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            isForegroundActive = true
            isActive = true
        } catch (_: IllegalStateException) {
            isForegroundActive = false
            isActive = false
            stopSelf()
        } catch (_: SecurityException) {
            isForegroundActive = false
            isActive = false
            stopSelf()
        }
    }

    private fun stopForegroundSafely() {
        isForegroundActive = false
        isActive = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.export_fgs_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.export_fgs_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(percent: Int): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_export)
            .setContentTitle(getString(R.string.export_fgs_title))
            .setContentText(getString(R.string.export_fgs_progress, percent))
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(100, percent, false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()
    }

    companion object {
        @Volatile
        var isActive: Boolean = false
            private set

        @Volatile
        private var timeoutCallback: (() -> Unit)? = null

        internal fun setTimeoutCallback(callback: (() -> Unit)?) {
            timeoutCallback = callback
        }

        internal fun notifyTimeout() {
            val callback = timeoutCallback
            timeoutCallback = null
            callback?.invoke()
        }

        const val ACTION_START = "com.projectmediapro.app.export.ACTION_START"
        const val ACTION_PROGRESS = "com.projectmediapro.app.export.ACTION_PROGRESS"
        const val ACTION_STOP = "com.projectmediapro.app.export.ACTION_STOP"
        const val EXTRA_PROGRESS = "extra_progress"
        const val EXTRA_SESSION_ID = "extra_session_id"
        private const val CHANNEL_ID = "export_progress"
        private const val NOTIFICATION_ID = 4201
    }
}
