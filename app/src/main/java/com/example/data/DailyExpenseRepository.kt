package com.example.data

import android.content.Context
import androidx.paging.PagingSource
import androidx.room.withTransaction
import com.example.ui.CustomerFilter
import com.example.utils.BackupManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

class DailyExpenseRepository(private val db: AppDatabase, private val context: Context? = null) {
    val customerDao = db.customerDao()
    val transactionDao = db.transactionDao()
    val monthlyExpenseDao = db.monthlyExpenseDao()
    val categoryDao = db.categoryDao()

    private fun isOffline(): Boolean = context != null && !BackupManager.isNetworkAvailable(context)

    private fun onDataModified() {
        context?.let { BackupManager.notifyDataChanged(it) }
    }

    private fun recordOfflineMutationIfNeeded() {
        val ctx = context ?: return
        if (!BackupManager.isNetworkAvailable(ctx)) {
            BackupManager.incrementPendingOfflineMutations(ctx)
        }
    }

    suspend fun <T> runInTransaction(block: suspend () -> T): T = db.withTransaction { block() }

    val allCustomers: Flow<List<CustomerEntity>> = customerDao.getAllCustomers()
    val customersWithTransactions: Flow<List<CustomerWithTransactions>> = customerDao.getCustomersWithTransactions()
    val allTransactions: Flow<List<TransactionEntity>> = transactionDao.getAllTransactions()
    val allExpenses: Flow<List<MonthlyExpenseEntity>> = monthlyExpenseDao.getAllExpenses()
    val allCategories: Flow<List<CategoryEntity>> = categoryDao.getAllCategories()

    fun observeDashboardSummaryTuple(): Flow<DashboardSummaryTuple> =
        customerDao.observeDashboardSummaryTuple()

    suspend fun getDashboardSummaryTupleDirect(): DashboardSummaryTuple =
        customerDao.getDashboardSummaryTupleDirect()

    fun observeRecentTransactionsWithCustomer(
        filterType: String? = null,
        limit: Int = 30
    ): Flow<List<RecentTransactionJoinedTuple>> {
        return when (filterType) {
            "I_PAID", "I_RECEIVED" -> transactionDao.observeRecentTransactionsByTypeWithCustomer(filterType, limit)
            else -> transactionDao.observeAllRecentTransactionsWithCustomer(limit)
        }
    }

    fun getCustomerSummariesPaged(
        filter: CustomerFilter,
        query: String
    ): PagingSource<Int, CustomerSummaryRowTuple> {
        val clean = query.trim()
        val hasQuery = if (clean.isNotBlank()) 1 else 0
        val like = toSqlLikePattern(clean)
        return when (filter) {
            CustomerFilter.ALL -> {
                if (clean.isBlank()) customerDao.getCustomerSummariesAllPaged()
                else customerDao.searchCustomerSummariesAllPaged(like)
            }
            CustomerFilter.COLLECT_TODAY -> {
                if (clean.isBlank()) customerDao.getCustomerSummariesCollectTodayPaged()
                else customerDao.searchCustomerSummariesCollectTodayPaged(like)
            }
            CustomerFilter.YOU_GET -> customerDao.getCustomerSummariesYouGetPaged(hasQuery, like)
            CustomerFilter.YOU_GIVE -> customerDao.getCustomerSummariesYouGivePaged(hasQuery, like)
            CustomerFilter.SETTLED -> customerDao.getCustomerSummariesSettledPaged(hasQuery, like)
        }
    }

    fun getCustomersPagedForPicker(query: String): PagingSource<Int, CustomerEntity> {
        val clean = query.trim()
        return if (clean.isBlank()) {
            customerDao.getCustomersPagedForPicker()
        } else {
            customerDao.searchCustomersPagedForPicker(toSqlLikePattern(clean))
        }
    }

    fun observeCustomerDetailTotals(customerId: Long): Flow<CustomerDetailTotalsTuple> =
        transactionDao.observeCustomerDetailTotals(customerId)

