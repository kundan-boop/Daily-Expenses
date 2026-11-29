package com.example.data

import androidx.paging.PagingSource
import androidx.room.*
import kotlinx.coroutines.flow.Flow

data class CustomerWithTransactions(
    @Embedded val customer: CustomerEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "customerId"
    )
    val transactions: List<TransactionEntity>
)

data class DashboardSummaryTuple(
    val totalYouWillReceive: Double,
    val totalYouNeedToPay: Double,
    val totalExpenses: Double,
    val totalCustomersCount: Int
)

data class CustomerSummaryRowTuple(
    val id: Long,
    val name: String,
    val mobileNumber: String,
    val address: String,
    val email: String,
    val notes: String,
    val profilePhotoUri: String?,
    val collectToday: Boolean,
    val collectDueDate: Long?,
    val createdTimestamp: Long,
    val lastUpdatedTimestamp: Long,
    val reminderEnabled: Boolean,
    val totalPaid: Double,
    val totalReceived: Double,
    val lastTransactionDate: Long?
)

data class DueReminderTargetTuple(
    val customerId: Long,
    val customerName: String,
    val mobileNumber: String,
    val dueDateMillis: Long,
    val netBalance: Double
)

@Dao
interface CustomerDao {
    @Query("SELECT * FROM customers ORDER BY lastUpdatedTimestamp DESC, id DESC")
    fun getAllCustomers(): Flow<List<CustomerEntity>>

    @Transaction
    @Query("SELECT * FROM customers ORDER BY lastUpdatedTimestamp DESC, id DESC")
    fun getCustomersWithTransactions(): Flow<List<CustomerWithTransactions>>

    @Query("SELECT * FROM customers ORDER BY lastUpdatedTimestamp DESC, id DESC")
    suspend fun getAllCustomersDirect(): List<CustomerEntity>

    @Query("SELECT * FROM customers WHERE id > :afterId ORDER BY id ASC LIMIT :limit")
    suspend fun getCustomersChunk(afterId: Long, limit: Int): List<CustomerEntity>

    @Query("SELECT COUNT(*) FROM customers")
    suspend fun getCustomerCountDirect(): Int

    @Query("SELECT COUNT(*) FROM customers WHERE profilePhotoUri IS NOT NULL AND profilePhotoUri != ''")
    suspend fun getCustomerPhotoCountDirect(): Int

    @Query("SELECT profilePhotoUri FROM customers WHERE profilePhotoUri IS NOT NULL AND profilePhotoUri != ''")
    suspend fun getAllCustomerPhotoPathsDirect(): List<String>

    @Query("SELECT * FROM customers WHERE name LIKE '%Deduction%'")
    suspend fun getDeductionCustomersDirect(): List<CustomerEntity>

    @Query("SELECT * FROM customers WHERE LOWER(TRIM(name)) = LOWER(TRIM(:name)) OR (:mobile != '' AND TRIM(mobileNumber) = TRIM(:mobile)) LIMIT 1")
    suspend fun findCustomerByNameOrMobileDirect(name: String, mobile: String): CustomerEntity?

    @Query(
        """
        SELECT
            COALESCE(SUM(CASE WHEN LOWER(c.name) NOT LIKE '%deduction%' AND COALESCE(agg.netBalance, 0.0) > 0.0 THEN agg.netBalance ELSE 0.0 END), 0.0) AS totalYouWillReceive,
            COALESCE(SUM(CASE WHEN LOWER(c.name) NOT LIKE '%deduction%' AND COALESCE(agg.netBalance, 0.0) < 0.0 THEN ABS(agg.netBalance) ELSE 0.0 END), 0.0) AS totalYouNeedToPay,
            COALESCE(SUM(CASE WHEN LOWER(c.name) LIKE '%deduction%' THEN (CASE WHEN COALESCE(agg.netBalance, 0.0) != 0.0 THEN ABS(agg.netBalance) ELSE COALESCE(agg.totalPaid, 0.0) END) ELSE 0.0 END), 0.0) AS totalExpenses,
            COUNT(c.id) AS totalCustomersCount
        FROM customers c
        LEFT JOIN (
            SELECT
                customerId,
                SUM(CASE WHEN transactionType = 'I_PAID' THEN amount ELSE 0.0 END) AS totalPaid,
                SUM(CASE WHEN transactionType = 'I_PAID' THEN amount ELSE -amount END) AS netBalance
            FROM transactions
            GROUP BY customerId
        ) agg ON agg.customerId = c.id
        """
    )
    fun observeDashboardSummaryTuple(): Flow<DashboardSummaryTuple>

    @Query(
        """
        SELECT
            COALESCE(SUM(CASE WHEN LOWER(c.name) NOT LIKE '%deduction%' AND COALESCE(agg.netBalance, 0.0) > 0.0 THEN agg.netBalance ELSE 0.0 END), 0.0) AS totalYouWillReceive,
            COALESCE(SUM(CASE WHEN LOWER(c.name) NOT LIKE '%deduction%' AND COALESCE(agg.netBalance, 0.0) < 0.0 THEN ABS(agg.netBalance) ELSE 0.0 END), 0.0) AS totalYouNeedToPay,
            COALESCE(SUM(CASE WHEN LOWER(c.name) LIKE '%deduction%' THEN (CASE WHEN COALESCE(agg.netBalance, 0.0) != 0.0 THEN ABS(agg.netBalance) ELSE COALESCE(agg.totalPaid, 0.0) END) ELSE 0.0 END), 0.0) AS totalExpenses,
            COUNT(c.id) AS totalCustomersCount
        FROM customers c
        LEFT JOIN (
            SELECT
                customerId,
                SUM(CASE WHEN transactionType = 'I_PAID' THEN amount ELSE 0.0 END) AS totalPaid,
                SUM(CASE WHEN transactionType = 'I_PAID' THEN amount ELSE -amount END) AS netBalance
            FROM transactions
            GROUP BY customerId
        ) agg ON agg.customerId = c.id
        """
    )
    suspend fun getDashboardSummaryTupleDirect(): DashboardSummaryTuple

