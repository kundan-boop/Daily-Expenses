package com.example

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.example.data.AppDatabase
import com.example.data.DatabaseManager
import com.example.data.DatabaseSafetyManager
import com.example.data.DbStartupState
import com.example.utils.AppPreferencesManager
import com.example.utils.BackupManager
import com.example.utils.DueReminderHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MainApplication : Application(), ImageLoaderFactory {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // Initialize Timber install/signature/manifest diagnostic logger first
        com.example.diagnostics.AppTimberLogger.init(this)

        // Lightweight preference init; PDFBox & DB work are lazy / backgrounded
        AppPreferencesManager.init(this)
        com.example.security.SecurityVault.init(this)

        // Capture pre-migration database safety copy BEFORE any coroutine or UI opens Room
        DatabaseSafetyManager.prepareBeforeDatabaseOpen(this)

        appScope.launch {
            com.example.diagnostics.ApkInstallDiagnosticsHandler.auditInstalledApp(this@MainApplication)
            val state = DatabaseSafetyManager.prepareAndVerifySync(this@MainApplication)
            if (state is DbStartupState.Ready) {
                DatabaseManager.optimizeDatabase(AppDatabase.getDatabase(this@MainApplication))
            }
            BackupManager.init(this@MainApplication)
            DueReminderHelper.ensureScheduledIfEnabled(this@MainApplication)
            DatabaseManager.scheduleIdleMaintenance(this@MainApplication)
        }
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("coil_image_cache"))
                    .maxSizePercent(0.02)
                    .build()
            }
            .respectCacheHeaders(false)
            .crossfade(true)
            .build()
    }
}
