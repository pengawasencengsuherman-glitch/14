package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.ZuhriApp
import com.example.core.AppHealthMonitor
import com.example.data.local.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Automatically resumes the 24/5 signal service after device reboot, app update,
 * or watchdog alarm when monitoring is enabled by the user.
 */
class BootRestartReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "BootRestartReceiver"
        const val ACTION_WATCHDOG_RESTART = "com.example.action.WATCHDOG_RESTART"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != ACTION_WATCHDOG_RESTART
        ) return

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val store = (appContext as? ZuhriApp)?.settingsStore ?: SettingsStore(appContext)
                val enabled = store.configFlow.first().serviceEnabled
                AppHealthMonitor.setServiceEnabledMirror(enabled)
                if (enabled) {
                    if (action == ACTION_WATCHDOG_RESTART) {
                        AppHealthMonitor.recordAutoRestart()
                    } else {
                        AppHealthMonitor.recordHeartbeat()
                    }
                    ZuhriSignalService.start(appContext)
                } else {
                    ZuhriSignalService.cancelWatchdogAlarm(appContext)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Skipped FGS restart for action=$action due to OS restriction or error", e)
            } finally {
                pendingResult.finish()
            }
        }
    }
}