    @Query(
        """
        SELECT
            c.id, c.name, c.mobileNumber, c.address, c.email, c.notes,
            c.profilePhotoUri, c.collectToday, c.collectDueDate,
            c.createdTimestamp, c.lastUpdatedTimestamp, c.reminderEnabled,
            COALESCE((SELECT SUM(CASE WHEN t.transactionType = 'I_PAID' THEN t.amount ELSE 0.0 END) FROM transactions t WHERE t.customerId = c.id), 0.0) AS totalPaid,
            COALESCE((SELECT SUM(CASE WHEN t.transactionType = 'I_RECEIVED' THEN t.amount ELSE 0.0 END) FROM transactions t WHERE t.customerId = c.id), 0.0) AS totalReceived,
            (SELECT MAX(t.dateTimestamp) FROM transactions t WHERE t.customerId = c.id) AS lastTransactionDate
        FROM customers c
        ORDER BY c.lastUpdatedTimestamp DESC, c.id DESC
        """
    )
    fun getCustomerSummariesAllPaged(): PagingSource<Int, CustomerSummaryRowTuple>

    @Query(
        """
        SELECT
            c.id, c.name, c.mobileNumber, c.address, c.email, c.notes,
            c.profilePhotoUri, c.collectToday, c.collectDueDate,
            c.createdTimestamp, c.lastUpdatedTimestamp, c.reminderEnabled,
            COALESCE((SELECT SUM(CASE WHEN t.transactionType = 'I_PAID' THEN t.amount ELSE 0.0 END) FROM transactions t WHERE t.customerId = c.id), 0.0) AS totalPaid,
            COALESCE((SELECT SUM(CASE WHEN t.transactionType = 'I_RECEIVED' THEN t.amount ELSE 0.0 END) FROM transactions t WHERE t.customerId = c.id), 0.0) AS totalReceived,
            (SELECT MAX(t.dateTimestamp) FROM transactions t WHERE t.customerId = c.id) AS lastTransactionDate
        FROM customers c
        WHERE c.collectToday = 1
        ORDER BY c.lastUpdatedTimestamp DESC, c.id DESC
        """
    )
    fun getCustomerSummariesCollectTodayPaged(): PagingSource<Int, CustomerSummaryRowTuple>

    @Query(
        """
        SELECT
            c.id, c.name, c.mobileNumber, c.address, c.email, c.notes,
            c.profilePhotoUri, c.collectToday, c.collectDueDate,
            c.createdTimestamp, c.lastUpdatedTimestamp, c.reminderEnabled,
            COALESCE((SELECT SUM(CASE WHEN t.transactionType = 'I_PAID' THEN t.amount ELSE 0.0 END) FROM transactions t WHERE t.customerId = c.id), 0.0) AS totalPaid,
            COALESCE((SELECT SUM(CASE WHEN t.transactionType = 'I_RECEIVED' THEN t.amount ELSE 0.0 END) FROM transactions t WHERE t.customerId = c.id), 0.0) AS totalReceived,
            (SELECT MAX(t.dateTimestamp) FROM transactions t WHERE t.customerId = c.id) AS lastTransactionDate
        FROM customers c
        WHERE (c.name LIKE :likeQuery ESCAPE '!' OR c.mobileNumber LIKE :likeQuery ESCAPE '!' OR c.address LIKE :likeQuery ESCAPE '!' OR c.email LIKE :likeQuery ESCAPE '!' OR c.notes LIKE :likeQuery ESCAPE '!')
        ORDER BY c.lastUpdatedTimestamp DESC, c.id DESC
        """
    )
    fun searchCustomerSummariesAllPaged(likeQuery: String): PagingSource<Int, CustomerSummaryRowTuple>

    @Query(
        """
        SELECT
            c.id, c.name, c.mobileNumber, c.address, c.email, c.notes,
            c.profilePhotoUri, c.collectToday, c.collectDueDate,
            c.createdTimestamp, c.lastUpdatedTimestamp, c.reminderEnabled,
            COALESCE((SELECT SUM(CASE WHEN t.transactionType = 'I_PAID' THEN t.amount ELSE 0.0 END) FROM transactions t WHERE t.customerId = c.id), 0.0) AS totalPaid,
            COALESCE((SELECT SUM(CASE WHEN t.transactionType = 'I_RECEIVED' THEN t.amount ELSE 0.0 END) FROM transactions t WHERE t.customerId = c.id), 0.0) AS totalReceived,
            (SELECT MAX(t.dateTimestamp) FROM transactions t WHERE t.customerId = c.id) AS lastTransactionDate
        FROM customers c
        WHERE c.collectToday = 1
          AND (c.name LIKE :likeQuery ESCAPE '!' OR c.mobileNumber LIKE :likeQuery ESCAPE '!' OR c.address LIKE :likeQuery ESCAPE '!' OR c.email LIKE :likeQuery ESCAPE '!' OR c.notes LIKE :likeQuery ESCAPE '!')
        ORDER BY c.lastUpdatedTimestamp DESC, c.id DESC
        """
    )
    fun searchCustomerSummariesCollectTodayPaged(likeQuery: String): PagingSource<Int, CustomerSummaryRowTuple>

