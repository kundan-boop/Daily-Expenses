package com.example.data

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.work.DatabaseMaintenanceWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

object DatabaseManager {
    private const val TAG = "DatabaseManager"

    fun optimizeDatabase(db: AppDatabase) {
        try {
            val sdb = db.openHelper.writableDatabase
            sdb.execSQL("PRAGMA optimize;")
            Log.d(TAG, "Database optimization executed: PRAGMA optimize")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to execute database optimization: ${e.message}", e)
        }
    }

    fun runIdleMaintenance(db: AppDatabase) {
        try {
            val sdb = db.openHelper.writableDatabase
            sdb.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
            sdb.execSQL("VACUUM;")
            sdb.execSQL("PRAGMA optimize;")
            Log.d(TAG, "Idle database maintenance executed: checkpoint + VACUUM + optimize")
        } catch (e: Exception) {
            Log.e(TAG, "Failed idle database maintenance: ${e.message}", e)
        }
    }

    fun scheduleIdleMaintenance(context: Context) {
        try {
            val constraints = Constraints.Builder()
                .setRequiresDeviceIdle(true)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<DatabaseMaintenanceWorker>(7, TimeUnit.DAYS)
                .setConstraints(constraints)
                .addTag("db_idle_maintenance")
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                DatabaseMaintenanceWorker.WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to schedule idle maintenance: ${e.message}", e)
        }
    }

    fun schedulePeriodicOptimization(context: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val db = AppDatabase.getDatabase(context)
                optimizeDatabase(db)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to schedule database optimization: ${e.message}", e)
            }
        }
    }
}
