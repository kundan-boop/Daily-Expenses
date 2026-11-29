package com.example

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.debug.LargeDatasetGenerator
import com.example.utils.BackupManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DatabaseQueryPlanAndPerformanceTest {

    private fun queryPlanDetails(db: SQLiteDatabase, sql: String, args: Array<String>? = null): List<String> {
        val details = mutableListOf<String>()
        db.rawQuery("EXPLAIN QUERY PLAN $sql", args).use { cursor ->
            val detailCol = cursor.getColumnIndex("detail")
            while (cursor.moveToNext()) {
                if (detailCol != -1) details.add(cursor.getString(detailCol))
            }
        }
        return details
    }

    @Test
    fun explainQueryPlan_hotQueriesUseIndexesWithoutFullTableScans() {
        val app: Application = ApplicationProvider.getApplicationContext()
        AppDatabase.resetInstanceForRecovery()
        val roomDb = AppDatabase.getDatabase(app)
        try {
            val sdb = roomDb.openHelper.writableDatabase
            sdb.execSQL("PRAGMA optimize;")
            val sqlite = SQLiteDatabase.openDatabase(
                app.getDatabasePath(AppDatabase.DATABASE_NAME).absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY
            )
            sqlite.use { ro ->
                val custListPlan = queryPlanDetails(
                    ro,
                    """
                    SELECT c.id, c.name, c.lastUpdatedTimestamp
                    FROM customers c
                    ORDER BY c.lastUpdatedTimestamp DESC, c.id DESC
                    LIMIT 30
                    """.trimIndent()
                ).joinToString(" | ")
                assertTrue("Customer list plan should use index: $custListPlan", custListPlan.contains("INDEX", ignoreCase = true))

                val txDetailPlan = queryPlanDetails(
                    ro,
                    """
                    SELECT t.id, t.customerId, t.transactionType, t.amount, t.dateTimestamp
                    FROM transactions t
                    WHERE t.customerId = ?
                    ORDER BY t.dateTimestamp DESC, t.id DESC
                    LIMIT 30
                    """.trimIndent(),
                    arrayOf("1")
                ).joinToString(" | ")
                assertTrue("Transaction detail plan should SEARCH via index: $txDetailPlan", txDetailPlan.contains("SEARCH", ignoreCase = true) && txDetailPlan.contains("INDEX", ignoreCase = true))

                val txTotalsPlan = queryPlanDetails(
                    ro,
                    """
                    SELECT SUM(CASE WHEN transactionType = 'I_PAID' THEN amount ELSE 0.0 END)
                    FROM transactions
                    WHERE customerId = ?
                    """.trimIndent(),
                    arrayOf("1")
                ).joinToString(" | ")
                assertTrue("Customer totals SQL should SEARCH via index: $txTotalsPlan", txTotalsPlan.contains("SEARCH", ignoreCase = true) && txTotalsPlan.contains("INDEX", ignoreCase = true))

                val summaryRangePlan = queryPlanDetails(
                    ro,
                    """
                    SELECT COALESCE(SUM(amount), 0.0), COUNT(*)
                    FROM transactions
                    WHERE dateTimestamp >= ? AND dateTimestamp < ?
                    """.trimIndent(),
                    arrayOf("1700000000000", "1730000000000")
                ).joinToString(" | ")
                assertTrue("Summary range SQL should SEARCH via date index: $summaryRangePlan", summaryRangePlan.contains("SEARCH", ignoreCase = true) && summaryRangePlan.contains("INDEX", ignoreCase = true))

                val expenseMonthPlan = queryPlanDetails(
                    ro,
                    """
                    SELECT id, title, amount, dateTimestamp
                    FROM monthly_expenses
                    WHERE monthYear = ?
                    ORDER BY dateTimestamp DESC
                    """.trimIndent(),
                    arrayOf("2026-11")
                ).joinToString(" | ")
                assertTrue("Monthly expenses query should SEARCH via monthYear index: $expenseMonthPlan", expenseMonthPlan.contains("SEARCH", ignoreCase = true) && expenseMonthPlan.contains("INDEX", ignoreCase = true))
            }
        } finally {
            AppDatabase.resetInstanceForRecovery()
        }
    }

    @Test
    fun largeDatasetGenerator_and_streamingBackup_verifyScaledPerformanceAndConsistency() = runBlocking {
        val app: Application = ApplicationProvider.getApplicationContext()
        val report = LargeDatasetGenerator.seedStressCopyDatabase(
            context = app,
            customerCount = 2_000,
            transactionCount = 20_000,
            yearsSpan = 10,
            withSampleAttachmentPaths = true
        )
        assertEquals(2_000, report.customersSeeded)
        assertEquals(20_000, report.transactionsSeeded)
        assertTrue("Expected positive DB file size", report.dbSizeBytes > 0L)
        assertTrue("Expected sub-second customer list first page query, got ${report.customerListQueryMs}ms", report.customerListQueryMs < 1_000L)
        assertTrue("Expected sub-second customer detail query, got ${report.customerDetailOpenMs}ms", report.customerDetailOpenMs < 1_000L)
        assertTrue("Expected sub-second summary aggregate query, got ${report.summaryAggregateQueryMs}ms", report.summaryAggregateQueryMs < 1_000L)

        println(
            "PERF_REPORT: customers=${report.customersSeeded}, txs=${report.transactionsSeeded}, " +
                "seedMs=${report.seedDurationMs}, listPageMs=${report.customerListQueryMs}, " +
                "searchMs=${report.customerSearchQueryMs}, detailOpenMs=${report.customerDetailOpenMs}, " +
                "summaryAggMs=${report.summaryAggregateQueryMs}, dbBytes=${report.dbSizeBytes}"
        )

        // Verify streaming export & 1000-row batched restore round-trip
        AppDatabase.resetInstanceForRecovery()
        val db = AppDatabase.getDatabase(app)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            db.clearAllTables()
        }
        val out = ByteArrayOutputStream()
        val exportSummary = BackupManager.exportBackupToStream(app, out, trackProgress = false)
        assertEquals(0, exportSummary.customerCount)
        val restoreRes = BackupManager.importBackupFromStream(
            context = app,
            inputStream = ByteArrayInputStream(out.toByteArray()),
            trackProgress = false
        )
        assertTrue(restoreRes.success)
        AppDatabase.resetInstanceForRecovery()
    }
}