    @Query(
        """
        SELECT
            c.id, c.name, c.mobileNumber, c.address, c.email, c.notes,
            c.profilePhotoUri, c.collectToday, c.collectDueDate,
            c.createdTimestamp, c.lastUpdatedTimestamp, c.reminderEnabled,
            COALESCE(agg.totalPaid, 0.0) AS totalPaid,
            COALESCE(agg.totalReceived, 0.0) AS totalReceived,
            agg.lastTransactionDate AS lastTransactionDate
        FROM customers c
        LEFT JOIN (
            SELECT
                customerId,
                SUM(CASE WHEN transactionType = 'I_PAID' THEN amount ELSE 0.0 END) AS totalPaid,
                SUM(CASE WHEN transactionType = 'I_RECEIVED' THEN amount ELSE 0.0 END) AS totalReceived,
                MAX(dateTimestamp) AS lastTransactionDate
            FROM transactions
            GROUP BY customerId
        ) agg ON agg.customerId = c.id
        WHERE (COALESCE(agg.totalPaid, 0.0) - COALESCE(agg.totalReceived, 0.0)) > 0.01
          AND (:hasQuery = 0 OR c.name LIKE :likeQuery ESCAPE '!' OR c.mobileNumber LIKE :likeQuery ESCAPE '!' OR c.address LIKE :likeQuery ESCAPE '!' OR c.email LIKE :likeQuery ESCAPE '!' OR c.notes LIKE :likeQuery ESCAPE '!')
        ORDER BY c.lastUpdatedTimestamp DESC, c.id DESC
        """
    )
    fun getCustomerSummariesYouGetPaged(hasQuery: Int, likeQuery: String): PagingSource<Int, CustomerSummaryRowTuple>

    @Query(
        """
        SELECT
            c.id, c.name, c.mobileNumber, c.address, c.email, c.notes,
            c.profilePhotoUri, c.collectToday, c.collectDueDate,
            c.createdTimestamp, c.lastUpdatedTimestamp, c.reminderEnabled,
            COALESCE(agg.totalPaid, 0.0) AS totalPaid,
            COALESCE(agg.totalReceived, 0.0) AS totalReceived,
            agg.lastTransactionDate AS lastTransactionDate
        FROM customers c
        LEFT JOIN (
            SELECT
                customerId,
                SUM(CASE WHEN transactionType = 'I_PAID' THEN amount ELSE 0.0 END) AS totalPaid,
                SUM(CASE WHEN transactionType = 'I_RECEIVED' THEN amount ELSE 0.0 END) AS totalReceived,
                MAX(dateTimestamp) AS lastTransactionDate
            FROM transactions
            GROUP BY customerId
        ) agg ON agg.customerId = c.id
        WHERE (COALESCE(agg.totalPaid, 0.0) - COALESCE(agg.totalReceived, 0.0)) < -0.01
          AND (:hasQuery = 0 OR c.name LIKE :likeQuery ESCAPE '!' OR c.mobileNumber LIKE :likeQuery ESCAPE '!' OR c.address LIKE :likeQuery ESCAPE '!' OR c.email LIKE :likeQuery ESCAPE '!' OR c.notes LIKE :likeQuery ESCAPE '!')
        ORDER BY c.lastUpdatedTimestamp DESC, c.id DESC
        """
    )
    fun getCustomerSummariesYouGivePaged(hasQuery: Int, likeQuery: String): PagingSource<Int, CustomerSummaryRowTuple>

    @Query(
        """
        SELECT
            c.id, c.name, c.mobileNumber, c.address, c.email, c.notes,
            c.profilePhotoUri, c.collectToday, c.collectDueDate,
            c.createdTimestamp, c.lastUpdatedTimestamp, c.reminderEnabled,
            COALESCE(agg.totalPaid, 0.0) AS totalPaid,
            COALESCE(agg.totalReceived, 0.0) AS totalReceived,
            agg.lastTransactionDate AS lastTransactionDate
        FROM customers c
        LEFT JOIN (
            SELECT
                customerId,
                SUM(CASE WHEN transactionType = 'I_PAID' THEN amount ELSE 0.0 END) AS totalPaid,
                SUM(CASE WHEN transactionType = 'I_RECEIVED' THEN amount ELSE 0.0 END) AS totalReceived,
                MAX(dateTimestamp) AS lastTransactionDate
            FROM transactions
            GROUP BY customerId
        ) agg ON agg.customerId = c.id
        WHERE ABS(COALESCE(agg.totalPaid, 0.0) - COALESCE(agg.totalReceived, 0.0)) <= 0.01
          AND (:hasQuery = 0 OR c.name LIKE :likeQuery ESCAPE '!' OR c.mobileNumber LIKE :likeQuery ESCAPE '!' OR c.address LIKE :likeQuery ESCAPE '!' OR c.email LIKE :likeQuery ESCAPE '!' OR c.notes LIKE :likeQuery ESCAPE '!')
        ORDER BY c.lastUpdatedTimestamp DESC, c.id DESC
        """
    )
    fun getCustomerSummariesSettledPaged(hasQuery: Int, likeQuery: String): PagingSource<Int, CustomerSummaryRowTuple>

    @Query("SELECT * FROM customers ORDER BY name ASC, id ASC")
    fun getCustomersPagedForPicker(): PagingSource<Int, CustomerEntity>

    @Query("SELECT * FROM customers WHERE name LIKE :likeQuery ESCAPE '!' OR mobileNumber LIKE :likeQuery ESCAPE '!' ORDER BY name ASC, id ASC")
    fun searchCustomersPagedForPicker(likeQuery: String): PagingSource<Int, CustomerEntity>

