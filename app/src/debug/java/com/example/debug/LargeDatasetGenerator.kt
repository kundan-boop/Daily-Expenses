package com.example.debug

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import android.util.Log
import com.example.data.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.random.Random

data class DebugBenchmarkReport(
    val customersSeeded: Int,
    val transactionsSeeded: Int,
    val seedDurationMs: Long,
    val customerListQueryMs: Long,
    val customerSearchQueryMs: Long,
    val customerDetailOpenMs: Long,
    val summaryAggregateQueryMs: Long,
    val dbSizeBytes: Long
)

/**
 * Debug-only stress dataset generator & performance logger.
 * Placed under src/debug/ so it is completely excluded from release APKs.
 */
object LargeDatasetGenerator {
    private const val TAG = "LargeDatasetGenerator"
    private const val BENCHMARK_COPY_DB_NAME = "debug_stress_50k_900k.db"

    suspend fun seedStressCopyDatabase(
        context: Context,
        customerCount: Int = 50_000,
        transactionCount: Int = 900_000,
        yearsSpan: Int = 10,
        withSampleAttachmentPaths: Boolean = true,
        onProgress: ((percent: Int, message: String) -> Unit)? = null
    ): DebugBenchmarkReport = withContext(Dispatchers.IO) {
        val dbFile = context.getDatabasePath(BENCHMARK_COPY_DB_NAME)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()

        val sourceDb = AppDatabase.getDatabase(context)
        // Ensure schema is created on target copy by opening via Room or copying empty schema
        val tSeedStart = SystemClock.elapsedRealtime()
        val sqlite = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            sqlite.enableWriteAheadLogging()
            sqlite.execSQL("PRAGMA synchronous=NORMAL;")
            sqlite.execSQL("PRAGMA temp_store=MEMORY;")
            sqlite.execSQL("PRAGMA cache_size=-16000;")

            createCurrentSchemaTables(sqlite)
            seedIntoSqliteDatabase(
                sqlite = sqlite,
                filesDirPath = context.filesDir.absolutePath,
                customerCount = customerCount,
                transactionCount = transactionCount,
                yearsSpan = yearsSpan,
                withSampleAttachmentPaths = withSampleAttachmentPaths,
                onProgress = onProgress
            )
            val seedDurationMs = SystemClock.elapsedRealtime() - tSeedStart

            val tListStart = SystemClock.elapsedRealtime()
            sqlite.rawQuery(
                """
                SELECT c.id, c.name, c.mobileNumber, c.lastUpdatedTimestamp,
                    COALESCE((SELECT SUM(CASE WHEN t.transactionType='I_PAID' THEN t.amount ELSE -t.amount END)
                              FROM transactions t WHERE t.customerId = c.id), 0.0) AS netBalance
                FROM customers c
                ORDER BY c.lastUpdatedTimestamp DESC, c.id DESC
                LIMIT 30 OFFSET 0
                """.trimIndent(),
                null
            ).use { cursor ->
                while (cursor.moveToNext()) { /* materialize first page */ }
            }
            val listMs = SystemClock.elapsedRealtime() - tListStart

            val tSearchStart = SystemClock.elapsedRealtime()
            sqlite.rawQuery(
                """
                SELECT id, name, mobileNumber FROM customers
                WHERE name LIKE '%420%' OR mobileNumber LIKE '%420%'
                ORDER BY lastUpdatedTimestamp DESC LIMIT 25
                """.trimIndent(),
                null
            ).use { cursor ->
                while (cursor.moveToNext()) { /* materialize search */ }
            }
            val searchMs = SystemClock.elapsedRealtime() - tSearchStart

            val tDetailStart = SystemClock.elapsedRealtime()
            sqlite.rawQuery(
                """
                SELECT id, customerId, transactionType, amount, dateTimestamp, comment,
                    SUM(CASE WHEN transactionType='I_PAID' THEN amount ELSE -amount END)
                        OVER (PARTITION BY customerId ORDER BY dateTimestamp ASC, id ASC) AS runningBal
                FROM transactions
                WHERE customerId = 1
                ORDER BY dateTimestamp DESC, id DESC
                LIMIT 30 OFFSET 0
                """.trimIndent(),
                null
            ).use { cursor ->
                while (cursor.moveToNext()) { /* materialize detail page */ }
            }
            val detailMs = SystemClock.elapsedRealtime() - tDetailStart

            val now = System.currentTimeMillis()
            val oneYearAgo = now - TimeUnit.DAYS.toMillis(365)
            val tSummaryStart = SystemClock.elapsedRealtime()
            sqlite.rawQuery(
                """
                SELECT
                    strftime('%Y-%m', dateTimestamp / 1000, 'unixepoch', 'localtime') AS bucketKey,
                    COALESCE(SUM(CASE WHEN transactionType = 'I_PAID' THEN amount ELSE 0 END), 0.0),
                    COALESCE(SUM(CASE WHEN transactionType = 'I_RECEIVED' THEN amount ELSE 0 END), 0.0),
                    COUNT(*)
                FROM transactions
                WHERE dateTimestamp >= ? AND dateTimestamp < ?
                GROUP BY bucketKey
                """.trimIndent(),
                arrayOf(oneYearAgo.toString(), now.toString())
            ).use { cursor ->
                while (cursor.moveToNext()) { /* materialize summary buckets */ }
            }
            val summaryMs = SystemClock.elapsedRealtime() - tSummaryStart

            val report = DebugBenchmarkReport(
                customersSeeded = customerCount,
                transactionsSeeded = transactionCount,
                seedDurationMs = seedDurationMs,
                customerListQueryMs = listMs,
                customerSearchQueryMs = searchMs,
                customerDetailOpenMs = detailMs,
                summaryAggregateQueryMs = summaryMs,
                dbSizeBytes = dbFile.length()
            )
            Log.i(TAG, "Debug benchmark complete: $report (live db version=${sourceDb.openHelper.readableDatabase.version})")
            report
        } finally {
            sqlite.close()
        }
    }

    private fun createCurrentSchemaTables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `customers` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `name` TEXT NOT NULL,
                `mobileNumber` TEXT NOT NULL,
                `address` TEXT NOT NULL,
                `email` TEXT NOT NULL,
                `notes` TEXT NOT NULL,
                `profilePhotoUri` TEXT,
                `collectToday` INTEGER NOT NULL,
                `collectDueDate` INTEGER,
                `createdTimestamp` INTEGER NOT NULL,
                `lastUpdatedTimestamp` INTEGER NOT NULL,
                `reminderEnabled` INTEGER NOT NULL DEFAULT 1
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `transactions` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `customerId` INTEGER NOT NULL,
                `transactionType` TEXT NOT NULL,
                `amount` REAL NOT NULL,
                `dateTimestamp` INTEGER NOT NULL,
                `comment` TEXT NOT NULL,
                `category` TEXT NOT NULL,
                `attachmentPath` TEXT,
                `paymentMode` TEXT NOT NULL,
                `status` TEXT NOT NULL,
                `synced` INTEGER NOT NULL DEFAULT 1,
                FOREIGN KEY(`customerId`) REFERENCES `customers`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_customers_name` ON `customers` (`name`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_customers_mobileNumber` ON `customers` (`mobileNumber`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_customers_lastUpdatedTimestamp` ON `customers` (`lastUpdatedTimestamp`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_customers_lastUpdatedTimestamp_id` ON `customers` (`lastUpdatedTimestamp`, `id`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_customers_collectToday` ON `customers` (`collectToday`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_customers_collectDueDate` ON `customers` (`collectDueDate`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_customerId` ON `transactions` (`customerId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_dateTimestamp` ON `transactions` (`dateTimestamp`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_dateTimestamp_id` ON `transactions` (`dateTimestamp`, `id`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_transactionType` ON `transactions` (`transactionType`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_paymentMode` ON `transactions` (`paymentMode`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_customerId_dateTimestamp` ON `transactions` (`customerId`, `dateTimestamp`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_customerId_dateTimestamp_id` ON `transactions` (`customerId`, `dateTimestamp`, `id`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_synced` ON `transactions` (`synced`)")
    }

    private fun seedIntoSqliteDatabase(
        sqlite: SQLiteDatabase,
        filesDirPath: String,
        customerCount: Int,
        transactionCount: Int,
        yearsSpan: Int,
        withSampleAttachmentPaths: Boolean,
        onProgress: ((percent: Int, message: String) -> Unit)?
    ) {
        val now = System.currentTimeMillis()
        val spanMillis = TimeUnit.DAYS.toMillis(365L * yearsSpan.coerceAtLeast(1))
        val rng = Random(42)

        val insertCustomerStmt = sqlite.compileStatement(
            "INSERT INTO customers(name, mobileNumber, address, email, notes, profilePhotoUri, collectToday, collectDueDate, createdTimestamp, lastUpdatedTimestamp, reminderEnabled) VALUES (?,?,?,?,?,?,?,?,?,?,?)"
        )
        val custBatchSize = 5_000
        var cInserted = 0
        while (cInserted < customerCount) {
            val end = minOf(cInserted + custBatchSize, customerCount)
            sqlite.beginTransaction()
            try {
                for (i in (cInserted + 1)..end) {
                    val updatedAt = now - rng.nextLong(spanMillis)
                    val due = if (i % 10 == 0) now + TimeUnit.DAYS.toMillis((i % 14).toLong()) else null
                    insertCustomerStmt.clearBindings()
                    insertCustomerStmt.bindString(1, "Customer #${i} Traders")
                    insertCustomerStmt.bindString(2, String.format(Locale.US, "98%08d", i))
                    insertCustomerStmt.bindString(3, "Market Road Block ${i % 200}")
                    insertCustomerStmt.bindString(4, "cust$i@example.com")
                    insertCustomerStmt.bindString(5, if (i % 4 == 0) "Wholesale credit account" else "")
                    if (withSampleAttachmentPaths && i % 25 == 0) {
                        insertCustomerStmt.bindString(6, "$filesDirPath/profile_photos/sample_$i.jpg")
                    } else {
                        insertCustomerStmt.bindNull(6)
                    }
                    insertCustomerStmt.bindLong(7, if (i % 20 == 0) 1L else 0L)
                    if (due != null) insertCustomerStmt.bindLong(8, due) else insertCustomerStmt.bindNull(8)
                    insertCustomerStmt.bindLong(9, updatedAt - TimeUnit.DAYS.toMillis(30))
                    insertCustomerStmt.bindLong(10, updatedAt)
                    insertCustomerStmt.bindLong(11, 1L)
                    insertCustomerStmt.executeInsert()
                }
                sqlite.setTransactionSuccessful()
            } finally {
                sqlite.endTransaction()
            }
            cInserted = end
            val pct = ((cInserted.toDouble() / customerCount) * 20).toInt()
            onProgress?.invoke(pct, "Seeded $cInserted / $customerCount customers")
        }

        val modes = arrayOf("CASH", "UPI", "BANK", "CARD")
        val categories = arrayOf("General", "Stock", "Groceries", "Hardware", "Billing")
        val insertTxStmt = sqlite.compileStatement(
            "INSERT INTO transactions(customerId, transactionType, amount, dateTimestamp, comment, category, attachmentPath, paymentMode, status, synced) VALUES (?,?,?,?,?,?,?,?,?,?)"
        )
        val txBatchSize = 10_000
        var tInserted = 0
        while (tInserted < transactionCount) {
            val end = minOf(tInserted + txBatchSize, transactionCount)
            sqlite.beginTransaction()
            try {
                for (i in (tInserted + 1)..end) {
                    val custId = ((i - 1) % customerCount) + 1L
                    val ts = now - rng.nextLong(spanMillis)
                    val isPaid = (i % 3 != 0)
                    val amt = ((rng.nextInt(50, 25_000)) * 1.0)
                    insertTxStmt.clearBindings()
                    insertTxStmt.bindLong(1, custId)
                    insertTxStmt.bindString(2, if (isPaid) "I_PAID" else "I_RECEIVED")
                    insertTxStmt.bindDouble(3, amt)
                    insertTxStmt.bindLong(4, ts)
                    insertTxStmt.bindString(5, "Invoice #${i} item batch")
                    insertTxStmt.bindString(6, categories[i % categories.size])
                    if (withSampleAttachmentPaths && i % 15 == 0) {
                        insertTxStmt.bindString(7, "$filesDirPath/attachments/bill_${i}.jpg")
                    } else {
                        insertTxStmt.bindNull(7)
                    }
                    insertTxStmt.bindString(8, modes[i % modes.size])
                    insertTxStmt.bindString(9, "COMPLETED")
                    insertTxStmt.bindLong(10, 1L)
                    insertTxStmt.executeInsert()
                }
                sqlite.setTransactionSuccessful()
            } finally {
                sqlite.endTransaction()
            }
            tInserted = end
            val pct = 20 + ((tInserted.toDouble() / transactionCount) * 80).toInt()
            onProgress?.invoke(pct, "Seeded $tInserted / $transactionCount transactions")
        }

        sqlite.execSQL("PRAGMA optimize;")
    }
}
