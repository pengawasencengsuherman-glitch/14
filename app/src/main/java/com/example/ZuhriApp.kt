package com.example

import android.app.Application
import com.example.core.AppHealthMonitor
import com.example.data.FreeMarketClient
import com.example.data.ZuhriRepository
import com.example.data.local.SettingsStore
import com.example.data.local.VaultDatabase
import com.example.service.SignalNotifier
import java.io.File

class ZuhriApp : Application() {
    lateinit var notifier: SignalNotifier
        private set
    lateinit var database: VaultDatabase
        private set
    lateinit var settingsStore: SettingsStore
        private set
    lateinit var marketClient: FreeMarketClient
        private set
    lateinit var repository: ZuhriRepository
        private set

    override fun onCreate() {
        super.onCreate()
        AppHealthMonitor.installCrashHandler(filesDir)
        val cacheExports = File(cacheDir, "exports")
        val filesExports = File(filesDir, "exports")
        Thread({
            val pruned = AppHealthMonitor.pruneStaleExportFiles(listOf(cacheExports, filesExports))
            if (pruned > 0) {
                AppHealthMonitor.recordMaintenance(pruned)
            }
        }, "goldnote-startup-prune").apply {
            isDaemon = true
            start()
        }
        notifier = SignalNotifier(this)
        database = VaultDatabase.getInstance(this)
        settingsStore = SettingsStore(this)
        marketClient = FreeMarketClient()
        repository = ZuhriRepository(marketClient, database, settingsStore, notifier, cacheDir = filesDir, exportCacheDir = cacheDir)
    }
}