    @Query(
        """
        SELECT
            c.id, c.name, c.mobileNumber, c.address, c.email, c.notes,
            c.profilePhotoUri, c.collectToday, c.collectDueDate,
            c.createdTimestamp, c.lastUpdatedTimestamp, c.reminderEnabled,
            COALESCE((SELECT SUM(CASE WHEN t.transactionType = 'I_PAID' THEN t.amount ELSE 0.0 END) FROM transactions t WHERE t.customerId = c.id), 0.0) AS totalPaid,
            COALESCE((SELECT SUM(CASE WHEN t.transactionType = 'I_RECEIVED' THEN t.amount ELSE 0.0 END) FROM transactions t WHERE t.customerId = c.id), 0.0) AS totalReceived,
            (SELECT MAX(t.dateTimestamp) FROM transactions t WHERE t.customerId = c.id) AS lastTransactionDate
        FROM customers c
        WHERE c.mobileNumber != 'System Expense'
          AND (
              c.name LIKE :likeQuery ESCAPE '!'
              OR c.mobileNumber LIKE :likeQuery ESCAPE '!'
              OR c.address LIKE :likeQuery ESCAPE '!'
              OR c.email LIKE :likeQuery ESCAPE '!'
              OR c.notes LIKE :likeQuery ESCAPE '!'
          )
        ORDER BY c.lastUpdatedTimestamp DESC, c.id DESC
        LIMIT :limit
        """
    )
    suspend fun searchCustomersForDashboardDirect(likeQuery: String, limit: Int): List<CustomerSummaryRowTuple>

    @Query(
        """
        SELECT
            c.id AS customerId,
            c.name AS customerName,
            c.mobileNumber AS mobileNumber,
            c.collectDueDate AS dueDateMillis,
            (COALESCE(agg.totalPaid, 0.0) - COALESCE(agg.totalReceived, 0.0)) AS netBalance
        FROM customers c
        INNER JOIN (
            SELECT
                customerId,
                SUM(CASE WHEN transactionType = 'I_PAID' THEN amount ELSE 0.0 END) AS totalPaid,
                SUM(CASE WHEN transactionType = 'I_RECEIVED' THEN amount ELSE 0.0 END) AS totalReceived
            FROM transactions
            GROUP BY customerId
        ) agg ON agg.customerId = c.id
        WHERE c.reminderEnabled = 1
          AND c.collectDueDate IS NOT NULL
          AND c.collectDueDate > 0
          AND c.collectDueDate <= :endOfTodayUtc
          AND (COALESCE(agg.totalPaid, 0.0) - COALESCE(agg.totalReceived, 0.0)) > 0.01
        """
    )
    suspend fun getDueReminderTargetsDirect(endOfTodayUtc: Long): List<DueReminderTargetTuple>

    @Query(
        """
        SELECT
            c.id, c.name, c.mobileNumber, c.address, c.email, c.notes,
            c.profilePhotoUri, c.collectToday, c.collectDueDate,
            c.createdTimestamp, c.lastUpdatedTimestamp, c.reminderEnabled,
            COALESCE((SELECT SUM(CASE WHEN t.transactionType = 'I_PAID' THEN t.amount ELSE 0.0 END) FROM transactions t WHERE t.customerId = c.id), 0.0) AS totalPaid,
            COALESCE((SELECT SUM(CASE WHEN t.transactionType = 'I_RECEIVED' THEN t.amount ELSE 0.0 END) FROM transactions t WHERE t.customerId = c.id), 0.0) AS totalReceived,
            (SELECT MAX(t.dateTimestamp) FROM transactions t WHERE t.customerId = c.id) AS lastTransactionDate
        FROM customers c
        WHERE c.collectDueDate IS NOT NULL AND c.collectDueDate > 0
        ORDER BY c.collectDueDate ASC, c.id ASC
        """
    )
    fun observeDueCustomersSummaryRows(): Flow<List<CustomerSummaryRowTuple>>

    @Query("SELECT * FROM customers WHERE id = :id")
    fun getCustomerById(id: Long): Flow<CustomerEntity?>

    @Query("SELECT * FROM customers WHERE id = :id")
    suspend fun getCustomerByIdDirect(id: Long): CustomerEntity?