    fun observeGalleryCountForCustomer(customerId: Long): Flow<Int> =
        transactionDao.observeGalleryCountForCustomer(customerId)

    fun getCustomerGalleryTransactionsPaged(customerId: Long): PagingSource<Int, TransactionEntity> =
        transactionDao.getCustomerGalleryTransactionsPaged(customerId)

    fun getCustomerTransactionsPagedWithTotals(
        customerId: Long,
        query: String,
        dayRange: Pair<Long, Long>?
    ): PagingSource<Int, TransactionWithRunningTotalTuple> {
        val clean = query.trim()
        if (clean.isBlank()) {
            return transactionDao.getCustomerTransactionsPagedWithTotals(customerId)
        }
        val lower = clean.lowercase(java.util.Locale.getDefault())
        val typeMatch = when (lower) {
            "paid", "gave" -> "I_PAID"
            "received", "got" -> "I_RECEIVED"
            else -> ""
        }
        val numeric = lower.replace("₹", "").replace(",", "").replace(" ", "").trim()
        val hasDigits = if (numeric.any { it.isDigit() }) 1 else 0
        return transactionDao.searchCustomerTransactionsPagedWithTotals(
            customerId = customerId,
            likeQuery = toSqlLikePattern(clean),
            typeMatch = typeMatch,
            hasDigits = hasDigits,
            numericLikeQuery = toSqlLikePattern(numeric),
            hasDayRange = if (dayRange != null) 1 else 0,
            dayStart = dayRange?.first ?: 0L,
            dayEnd = dayRange?.second ?: 0L
        )
    }

    fun getMonthlyExpensesPaged(monthYear: String): PagingSource<Int, MonthlyExpenseEntity> =
        monthlyExpenseDao.getMonthlyExpensesPaged(monthYear)

    fun observeMonthTotalAndCount(monthYear: String): Flow<MonthTotalCountTuple> =
        monthlyExpenseDao.observeMonthTotalAndCount(monthYear)

    fun observeGroupedMonthTotals(): Flow<List<MonthYearTotalTuple>> =
        monthlyExpenseDao.observeGroupedMonthTotals()

    suspend fun getMonthlyExpensesByMonthDirect(monthYear: String): List<MonthlyExpenseEntity> =
        monthlyExpenseDao.getMonthlyExpensesByMonthDirect(monthYear)

    suspend fun getGroupedMonthTotalsDirect(): List<MonthYearTotalTuple> =
        monthlyExpenseDao.getGroupedMonthTotalsDirect()

    suspend fun getDeductionCustomersDirect(): List<CustomerEntity> =
        customerDao.getDeductionCustomersDirect()

    suspend fun searchCustomersForDashboardDirect(query: String, limit: Int = 25): List<CustomerSummaryRowTuple> =
        customerDao.searchCustomersForDashboardDirect(toSqlLikePattern(query.trim()), limit)

    suspend fun searchTransactionsForDashboardDirect(
        query: String,
        numericQuery: String,
        hasDigits: Boolean,
        dayRange: Pair<Long, Long>?,
        limit: Int = 25
    ): List<RecentTransactionJoinedTuple> = transactionDao.searchTransactionsForDashboardDirect(
        likeQuery = toSqlLikePattern(query.trim()),
        hasDigits = if (hasDigits) 1 else 0,
        numericLikeQuery = toSqlLikePattern(numericQuery),
        hasDayRange = if (dayRange != null) 1 else 0,
        dayStart = dayRange?.first ?: 0L,
        dayEnd = dayRange?.second ?: 0L,
        limit = limit
    )

    suspend fun searchExpensesForDashboardDirect(
        query: String,
        numericQuery: String,
        hasDigits: Boolean,
        dayRange: Pair<Long, Long>?,
        limit: Int = 25
    ): List<MonthlyExpenseEntity> = monthlyExpenseDao.searchExpensesForDashboardDirect(
        likeQuery = toSqlLikePattern(query.trim()),
        hasDigits = if (hasDigits) 1 else 0,
        numericLikeQuery = toSqlLikePattern(numericQuery),
        hasDayRange = if (dayRange != null) 1 else 0,
        dayStart = dayRange?.first ?: 0L,
        dayEnd = dayRange?.second ?: 0L,
        limit = limit
    )

