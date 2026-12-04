package com.example

import android.app.Application
import android.content.Context
import androidx.annotation.VisibleForTesting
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
import java.util.concurrent.atomic.AtomicBoolean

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
                initializeDatabaseReadyServices(this@MainApplication)
            }
        }
    }

    companion object {
        private val dbServicesInitialized = AtomicBoolean(false)

        fun initializeDatabaseReadyServices(context: Context) {
            val appContext = context.applicationContext
            if (dbServicesInitialized.compareAndSet(false, true)) {
                try {
                    DatabaseManager.optimizeDatabase(AppDatabase.getDatabase(appContext))
                    BackupManager.init(appContext)
                    DueReminderHelper.ensureScheduledIfEnabled(appContext)
                    DatabaseManager.scheduleIdleMaintenance(appContext)
                } catch (t: Throwable) {
                    dbServicesInitialized.set(false)
                    android.util.Log.e("MainApplication", "Failed initializing database-ready services", t)
                }
            }
        }

        @VisibleForTesting
        internal fun resetServicesInitForTesting() {
            dbServicesInitialized.set(false)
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