    @Query("UPDATE customers SET lastUpdatedTimestamp = :timestamp WHERE id = :customerId")
    suspend fun updateLastUpdatedTimestamp(customerId: Long, timestamp: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCustomer(customer: CustomerEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCustomers(customers: List<CustomerEntity>): List<Long>

    @Update
    suspend fun updateCustomer(customer: CustomerEntity)

    @Query("UPDATE customers SET reminderEnabled = :enabled WHERE id = :customerId")
    suspend fun updateReminderEnabled(customerId: Long, enabled: Boolean)

    @Delete
    suspend fun deleteCustomer(customer: CustomerEntity)

    @Query("DELETE FROM customers")
    suspend fun deleteAllCustomers()
}

data class SummaryPeriodTotalsTuple(
    val totalPaid: Double,
    val totalReceived: Double,
    val entryCount: Int,
    val customerCount: Int
)

data class SummaryChartBucketTuple(
    val bucketKey: String,
    val totalPaid: Double,
    val totalReceived: Double,
    val entryCount: Int
)

data class SummaryTransactionTuple(
    val id: Long,
    val customerId: Long,
    val customerName: String,
    val transactionType: String,
    val amount: Double,
    val comment: String,
    val category: String,
    val paymentMode: String,
    val dateTimestamp: Long,
    val attachmentPath: String?,
    val status: String
)

data class CustomerDetailTotalsTuple(
    val totalPaid: Double,
    val totalReceived: Double,
    val entryCount: Int
)

data class TransactionWithRunningTotalTuple(
    val id: Long,
    val customerId: Long,
    val transactionType: String,
    val amount: Double,
    val dateTimestamp: Long,
    val comment: String,
    val category: String,
    val attachmentPath: String?,
    val paymentMode: String,
    val status: String,
    val synced: Boolean,
    val runningTotal: Double
) {
    fun toTransactionEntity(): TransactionEntity = TransactionEntity(
        id = id,
        customerId = customerId,
        transactionType = transactionType,
        amount = amount,
        dateTimestamp = dateTimestamp,
        comment = comment,
        category = category,
        attachmentPath = attachmentPath,
        paymentMode = paymentMode,
        status = status,
        synced = synced
    )
}

data class RecentTransactionJoinedTuple(
    val id: Long,
    val customerId: Long,
    val transactionType: String,
    val amount: Double,
    val dateTimestamp: Long,
    val comment: String,
    val category: String,
    val attachmentPath: String?,
    val paymentMode: String,
    val status: String,
    val synced: Boolean,
    val customerName: String,
    val customerMobileNumber: String,
    val customerAddress: String,
    val customerEmail: String,
    val customerNotes: String,
    val customerProfilePhotoUri: String?,
    val customerCollectToday: Boolean,
    val customerCollectDueDate: Long?,
    val customerCreatedTimestamp: Long,
    val customerLastUpdatedTimestamp: Long,
    val customerReminderEnabled: Boolean
) {
    fun toTransactionEntity(): TransactionEntity = TransactionEntity(
        id = id,
        customerId = customerId,
        transactionType = transactionType,
        amount = amount,
        dateTimestamp = dateTimestamp,
        comment = comment,
        category = category,
        attachmentPath = attachmentPath,
        paymentMode = paymentMode,
        status = status,
        synced = synced
    )

    fun toCustomerEntity(): CustomerEntity = CustomerEntity(
        id = customerId,
        name = customerName,
        mobileNumber = customerMobileNumber,
        address = customerAddress,
        email = customerEmail,
        notes = customerNotes,
        profilePhotoUri = customerProfilePhotoUri,
        collectToday = customerCollectToday,
        collectDueDate = customerCollectDueDate,
        createdTimestamp = customerCreatedTimestamp,
        lastUpdatedTimestamp = customerLastUpdatedTimestamp,
        reminderEnabled = customerReminderEnabled
    )
}

@Dao
interface TransactionDao {
    @Query("SELECT * FROM transactions WHERE customerId = :customerId ORDER BY dateTimestamp DESC, id DESC")
    fun getTransactionsForCustomer(customerId: Long): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions WHERE customerId = :customerId ORDER BY dateTimestamp DESC, id DESC")
    suspend fun getTransactionsForCustomerDirect(customerId: Long): List<TransactionEntity>

    @Query("SELECT * FROM transactions ORDER BY dateTimestamp DESC, id DESC")
    suspend fun getAllTransactionsDirect(): List<TransactionEntity>

    @Query("SELECT * FROM transactions ORDER BY dateTimestamp DESC, id DESC")
    fun getAllTransactions(): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions WHERE id > :afterId ORDER BY id ASC LIMIT :limit")
    suspend fun getTransactionsChunk(afterId: Long, limit: Int): List<TransactionEntity>

    @Query("SELECT COUNT(*) FROM transactions")
    suspend fun getTransactionCountDirect(): Int

    @Query("SELECT COUNT(*) FROM transactions WHERE attachmentPath IS NOT NULL AND attachmentPath != ''")
    suspend fun getTransactionAttachmentCountDirect(): Int

    @Query("SELECT attachmentPath FROM transactions WHERE attachmentPath IS NOT NULL AND attachmentPath != ''")
    suspend fun getAllTransactionAttachmentPathsDirect(): List<String>

    @Query(
        """
        SELECT id FROM transactions
        WHERE customerId = :customerId
          AND dateTimestamp = :dateTimestamp
          AND transactionType = :txType
          AND ABS(amount - :amount) < 0.005
          AND TRIM(comment) = TRIM(:comment)
        LIMIT 1
        """
    )
    suspend fun findDuplicateTransactionDirect(
        customerId: Long,
        txType: String,
        amount: Double,
        dateTimestamp: Long,
        comment: String
    ): Long?

    @Query("SELECT * FROM transactions WHERE customerId = :customerId ORDER BY dateTimestamp DESC, id DESC")
    fun getTransactionsForCustomerPaged(customerId: Long): PagingSource<Int, TransactionEntity>

    @Query(
        """
        SELECT
            COALESCE(SUM(CASE WHEN transactionType = 'I_PAID' THEN amount ELSE 0.0 END), 0.0) AS totalPaid,
            COALESCE(SUM(CASE WHEN transactionType = 'I_RECEIVED' THEN amount ELSE 0.0 END), 0.0) AS totalReceived,
            COUNT(*) AS entryCount
        FROM transactions
        WHERE customerId = :customerId
        """
    )
    fun observeCustomerDetailTotals(customerId: Long): Flow<CustomerDetailTotalsTuple>

    @Query("SELECT COUNT(*) FROM transactions WHERE customerId = :customerId AND attachmentPath IS NOT NULL AND attachmentPath != ''")
    fun observeGalleryCountForCustomer(customerId: Long): Flow<Int>

    @Query(
        """
        SELECT * FROM transactions
        WHERE customerId = :customerId
          AND attachmentPath IS NOT NULL
          AND attachmentPath != ''
        ORDER BY dateTimestamp DESC, id DESC
        """
    )
    fun getCustomerGalleryTransactionsPaged(customerId: Long): PagingSource<Int, TransactionEntity>

    @Query(
        """
        SELECT * FROM transactions
        WHERE customerId = :customerId
          AND attachmentPath IS NOT NULL
          AND attachmentPath != ''
        ORDER BY dateTimestamp DESC, id DESC
        """
    )
    suspend fun getCustomerGalleryTransactionsDirect(customerId: Long): List<TransactionEntity>

    @Query(
        """
        SELECT DISTINCT CAST(strftime('%Y', dateTimestamp / 1000, 'unixepoch', 'localtime') AS INTEGER)
        FROM transactions
        WHERE customerId = :customerId
        ORDER BY 1 DESC
        """
    )
    suspend fun getCustomerTransactionYearsDirect(customerId: Long): List<Int>

    @Query(
        """
        SELECT
            COALESCE(SUM(CASE WHEN transactionType = 'I_PAID' THEN amount ELSE 0.0 END), 0.0) AS totalPaid,
            COALESCE(SUM(CASE WHEN transactionType = 'I_RECEIVED' THEN amount ELSE 0.0 END), 0.0) AS totalReceived,
            COUNT(*) AS entryCount
        FROM transactions
        WHERE customerId = :customerId
          AND dateTimestamp >= :startMillis
          AND dateTimestamp <= :endMillis
        """
    )
    suspend fun getCustomerPeriodTotalsDirect(
        customerId: Long,
        startMillis: Long,
        endMillis: Long
    ): CustomerDetailTotalsTuple

    @Query(
        """
        SELECT * FROM transactions
        WHERE customerId = :customerId
          AND dateTimestamp >= :startMillis
          AND dateTimestamp <= :endMillis
        ORDER BY dateTimestamp DESC, id DESC
        """
    )
    suspend fun getCustomerTransactionsInRangeDirect(
        customerId: Long,
        startMillis: Long,
        endMillis: Long
    ): List<TransactionEntity>

    @Query(
        """
        SELECT
            t.id, t.customerId, t.transactionType, t.amount, t.dateTimestamp,
            t.comment, t.category, t.attachmentPath, t.paymentMode, t.status, t.synced,
            COALESCE((
                SELECT SUM(CASE WHEN t2.transactionType = 'I_PAID' THEN t2.amount ELSE -t2.amount END)
                FROM transactions t2
                WHERE t2.customerId = t.customerId
                  AND (t2.dateTimestamp < t.dateTimestamp OR (t2.dateTimestamp = t.dateTimestamp AND t2.id <= t.id))
            ), 0.0) AS runningTotal
        FROM transactions t
        WHERE t.customerId = :customerId
        ORDER BY t.dateTimestamp DESC, t.id DESC
        """
    )
    fun getCustomerTransactionsPagedWithTotals(customerId: Long): PagingSource<Int, TransactionWithRunningTotalTuple>

    @Query(
        """
        SELECT
            t.id, t.customerId, t.transactionType, t.amount, t.dateTimestamp,
            t.comment, t.category, t.attachmentPath, t.paymentMode, t.status, t.synced,
            COALESCE((
                SELECT SUM(CASE WHEN t2.transactionType = 'I_PAID' THEN t2.amount ELSE -t2.amount END)
                FROM transactions t2
                WHERE t2.customerId = t.customerId
                  AND (t2.dateTimestamp < t.dateTimestamp OR (t2.dateTimestamp = t.dateTimestamp AND t2.id <= t.id))
            ), 0.0) AS runningTotal
        FROM transactions t
        WHERE t.customerId = :customerId
          AND (
              t.comment LIKE :likeQuery ESCAPE '!'
              OR t.category LIKE :likeQuery ESCAPE '!'
              OR t.paymentMode LIKE :likeQuery ESCAPE '!'
              OR t.status LIKE :likeQuery ESCAPE '!'
              OR (:typeMatch != '' AND t.transactionType = :typeMatch)
              OR (:hasDigits = 1 AND (CAST(t.amount AS TEXT) LIKE :numericLikeQuery ESCAPE '!' OR printf('%.2f', t.amount) LIKE :numericLikeQuery ESCAPE '!'))
              OR (:hasDayRange = 1 AND t.dateTimestamp >= :dayStart AND t.dateTimestamp < :dayEnd)
          )
        ORDER BY t.dateTimestamp DESC, t.id DESC
        """
    )
    fun searchCustomerTransactionsPagedWithTotals(
        customerId: Long,
        likeQuery: String,
        typeMatch: String,
        hasDigits: Int,
        numericLikeQuery: String,
        hasDayRange: Int,
        dayStart: Long,
        dayEnd: Long
    ): PagingSource<Int, TransactionWithRunningTotalTuple>

    @Query(
        """
        SELECT
            t.id, t.customerId, t.transactionType, t.amount, t.dateTimestamp,
            t.comment, t.category, t.attachmentPath, t.paymentMode, t.status, t.synced,
            c.name AS customerName,
            c.mobileNumber AS customerMobileNumber,
            c.address AS customerAddress,
            c.email AS customerEmail,
            c.notes AS customerNotes,
            c.profilePhotoUri AS customerProfilePhotoUri,
            c.collectToday AS customerCollectToday,
            c.collectDueDate AS customerCollectDueDate,
            c.createdTimestamp AS customerCreatedTimestamp,
            c.lastUpdatedTimestamp AS customerLastUpdatedTimestamp,
            c.reminderEnabled AS customerReminderEnabled
        FROM transactions t
        INNER JOIN customers c ON t.customerId = c.id
        ORDER BY t.dateTimestamp DESC, t.id DESC
        LIMIT :limit
        """
    )
    fun observeAllRecentTransactionsWithCustomer(limit: Int): Flow<List<RecentTransactionJoinedTuple>>

    @Query(
        """
        SELECT
            t.id, t.customerId, t.transactionType, t.amount, t.dateTimestamp,
            t.comment, t.category, t.attachmentPath, t.paymentMode, t.status, t.synced,
            c.name AS customerName,
            c.mobileNumber AS customerMobileNumber,
            c.address AS customerAddress,
            c.email AS customerEmail,
            c.notes AS customerNotes,
            c.profilePhotoUri AS customerProfilePhotoUri,
            c.collectToday AS customerCollectToday,
            c.collectDueDate AS customerCollectDueDate,
            c.createdTimestamp AS customerCreatedTimestamp,
            c.lastUpdatedTimestamp AS customerLastUpdatedTimestamp,
            c.reminderEnabled AS customerReminderEnabled
        FROM transactions t
        INNER JOIN customers c ON t.customerId = c.id
        WHERE t.transactionType = :txType
        ORDER BY t.dateTimestamp DESC, t.id DESC
        LIMIT :limit
        """
    )
    fun observeRecentTransactionsByTypeWithCustomer(txType: String, limit: Int): Flow<List<RecentTransactionJoinedTuple>>

    @Query(
        """
        SELECT
            t.id, t.customerId, t.transactionType, t.amount, t.dateTimestamp,
            t.comment, t.category, t.attachmentPath, t.paymentMode, t.status, t.synced,
            c.name AS customerName,
            c.mobileNumber AS customerMobileNumber,
            c.address AS customerAddress,
            c.email AS customerEmail,
            c.notes AS customerNotes,
            c.profilePhotoUri AS customerProfilePhotoUri,
            c.collectToday AS customerCollectToday,
            c.collectDueDate AS customerCollectDueDate,
            c.createdTimestamp AS customerCreatedTimestamp,
            c.lastUpdatedTimestamp AS customerLastUpdatedTimestamp,
            c.reminderEnabled AS customerReminderEnabled
        FROM transactions t
        INNER JOIN customers c ON t.customerId = c.id
        WHERE (
            t.comment LIKE :likeQuery ESCAPE '!'
            OR t.category LIKE :likeQuery ESCAPE '!'
            OR t.paymentMode LIKE :likeQuery ESCAPE '!'
            OR t.status LIKE :likeQuery ESCAPE '!'
            OR c.name LIKE :likeQuery ESCAPE '!'
            OR c.mobileNumber LIKE :likeQuery ESCAPE '!'
            OR (:hasDigits = 1 AND (CAST(t.amount AS TEXT) LIKE :numericLikeQuery ESCAPE '!' OR printf('%.2f', t.amount) LIKE :numericLikeQuery ESCAPE '!'))
            OR (:hasDayRange = 1 AND t.dateTimestamp >= :dayStart AND t.dateTimestamp < :dayEnd)
        )
        ORDER BY t.dateTimestamp DESC, t.id DESC
        LIMIT :limit
        """
    )
    suspend fun searchTransactionsForDashboardDirect(
        likeQuery: String,
        hasDigits: Int,
        numericLikeQuery: String,
        hasDayRange: Int,
        dayStart: Long,
        dayEnd: Long,
        limit: Int
    ): List<RecentTransactionJoinedTuple>

    @Query(
        """
        SELECT
            COALESCE(SUM(CASE WHEN transactionType = 'I_PAID' THEN amount ELSE 0 END), 0.0) AS totalPaid,
            COALESCE(SUM(CASE WHEN transactionType = 'I_RECEIVED' THEN amount ELSE 0 END), 0.0) AS totalReceived,
            COUNT(*) AS entryCount,
            COUNT(DISTINCT customerId) AS customerCount
        FROM transactions
        WHERE dateTimestamp >= :startMillis AND dateTimestamp < :endMillis
        """
    )
    fun observeSummaryPeriodTotals(startMillis: Long, endMillis: Long): Flow<SummaryPeriodTotalsTuple>

    @Query(
        """
        SELECT
            strftime('%Y-%m-%d', dateTimestamp / 1000, 'unixepoch', 'localtime') AS bucketKey,
            COALESCE(SUM(CASE WHEN transactionType = 'I_PAID' THEN amount ELSE 0 END), 0.0) AS totalPaid,
            COALESCE(SUM(CASE WHEN transactionType = 'I_RECEIVED' THEN amount ELSE 0 END), 0.0) AS totalReceived,
            COUNT(*) AS entryCount
        FROM transactions
        WHERE dateTimestamp >= :startMillis AND dateTimestamp < :endMillis
        GROUP BY bucketKey
        ORDER BY bucketKey ASC
        """
    )
    fun observeDailyBuckets(startMillis: Long, endMillis: Long): Flow<List<SummaryChartBucketTuple>>

    @Query(
        """
        SELECT
            strftime('%Y-%m', dateTimestamp / 1000, 'unixepoch', 'localtime') AS bucketKey,
            COALESCE(SUM(CASE WHEN transactionType = 'I_PAID' THEN amount ELSE 0 END), 0.0) AS totalPaid,
            COALESCE(SUM(CASE WHEN transactionType = 'I_RECEIVED' THEN amount ELSE 0 END), 0.0) AS totalReceived,
            COUNT(*) AS entryCount
        FROM transactions
        WHERE dateTimestamp >= :startMillis AND dateTimestamp < :endMillis
        GROUP BY bucketKey
        ORDER BY bucketKey ASC
        """
    )
    fun observeMonthlyBuckets(startMillis: Long, endMillis: Long): Flow<List<SummaryChartBucketTuple>>

    @Query(
        """
        SELECT
            strftime('%Y', dateTimestamp / 1000, 'unixepoch', 'localtime') AS bucketKey,
            COALESCE(SUM(CASE WHEN transactionType = 'I_PAID' THEN amount ELSE 0 END), 0.0) AS totalPaid,
            COALESCE(SUM(CASE WHEN transactionType = 'I_RECEIVED' THEN amount ELSE 0 END), 0.0) AS totalReceived,
            COUNT(*) AS entryCount
        FROM transactions
        WHERE dateTimestamp >= :startMillis AND dateTimestamp < :endMillis
        GROUP BY bucketKey
        ORDER BY bucketKey ASC
        """
    )
    fun observeYearlyBuckets(startMillis: Long, endMillis: Long): Flow<List<SummaryChartBucketTuple>>

    @Query(
        """
        SELECT
            t.id AS id,
            t.customerId AS customerId,
            COALESCE(c.name, 'Customer') AS customerName,
            t.transactionType AS transactionType,
            t.amount AS amount,
            t.comment AS comment,
            t.category AS category,
            t.paymentMode AS paymentMode,
            t.dateTimestamp AS dateTimestamp,
            t.attachmentPath AS attachmentPath,
            t.status AS status
        FROM transactions t
        LEFT JOIN customers c ON t.customerId = c.id
        WHERE t.dateTimestamp >= :startMillis AND t.dateTimestamp < :endMillis
        ORDER BY t.dateTimestamp DESC, t.id DESC
        """
    )
    fun getSummaryTransactionsPaged(startMillis: Long, endMillis: Long): PagingSource<Int, SummaryTransactionTuple>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTransaction(transaction: TransactionEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTransactions(transactions: List<TransactionEntity>): List<Long>

    @Update
    suspend fun updateTransaction(transaction: TransactionEntity)

    @Query("SELECT COUNT(*) FROM transactions WHERE synced = 0")
    fun observeUnsyncedCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM transactions WHERE synced = 0")
    suspend fun getUnsyncedCountDirect(): Int

    @Query("UPDATE transactions SET synced = 1 WHERE synced = 0")
    suspend fun markAllSynced()

    @Delete
    suspend fun deleteTransaction(transaction: TransactionEntity)

    @Query("DELETE FROM transactions")
    suspend fun deleteAllTransactions()
}

data class MonthTotalCountTuple(
    val totalAmount: Double,
    val entryCount: Int
)

data class MonthYearTotalTuple(
    val monthYear: String,
    val totalAmount: Double
)

@Dao
interface MonthlyExpenseDao {
    @Query("SELECT * FROM monthly_expenses ORDER BY dateTimestamp DESC")
    suspend fun getAllExpensesDirect(): List<MonthlyExpenseEntity>

    @Query("SELECT * FROM monthly_expenses ORDER BY dateTimestamp DESC")
    fun getAllExpenses(): Flow<List<MonthlyExpenseEntity>>

    @Query("SELECT * FROM monthly_expenses WHERE monthYear = :monthYear ORDER BY dateTimestamp DESC, id DESC")
    fun getMonthlyExpensesPaged(monthYear: String): PagingSource<Int, MonthlyExpenseEntity>

    @Query("SELECT * FROM monthly_expenses WHERE monthYear = :monthYear ORDER BY dateTimestamp DESC, id DESC")
    suspend fun getMonthlyExpensesByMonthDirect(monthYear: String): List<MonthlyExpenseEntity>

    @Query("SELECT COALESCE(SUM(amount), 0.0) AS totalAmount, COUNT(*) AS entryCount FROM monthly_expenses WHERE monthYear = :monthYear")
    fun observeMonthTotalAndCount(monthYear: String): Flow<MonthTotalCountTuple>

    @Query("SELECT monthYear, COALESCE(SUM(amount), 0.0) AS totalAmount FROM monthly_expenses GROUP BY monthYear")
    fun observeGroupedMonthTotals(): Flow<List<MonthYearTotalTuple>>

    @Query("SELECT monthYear, COALESCE(SUM(amount), 0.0) AS totalAmount FROM monthly_expenses GROUP BY monthYear")
    suspend fun getGroupedMonthTotalsDirect(): List<MonthYearTotalTuple>

    @Query("SELECT * FROM monthly_expenses WHERE id > :afterId ORDER BY id ASC LIMIT :limit")
    suspend fun getExpensesChunk(afterId: Long, limit: Int): List<MonthlyExpenseEntity>

    @Query("SELECT COUNT(*) FROM monthly_expenses")
    suspend fun getExpenseCountDirect(): Int

    @Query("SELECT COUNT(*) FROM monthly_expenses WHERE attachmentPath IS NOT NULL AND attachmentPath != ''")
    suspend fun getExpenseAttachmentCountDirect(): Int

    @Query("SELECT attachmentPath FROM monthly_expenses WHERE attachmentPath IS NOT NULL AND attachmentPath != ''")
    suspend fun getAllExpenseAttachmentPathsDirect(): List<String>

    @Query(
        """
        SELECT id FROM monthly_expenses
        WHERE monthYear = :monthYear
          AND TRIM(title) = TRIM(:title)
          AND ABS(amount - :amount) < 0.005
        LIMIT 1
        """
    )
    suspend fun findDuplicateExpenseDirect(monthYear: String, title: String, amount: Double): Long?

    @Query(
        """
        SELECT * FROM monthly_expenses
        WHERE (
            title LIKE :likeQuery ESCAPE '!'
            OR notes LIKE :likeQuery ESCAPE '!'
            OR category LIKE :likeQuery ESCAPE '!'
            OR monthYear LIKE :likeQuery ESCAPE '!'
            OR (:hasDigits = 1 AND (CAST(amount AS TEXT) LIKE :numericLikeQuery ESCAPE '!' OR printf('%.2f', amount) LIKE :numericLikeQuery ESCAPE '!'))
            OR (:hasDayRange = 1 AND dateTimestamp >= :dayStart AND dateTimestamp < :dayEnd)
        )
        ORDER BY dateTimestamp DESC, id DESC
        LIMIT :limit
        """
    )
    suspend fun searchExpensesForDashboardDirect(
        likeQuery: String,
        hasDigits: Int,
        numericLikeQuery: String,
        hasDayRange: Int,
        dayStart: Long,
        dayEnd: Long,
        limit: Int
    ): List<MonthlyExpenseEntity>

    @Query("SELECT COUNT(*) FROM monthly_expenses WHERE synced = 0")
    fun observeUnsyncedCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM monthly_expenses WHERE synced = 0")
    suspend fun getUnsyncedCountDirect(): Int

    @Query("UPDATE monthly_expenses SET synced = 1 WHERE synced = 0")
    suspend fun markAllSynced()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExpense(expense: MonthlyExpenseEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExpenses(expenses: List<MonthlyExpenseEntity>): List<Long>

    @Update
    suspend fun updateExpense(expense: MonthlyExpenseEntity)

    @Delete
    suspend fun deleteExpense(expense: MonthlyExpenseEntity)

    @Query("DELETE FROM monthly_expenses")
    suspend fun deleteAllExpenses()
}

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories ORDER BY name ASC")
    fun getAllCategories(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories ORDER BY name ASC")
    suspend fun getAllCategoriesDirect(): List<CategoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCategory(category: CategoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCategories(categories: List<CategoryEntity>): List<Long>
}