    fun observeUnsyncedEntriesCount(): Flow<Int> = combine(
        transactionDao.observeUnsyncedCount(),
        monthlyExpenseDao.observeUnsyncedCount()
    ) { txCount, expCount -> txCount + expCount }

    fun getCustomerById(id: Long): Flow<CustomerEntity?> = customerDao.getCustomerById(id)

    fun getTransactionsForCustomerPaged(customerId: Long): PagingSource<Int, TransactionEntity> {
        return transactionDao.getTransactionsForCustomerPaged(customerId)
    }

    fun observeSummaryPeriodTotals(startMillis: Long, endMillis: Long): Flow<SummaryPeriodTotalsTuple> =
        transactionDao.observeSummaryPeriodTotals(startMillis, endMillis)

    fun observeDailyBuckets(startMillis: Long, endMillis: Long): Flow<List<SummaryChartBucketTuple>> =
        transactionDao.observeDailyBuckets(startMillis, endMillis)

    fun observeMonthlyBuckets(startMillis: Long, endMillis: Long): Flow<List<SummaryChartBucketTuple>> =
        transactionDao.observeMonthlyBuckets(startMillis, endMillis)

    fun observeYearlyBuckets(startMillis: Long, endMillis: Long): Flow<List<SummaryChartBucketTuple>> =
        transactionDao.observeYearlyBuckets(startMillis, endMillis)

    fun getSummaryTransactionsPaged(startMillis: Long, endMillis: Long): PagingSource<Int, SummaryTransactionTuple> =
        transactionDao.getSummaryTransactionsPaged(startMillis, endMillis)

    fun getTransactionsForCustomer(customerId: Long): Flow<List<TransactionEntity>> =
        transactionDao.getTransactionsForCustomer(customerId)

    suspend fun getTransactionsForCustomerDirect(customerId: Long): List<TransactionEntity> =
        transactionDao.getTransactionsForCustomerDirect(customerId)

    fun observeDueCustomers(): Flow<List<CustomerSummaryRowTuple>> =
        customerDao.observeDueCustomersSummaryRows()

    suspend fun getCustomerGalleryTransactionsDirect(customerId: Long): List<TransactionEntity> =
        transactionDao.getCustomerGalleryTransactionsDirect(customerId)

    suspend fun getCustomerTransactionYearsDirect(customerId: Long): List<Int> =
        transactionDao.getCustomerTransactionYearsDirect(customerId)

    suspend fun getCustomerPeriodTotalsDirect(
        customerId: Long,
        startMillis: Long,
        endMillis: Long
    ): CustomerDetailTotalsTuple =
        transactionDao.getCustomerPeriodTotalsDirect(customerId, startMillis, endMillis)

    suspend fun getCustomerTransactionsInRangeDirect(
        customerId: Long,
        startMillis: Long,
        endMillis: Long
    ): List<TransactionEntity> =
        transactionDao.getCustomerTransactionsInRangeDirect(customerId, startMillis, endMillis)

    suspend fun insertCustomer(customer: CustomerEntity): Long {
        val id = customerDao.insertCustomer(customer)
        recordOfflineMutationIfNeeded()
        onDataModified()
        return id
    }

    suspend fun updateCustomer(customer: CustomerEntity) {
        customerDao.updateCustomer(customer)
        recordOfflineMutationIfNeeded()
        onDataModified()
    }

    suspend fun updateCustomerReminderEnabled(customerId: Long, enabled: Boolean) {
        customerDao.updateReminderEnabled(customerId, enabled)
        onDataModified()
    }

    suspend fun deleteCustomer(customer: CustomerEntity) {
        customerDao.deleteCustomer(customer)
        recordOfflineMutationIfNeeded()
        onDataModified()
    }

