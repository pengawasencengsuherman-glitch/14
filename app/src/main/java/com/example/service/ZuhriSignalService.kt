package com.example.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.example.ZuhriApp
import com.example.core.AppHealthMonitor

/**
 * Continuous specialUse Foreground Service (personal sideloaded APK) keeping all 10 orthogonal engines live 24/5
 * without Android 15+ 6-hour dataSync quota stops.
 */
class ZuhriSignalService : Service() {

    companion object {
        private const val TAG = "ZuhriSignalService"
        const val ACTION_START = "com.example.action.START_ZUHRI_24_5"
        const val ACTION_STOP = "com.example.action.STOP_ZUHRI_24_5"
        private const val WAKELOCK_TAG = "ZuhriXau:SignalFetch"
        private const val SHORT_WAKELOCK_TIMEOUT_MS = 30_000L
        private const val RESTART_REQUEST_CODE = 4205
        private const val HEARTBEAT_INTERVAL_MS = 15L * 60_000L

        @Volatile
        private var isManuallyStopped: Boolean = false

        fun cancelWatchdogAlarm(context: Context) {
            try {
                val restartIntent = Intent(context.applicationContext, BootRestartReceiver::class.java).apply {
                    action = BootRestartReceiver.ACTION_WATCHDOG_RESTART
                }
                val pending = PendingIntent.getBroadcast(
                    context.applicationContext,
                    RESTART_REQUEST_CODE,
                    restartIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                am.cancel(pending)
                pending.cancel()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to cancel watchdog restart alarm", e)
            }
        }

        fun start(context: Context) {
            isManuallyStopped = false
            AppHealthMonitor.setServiceEnabledMirror(true)
            val intent = Intent(context, ZuhriSignalService::class.java).apply {
                action = ACTION_START
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "OS restricted foreground service start", e)
            }
        }

        fun stop(context: Context) {
            isManuallyStopped = true
            AppHealthMonitor.setServiceEnabledMirror(false)
            cancelWatchdogAlarm(context)
            try {
                context.stopService(Intent(context, ZuhriSignalService::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "Failed to stop signal service", e)
            }
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (!isManuallyStopped) {
                        (application as ZuhriApp).repository.onNetworkReconnected()
                    }
                }
            }
            cm.registerNetworkCallback(req, cb)
            networkCallback = cb
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register network callback", e)
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to unregister network callback", e)
        }
    }

    /** Short timed wake lock strictly for initial active fetch rather than a continuous 6h hold. */
    private fun acquireShortWakeLock(timeoutMs: Long = SHORT_WAKELOCK_TIMEOUT_MS) {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG).apply {
                    setReferenceCounted(false)
                }
            }
            wakeLock?.acquire(timeoutMs)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to acquire short wake lock", e)
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to release wake lock", e)
        }
    }

    private fun scheduleWatchdogRestart(delayMs: Long = 5_000L) {
        try {
            val restartIntent = Intent(applicationContext, BootRestartReceiver::class.java).apply {
                action = BootRestartReceiver.ACTION_WATCHDOG_RESTART
            }
            val pending = PendingIntent.getBroadcast(
                applicationContext,
                RESTART_REQUEST_CODE,
                restartIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + delayMs,
                pending
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to schedule watchdog restart alarm", e)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as ZuhriApp
        if (intent?.action == ACTION_STOP) {
            isManuallyStopped = true
            AppHealthMonitor.setServiceEnabledMirror(false)
            cancelWatchdogAlarm(applicationContext)
            unregisterNetworkCallback()
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        if (!AppHealthMonitor.isServiceEnabledMirror() && intent?.action != ACTION_START) {
            isManuallyStopped = true
            cancelWatchdogAlarm(applicationContext)
            stopSelf()
            return START_NOT_STICKY
        }

        isManuallyStopped = false
        AppHealthMonitor.setServiceEnabledMirror(true)
        AppHealthMonitor.recordHeartbeat()
        val notif = app.notifier.buildStatusNotification(app.repository.snapshot.value)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    SignalNotifier.NOTIFICATION_ID_STATUS,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(SignalNotifier.NOTIFICATION_ID_STATUS, notif)
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Foreground service start blocked by security policy", e)
            stopSelf()
            return START_NOT_STICKY
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Foreground service start blocked by background restriction", e)
            stopSelf()
            return START_NOT_STICKY
        }

        acquireShortWakeLock()
        registerNetworkCallback()
        scheduleWatchdogRestart(delayMs = HEARTBEAT_INTERVAL_MS)
        app.repository.startEngineLoop()
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // Non-blocking check (never use runBlocking on Main Thread to prevent ANR)
        if (!isManuallyStopped && AppHealthMonitor.isServiceEnabledMirror()) {
            scheduleWatchdogRestart(delayMs = 5_000L)
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Defensive fallback if an OEM enforces a foreground service timeout
        releaseWakeLock()
        unregisterNetworkCallback()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
        if (!isManuallyStopped && AppHealthMonitor.isServiceEnabledMirror()) {
            scheduleWatchdogRestart(delayMs = HEARTBEAT_INTERVAL_MS)
            val app = application as? ZuhriApp
            app?.notifier?.notifyTradeMilestone(
                "Service Latar Belakang Dijeda Sistem",
                "Sistem Android menjeda service 24/5. Ketuk notifikasi ini untuk melanjutkan pemantauan penuh."
            )
        }
    }

    override fun onDestroy() {
        unregisterNetworkCallback()
        releaseWakeLock()
        if (!isManuallyStopped && AppHealthMonitor.isServiceEnabledMirror()) {
            scheduleWatchdogRestart(delayMs = 10_000L)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}