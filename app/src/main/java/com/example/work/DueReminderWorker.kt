package com.example.work

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.AppDatabase
import com.example.utils.AppPreferencesManager
import com.example.utils.DueReminderHelper
import com.example.utils.DueReminderTarget
import com.example.utils.DueSmsDispatchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class DueReminderWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        const val WORK_NAME = "daily_due_date_reminder_work"
        private const val TAG = "DueReminderWorker"

        suspend fun runDueRemindersNow(
            context: Context,
            nowMillis: Long = System.currentTimeMillis()
        ): DueSmsDispatchResult = withContext(Dispatchers.IO) {
            AppPreferencesManager.init(context)
            val masterEnabled = AppPreferencesManager.isDueReminderEnabled(context)
            if (!masterEnabled) {
                return@withContext DueSmsDispatchResult(0, 0, 0, 0, 0)
            }

            val db = AppDatabase.getDatabase(context)
            val endOfTodayUtc = DueReminderHelper.endOfTodayUtcMillis(nowMillis)
            val targets = db.customerDao().getDueReminderTargetsDirect(endOfTodayUtc).map { tuple ->
                DueReminderTarget(
                    customerId = tuple.customerId,
                    customerName = tuple.customerName,
                    mobileNumber = tuple.mobileNumber,
                    dueDateMillis = tuple.dueDateMillis,
                    netBalance = tuple.netBalance
                )
            }

            if (targets.isEmpty()) {
                return@withContext DueSmsDispatchResult(0, 0, 0, 0, 0)
            }

            var sentCount = 0
            var skippedAlreadySent = 0
            var skippedNoPhone = 0
            var failedCount = 0

            val autoSmsEnabled = AppPreferencesManager.isAutoDueSmsEnabled(context) &&
                DueReminderHelper.canSendSms(context)
            val businessName = DueReminderHelper.getShopDisplayName(context)

            if (autoSmsEnabled) {
                targets.forEach { target ->
                    when {
                        !DueReminderHelper.hasValidPhoneNumber(target.mobileNumber) -> {
                            skippedNoPhone++
                        }
                        AppPreferencesManager.wasDueSmsSentToday(context, target.customerId, nowMillis) -> {
                            skippedAlreadySent++
                        }
                        else -> {
                            val msg = DueReminderHelper.buildReminderMessage(
                                customerName = target.customerName,
                                netBalance = target.netBalance,
                                dueDateMillis = target.dueDateMillis,
                                businessName = businessName
                            )
                            val ok = DueReminderHelper.sendDueSms(context, target.mobileNumber, msg)
                            if (ok) {
                                AppPreferencesManager.markDueSmsSentToday(context, target.customerId, nowMillis)
                                sentCount++
                            } else {
                                failedCount++
                            }
                        }
                    }
                }
            }

            DueReminderHelper.postDueSummaryNotification(
                context = context,
                targets = targets,
                smsSentCount = sentCount,
                smsSkippedNoPhoneCount = skippedNoPhone
            )

            DueSmsDispatchResult(
                dueCount = targets.size,
                sentCount = sentCount,
                skippedAlreadySentCount = skippedAlreadySent,
                skippedNoPhoneCount = skippedNoPhone,
                failedCount = failedCount
            )
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val dispatchResult = runDueRemindersNow(applicationContext)
            Log.d(
                TAG,
                "Due reminder check complete: due=${dispatchResult.dueCount}, smsSent=${dispatchResult.sentCount}, " +
                    "skippedAlreadySent=${dispatchResult.skippedAlreadySentCount}, skippedNoPhone=${dispatchResult.skippedNoPhoneCount}, failed=${dispatchResult.failedCount}"
            )
            Result.success()
        } catch (e: Exception) {
            Log.e(TAG, "DueReminderWorker error: ${e.message}", e)
            Result.retry()
        }
    }
}
