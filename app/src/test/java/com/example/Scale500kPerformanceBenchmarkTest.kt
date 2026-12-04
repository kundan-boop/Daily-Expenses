package com.example

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.utils.BackupManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Scale500kPerformanceBenchmarkTest {

    private data class ScaleMetrics(
        val label: String,
        val customers: Int,
        val transactions: Int,
        val coldOpenMs: Long,
        val listPageMs: Long,
        val searchMs: Long,
        val summaryGraphMs: Long,
        val backupExportMs: Long,
        val backupRestoreMs: Long,
        val backupBytes: Long
    )

    private fun seedLiveDbFast(
        app: Application,
        customerCount: Int,
        transactionCount: Int
    ) {
        AppDatabase.resetInstanceForRecovery()
        app.deleteDatabase(AppDatabase.DATABASE_NAME)
        val initDb = AppDatabase.getDatabase(app)
        initDb.openHelper.writableDatabase
        AppDatabase.resetInstanceForRecovery()

        val dbPath = app.getDatabasePath(AppDatabase.DATABASE_NAME).absolutePath
        val sqlite = SQLiteDatabase.openDatabase(dbPath, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            sqlite.execSQL("PRAGMA synchronous=OFF;")
            sqlite.execSQL("PRAGMA temp_store=MEMORY;")
            sqlite.execSQL("PRAGMA cache_size=-32000;")

            val now = System.currentTimeMillis()
            val spanMillis = TimeUnit.DAYS.toMillis(365L * 3)
            val rng = Random(42)

            val custStmt = sqlite.compileStatement(
                "INSERT INTO customers(name, mobileNumber, address, email, notes, profilePhotoUri, collectToday, collectDueDate, createdTimestamp, lastUpdatedTimestamp, reminderEnabled) VALUES (?,?,?,?,?,?,?,?,?,?,?)"
            )
            sqlite.beginTransaction()
            try {
                for (i in 1..customerCount) {
                    val updatedAt = now - rng.nextLong(spanMillis)
                    custStmt.clearBindings()
                    custStmt.bindString(1, "Customer #${i} Traders")
                    custStmt.bindString(2, String.format(Locale.US, "98%08d", i))
                    custStmt.bindString(3, "Market Road ${i % 100}")
                    custStmt.bindString(4, "cust$i@example.com")
                    custStmt.bindString(5, "")
                    custStmt.bindNull(6)
                    custStmt.bindLong(7, if (i % 10 == 0) 1L else 0L)
                    custStmt.bindNull(8)
                    custStmt.bindLong(9, updatedAt - 86_400_000L)
                    custStmt.bindLong(10, updatedAt)
                    custStmt.bindLong(11, 1L)
                    custStmt.executeInsert()
                }
                sqlite.setTransactionSuccessful()
            } finally {
                sqlite.endTransaction()
            }

            val txStmt = sqlite.compileStatement(
                "INSERT INTO transactions(customerId, transactionType, amount, dateTimestamp, comment, category, attachmentPath, paymentMode, status, synced) VALUES (?,?,?,?,?,?,?,?,?,?)"
            )
            val modes = arrayOf("CASH", "UPI", "BANK", "CARD")
            val cats = arrayOf("General", "Stock", "Groceries", "Billing")
            var inserted = 0
            val batch = 25_000
            while (inserted < transactionCount) {
                val end = minOf(inserted + batch, transactionCount)
                sqlite.beginTransaction()
                try {
                    for (i in (inserted + 1)..end) {
                        val custId = ((i - 1) % customerCount) + 1L
                        val ts = now - rng.nextLong(spanMillis)
                        txStmt.clearBindings()
                        txStmt.bindLong(1, custId)
                        txStmt.bindString(2, if (i % 3 != 0) "I_PAID" else "I_RECEIVED")
                        txStmt.bindDouble(3, (100 + (i % 900)).toDouble())
                        txStmt.bindLong(4, ts)
                        txStmt.bindString(5, "Bill #$i")
                        txStmt.bindString(6, cats[i % cats.size])
                        txStmt.bindNull(7)
                        txStmt.bindString(8, modes[i % modes.size])
                        txStmt.bindString(9, "COMPLETED")
                        txStmt.bindLong(10, 1L)
                        txStmt.executeInsert()
                    }
                    sqlite.setTransactionSuccessful()
                } finally {
                    sqlite.endTransaction()
                }
                inserted = end
            }
            sqlite.execSQL("PRAGMA optimize;")
        } finally {
            sqlite.close()
        }
    }

    private suspend fun measureScale(
        app: Application,
        label: String,
        customers: Int,
        transactions: Int
    ): ScaleMetrics {
        val tSeed = System.nanoTime()
        seedLiveDbFast(app, customers, transactions)
        println("STEP[$label] seedMs=${(System.nanoTime() - tSeed) / 1_000_000L}")

        // 1. Cold DB Open + first ready count
        AppDatabase.resetInstanceForRecovery()
        val tColdStart = System.nanoTime()
        val db = AppDatabase.getDatabase(app)
        val countCheck = db.customerDao().getCustomerCountDirect()
        val coldOpenMs = (System.nanoTime() - tColdStart) / 1_000_000L
        assertEquals(customers, countCheck)

        val ro = db.openHelper.readableDatabase

        // 2. Customer list scroll first page (LIMIT 30)
        val tList = System.nanoTime()
        ro.query(
            """
            SELECT c.id, c.name, c.mobileNumber, c.lastUpdatedTimestamp,
                COALESCE((SELECT SUM(CASE WHEN t.transactionType='I_PAID' THEN t.amount ELSE -t.amount END)
                          FROM transactions t WHERE t.customerId = c.id), 0.0) AS netBalance
            FROM customers c
            ORDER BY c.lastUpdatedTimestamp DESC, c.id DESC
            LIMIT 30 OFFSET 0
            """.trimIndent()
        ).use { cursor ->
            while (cursor.moveToNext()) { /* materialize */ }
        }
        val listPageMs = (System.nanoTime() - tList) / 1_000_000L

        // 3. Search customers + transactions
        val tSearch = System.nanoTime()
        ro.query(
            """
            SELECT id, name, mobileNumber FROM customers
            WHERE name LIKE '%42%' OR mobileNumber LIKE '%42%'
            ORDER BY lastUpdatedTimestamp DESC LIMIT 25
            """.trimIndent()
        ).use { c1 -> while (c1.moveToNext()) {} }
        ro.query(
            """
            SELECT id, customerId, amount FROM transactions
            WHERE comment LIKE '%#420%'
            ORDER BY dateTimestamp DESC LIMIT 25
            """.trimIndent()
        ).use { c2 -> while (c2.moveToNext()) {} }
        val searchMs = (System.nanoTime() - tSearch) / 1_000_000L

        // 4. Summary and graphs SQL bucket aggregation
        val now = System.currentTimeMillis()
        val oneYearAgo = now - TimeUnit.DAYS.toMillis(365)
        val tSummary = System.nanoTime()
        ro.query(
            """
            SELECT strftime('%Y-%m', dateTimestamp / 1000, 'unixepoch', 'localtime') AS bucketKey,
                COALESCE(SUM(CASE WHEN transactionType = 'I_PAID' THEN amount ELSE 0 END), 0.0),
                COALESCE(SUM(CASE WHEN transactionType = 'I_RECEIVED' THEN amount ELSE 0 END), 0.0),
                COUNT(*)
            FROM transactions
            WHERE dateTimestamp >= ? AND dateTimestamp < ?
            GROUP BY bucketKey
            """.trimIndent(),
            arrayOf(oneYearAgo.toString(), now.toString())
        ).use { c3 -> while (c3.moveToNext()) {} }
        val summaryGraphMs = (System.nanoTime() - tSummary) / 1_000_000L
        println("STEP[$label] cold=${coldOpenMs}ms list=${listPageMs}ms search=${searchMs}ms summary=${summaryGraphMs}ms")

        // 5. Streaming JSON Backup & Restore (file-backed so O(1) memory even for 500k rows)
        val tempFile = File.createTempFile("bench_$label", ".json", app.cacheDir)
        try {
            val tExp = System.nanoTime()
            FileOutputStream(tempFile).use { fos ->
                val summary = BackupManager.exportBackupToStream(app, fos, trackProgress = false)
                assertEquals(customers, summary.customerCount)
                assertEquals(transactions, summary.transactionCount)
            }
            val backupExportMs = (System.nanoTime() - tExp) / 1_000_000L
            println("STEP[$label] export=${backupExportMs}ms bytes=${tempFile.length()}")

            AppDatabase.resetInstanceForRecovery()
            app.deleteDatabase(AppDatabase.DATABASE_NAME)
            AppDatabase.getDatabase(app).openHelper.writableDatabase

            val tImp = System.nanoTime()
            val restoreRes = FileInputStream(tempFile).use { fis ->
                BackupManager.importBackupFromStream(app, fis, trackProgress = false)
            }
            val backupRestoreMs = (System.nanoTime() - tImp) / 1_000_000L
            println("STEP[$label] restore=${backupRestoreMs}ms success=${restoreRes.success}")
            assertTrue("Restore failed: ${restoreRes.errorMessage}", restoreRes.success)
            assertEquals(customers, restoreRes.customersAdded)
            assertEquals(transactions, restoreRes.transactionsAdded)

            return ScaleMetrics(
                label = label,
                customers = customers,
                transactions = transactions,
                coldOpenMs = coldOpenMs,
                listPageMs = listPageMs,
                searchMs = searchMs,
                summaryGraphMs = summaryGraphMs,
                backupExportMs = backupExportMs,
                backupRestoreMs = backupRestoreMs,
                backupBytes = tempFile.length()
            ).also { m ->
                println(
                    "PHASE_TIMING[$label]: cold=${m.coldOpenMs}ms list=${m.listPageMs}ms " +
                        "search=${m.searchMs}ms summary=${m.summaryGraphMs}ms " +
                        "export=${m.backupExportMs}ms restore=${m.backupRestoreMs}ms bytes=${m.backupBytes}"
                )
            }
        } finally {
            tempFile.delete()
            AppDatabase.resetInstanceForRecovery()
        }
    }

    @Test
    fun benchmark_100_vs_500000_transactions() = runBlocking {
        val app: Application = ApplicationProvider.getApplicationContext()
        try {
            val small = measureScale(app, "100_tx", customers = 10, transactions = 100)
            val large = measureScale(app, "500k_tx", customers = 1_000, transactions = 500_000)
            println(
                "BENCHMARK_100: coldMs=${small.coldOpenMs}, listMs=${small.listPageMs}, " +
                    "searchMs=${small.searchMs}, summaryMs=${small.summaryGraphMs}, " +
                    "backupMs=${small.backupExportMs}, restoreMs=${small.backupRestoreMs}, bytes=${small.backupBytes}"
            )
            println(
                "BENCHMARK_500K: coldMs=${large.coldOpenMs}, listMs=${large.listPageMs}, " +
                    "searchMs=${large.searchMs}, summaryMs=${large.summaryGraphMs}, " +
                    "backupMs=${large.backupExportMs}, restoreMs=${large.backupRestoreMs}, bytes=${large.backupBytes}"
            )
            assertTrue(small.listPageMs < 2_000L)
            assertTrue(large.listPageMs < 2_000L)
            assertTrue(large.summaryGraphMs < 5_000L)
        } finally {
            AppDatabase.resetInstanceForRecovery()
            app.deleteDatabase(AppDatabase.DATABASE_NAME)
        }
    }
}
