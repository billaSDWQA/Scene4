package com.omarea.vtools.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.omarea.library.hardware.A55PerformanceController
import com.omarea.library.shell.CpuFrequencyUtils
import com.omarea.vtools.R

private object A55ControllerLock {
    val lock = Any()
}

/**
 * Keeps the A55 adaptive policy alive while the user has selected a mode.
 * The original kernel thermal framework is never disabled or modified.
 */
class A55PerformanceService : Service() {
    private var worker: HandlerThread? = null
    private var handler: Handler? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var stopStartId = 0
    private lateinit var controller: A55PerformanceController
    @Volatile private var mode = A55PerformanceController.Mode.POWER_SAVE
    @Volatile private var running = false
    @Volatile private var lastStartId = 0

    override fun onCreate() {
        super.onCreate()
        controller = A55PerformanceController(applicationContext)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_STOP) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_ENABLED, false).commit()
            running = false
            stopStartId = startId
            startForeground(NOTIFICATION_ID, notification("正在還原啟動前硬體參數…"))
            ensureWorker()
            handler?.removeCallbacks(tick)
            handler?.removeCallbacks(restoreTask)
            handler?.post(restoreTask)
            return START_NOT_STICKY
        }

        val preferences = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!preferences.getBoolean(KEY_ENABLED, false)) {
            // Migration safety: an older sticky service may restart without the
            // explicit enabled flag. Restore its old baseline before exiting.
            running = false
            stopStartId = startId
            startForeground(NOTIFICATION_ID, notification("Restoring previous A55 controller state…"))
            ensureWorker()
            handler?.removeCallbacks(tick)
            handler?.removeCallbacks(restoreTask)
            handler?.post(restoreTask)
            return START_NOT_STICKY
        }
        val requested = intent?.getStringExtra(EXTRA_MODE)
        val persisted = preferences.getString(KEY_MODE, MODE_POWER_SAVE)
        mode = when (requested ?: persisted) {
            MODE_BALANCED -> A55PerformanceController.Mode.BALANCED
            MODE_PERFORMANCE -> A55PerformanceController.Mode.PERFORMANCE
            MODE_AGGRESSIVE -> A55PerformanceController.Mode.AGGRESSIVE
            else -> A55PerformanceController.Mode.POWER_SAVE
        }
        startForeground(NOTIFICATION_ID, notification("Starting A55 controller…"))
        if (!running) {
            running = true
            ensureWorker()
            handler?.removeCallbacks(restoreTask)
            handler?.post(tick)
        }
        return START_STICKY
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            if (!getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)) {
                running = false
                handler?.removeCallbacks(this)
                return
            }
            try {
                val result = synchronized(A55ControllerLock.lock) {
                    controller.applyMode(mode)
                }
                val temp = result.hottestC?.let { String.format(java.util.Locale.US, "%.1f°C", it) } ?: "N/A"
                val load = result.cpuLoad?.let { String.format(java.util.Locale.US, "%.0f%%", it) } ?: "N/A"
                val cpuUtils = CpuFrequencyUtils()
                val cpuFreq = cpuUtils.clusterInfo.indices.joinToString(" / ") {
                    cpuUtils.getCurrentFrequency(it).trim().ifBlank { "?" }
                }
                val gpuLoad = result.gpuLoad?.let { "$it%" } ?: "N/A"
                val text = "${result.message} · CPU $load · $cpuFreq kHz · GPU $gpuLoad @ ${result.gpuFrequency} · thermal $temp · ${result.memorySummary}"
                val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.notify(NOTIFICATION_ID, notification(text))
                getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_STATUS, text)
                    .putString(KEY_MODE, when (mode) {
                        A55PerformanceController.Mode.POWER_SAVE -> MODE_POWER_SAVE
                        A55PerformanceController.Mode.BALANCED -> MODE_BALANCED
                        A55PerformanceController.Mode.PERFORMANCE -> MODE_PERFORMANCE
                        A55PerformanceController.Mode.AGGRESSIVE -> MODE_AGGRESSIVE
                    })
                    .apply()
                if (!result.ok) {
                    // A failed write/read-back must not be retried as a fresh tuning
                    // cycle. Stop applying profiles and retry restoration instead.
                    getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putBoolean(KEY_ENABLED, false).commit()
                    running = false
                    stopStartId = lastStartId
                    handler?.removeCallbacks(this)
                    handler?.post(restoreTask)
                    return
                }
            } catch (ex: Exception) {
                getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_ENABLED, false).commit()
                running = false
                stopStartId = lastStartId
                val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.notify(NOTIFICATION_ID, notification("Controller error: ${ex.javaClass.simpleName}; restoring original settings"))
                handler?.removeCallbacks(this)
                handler?.post(restoreTask)
                return
            }
            handler?.postDelayed(this, INTERVAL_MS)
        }
    }

    private fun ensureWorker() {
        if (worker == null || handler == null) {
            worker = HandlerThread("Scene4-A55-Controller").also { it.start() }
            handler = Handler(worker!!.looper)
        }
    }

    private val restoreTask = object : Runnable {
        override fun run() {
            val restored = try {
                synchronized(A55ControllerLock.lock) {
                    controller.restoreBaseline()
                }
            } catch (_: Exception) { false }
            if (restored) {
                getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_STATUS, "已停止；啟動前 CPU/GPU 參數已還原")
                    .putBoolean(KEY_ENABLED, false)
                    .remove(KEY_MODE)
                    .apply()
                mainHandler.post {
                    stopForeground(true)
                    stopSelf(stopStartId)
                }
            } else {
                val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.notify(NOTIFICATION_ID, notification("還原尚未完成；保留服務並於 3 秒後重試"))
                handler?.postDelayed(this, RESTORE_RETRY_MS)
            }
        }
    }

    private fun notification(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.linux)
            .setContentTitle("Scene4 · A55 Adaptive")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "A55 Adaptive Control", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        running = false
        handler?.removeCallbacksAndMessages(null)
        worker?.quitSafely()
        // Persisted baseline remains available if Android kills the process.
        // On normal explicit stop, ACTION_STOP restores it before stopping.
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.omarea.vtools.action.A55_STOP"
        const val EXTRA_MODE = "a55_mode"
        const val MODE_POWER_SAVE = "power_save"
        const val MODE_BALANCED = "balanced"
        const val MODE_PERFORMANCE = "performance"
        const val MODE_AGGRESSIVE = "aggressive"
        private const val CHANNEL_ID = "scene4_a55_adaptive"
        private const val NOTIFICATION_ID = 5504
        private const val INTERVAL_MS = 2500L
        private const val RESTORE_RETRY_MS = 3000L
        const val PREFS = "a55_adaptive_service"
        const val KEY_STATUS = "status"
        const val KEY_MODE = "mode"
        const val KEY_ENABLED = "enabled"

        fun start(context: Context, mode: A55PerformanceController.Mode) {
            val value = when (mode) {
                A55PerformanceController.Mode.POWER_SAVE -> MODE_POWER_SAVE
                A55PerformanceController.Mode.BALANCED -> MODE_BALANCED
                A55PerformanceController.Mode.PERFORMANCE -> MODE_PERFORMANCE
                A55PerformanceController.Mode.AGGRESSIVE -> MODE_AGGRESSIVE
            }
            val app = context.applicationContext
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_ENABLED, true)
                .putString(KEY_MODE, value)
                .commit()
            val intent = Intent(app, A55PerformanceService::class.java)
                .putExtra(EXTRA_MODE, value)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) app.startForegroundService(intent)
            else app.startService(intent)
        }

        fun start(context: Context, aggressive: Boolean) {
            start(context, if (aggressive) A55PerformanceController.Mode.AGGRESSIVE
                else A55PerformanceController.Mode.POWER_SAVE)
        }

        /** Stop the adaptive writer and synchronously restore its saved baseline. */
        fun stopAndRestore(context: Context): Boolean {
            val app = context.applicationContext
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_ENABLED, false).commit()
            val restored = synchronized(A55ControllerLock.lock) {
                A55PerformanceController(app).restoreBaseline()
            }
            if (!restored) {
                // Keep a retrying restore worker alive; never hand the same nodes
                // to the static Scene writer while rollback is incomplete.
                val retryIntent = Intent(app, A55PerformanceService::class.java).setAction(ACTION_STOP)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) app.startForegroundService(retryIntent)
                else app.startService(retryIntent)
                return false
            }
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_STATUS, "Adaptive controller stopped; baseline restored")
                .remove(KEY_MODE).apply()
            app.stopService(Intent(app, A55PerformanceService::class.java))
            return true
        }

        fun stop(context: Context) {
            stopAndRestore(context)
        }
    }
}
