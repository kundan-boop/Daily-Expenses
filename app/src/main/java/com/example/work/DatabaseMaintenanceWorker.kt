package com.example.work

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.AppDatabase
import com.example.data.DatabaseManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class DatabaseMaintenanceWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        const val WORK_NAME = "idle_database_maintenance_work"
        private const val TAG = "DbMaintenanceWorker"
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val db = AppDatabase.getDatabase(applicationContext)
            DatabaseManager.runIdleMaintenance(db)
            Result.success()
        } catch (e: Exception) {
            Log.e(TAG, "Idle DB maintenance error: ${e.message}", e)
            Result.retry()
        }
    }
}