    suspend fun insertTransaction(transaction: TransactionEntity): Long {
        val entryToInsert = if (isOffline()) transaction.copy(synced = false) else transaction.copy(synced = true)
        val id = db.withTransaction {
            val insertedId = transactionDao.insertTransaction(entryToInsert)
            customerDao.updateLastUpdatedTimestamp(entryToInsert.customerId, System.currentTimeMillis())
            insertedId
        }
        onDataModified()
        return id
    }

    suspend fun insertTransactionsBatch(transactions: List<TransactionEntity>): List<Long> {
        if (transactions.isEmpty()) return emptyList()
        val offline = isOffline()
        val adjusted = transactions.map { if (offline) it.copy(synced = false) else it.copy(synced = true) }
        val now = System.currentTimeMillis()
        val ids = db.withTransaction {
            val inserted = transactionDao.insertTransactions(adjusted)
            val customerIds = adjusted.map { it.customerId }.distinct()
            customerIds.forEach { cId ->
                customerDao.updateLastUpdatedTimestamp(cId, now)
            }
            inserted
        }
        onDataModified()
        return ids
    }

    suspend fun updateTransaction(transaction: TransactionEntity) {
        val entryToUpdate = if (isOffline()) transaction.copy(synced = false) else transaction.copy(synced = true)
        db.withTransaction {
            transactionDao.updateTransaction(entryToUpdate)
            customerDao.updateLastUpdatedTimestamp(entryToUpdate.customerId, System.currentTimeMillis())
        }
        onDataModified()
    }

    suspend fun deleteTransaction(transaction: TransactionEntity) {
        db.withTransaction {
            transactionDao.deleteTransaction(transaction)
            customerDao.updateLastUpdatedTimestamp(transaction.customerId, System.currentTimeMillis())
        }
        recordOfflineMutationIfNeeded()
        onDataModified()
    }

    suspend fun insertExpense(expense: MonthlyExpenseEntity): Long {
        val entryToInsert = if (isOffline()) expense.copy(synced = false) else expense.copy(synced = true)
        val id = monthlyExpenseDao.insertExpense(entryToInsert)
        onDataModified()
        return id
    }

    suspend fun updateExpense(expense: MonthlyExpenseEntity) {
        val entryToUpdate = if (isOffline()) expense.copy(synced = false) else expense.copy(synced = true)
        monthlyExpenseDao.updateExpense(entryToUpdate)
        onDataModified()
    }

    suspend fun deleteExpense(expense: MonthlyExpenseEntity) {
        monthlyExpenseDao.deleteExpense(expense)
        recordOfflineMutationIfNeeded()
        onDataModified()
    }

    suspend fun markAllEntriesSynced() {
        db.withTransaction {
            transactionDao.markAllSynced()
            monthlyExpenseDao.markAllSynced()
        }
    }

    suspend fun insertCategory(category: CategoryEntity): Long {
        val id = categoryDao.insertCategory(category)
        onDataModified()
        return id
    }

    suspend fun getAllActiveImagePaths(): Set<String> {
        val custPhotos = customerDao.getAllCustomerPhotoPathsDirect()
        val txAttachments = transactionDao.getAllTransactionAttachmentPathsDirect()
        val expAttachments = monthlyExpenseDao.getAllExpenseAttachmentPathsDirect()
        val result = HashSet<String>(custPhotos.size + txAttachments.size + expAttachments.size)
        custPhotos.forEach { raw ->
            raw.split('|', ',').forEach { p ->
                val trimmed = p.trim()
                if (trimmed.isNotEmpty()) result.add(trimmed)
            }
        }
        txAttachments.forEach { raw ->
            raw.split('|', ',').forEach { p ->
                val trimmed = p.trim()
                if (trimmed.isNotEmpty()) result.add(trimmed)
            }
        }
        expAttachments.forEach { raw ->
            raw.split('|', ',').forEach { p ->
                val trimmed = p.trim()
                if (trimmed.isNotEmpty()) result.add(trimmed)
            }
        }
        return result
    }

    companion object {
        fun toSqlLikePattern(raw: String): String {
            val escaped = raw
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_")
            return "%$escaped%"
        }
    }
}
