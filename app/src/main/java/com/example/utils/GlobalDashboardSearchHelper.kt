package com.example.utils

import com.example.data.MonthlyExpenseEntity
import com.example.ui.CustomerBalanceSummary
import com.example.ui.RecentTransactionEntry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DashboardGlobalSearchResults(
    val query: String = "",
    val customers: List<CustomerBalanceSummary> = emptyList(),
    val transactions: List<RecentTransactionEntry> = emptyList(),
    val expenses: List<MonthlyExpenseEntity> = emptyList()
) {
    val isActive: Boolean get() = query.isNotBlank()
    val isEmpty: Boolean get() = customers.isEmpty() && transactions.isEmpty() && expenses.isEmpty()
}

object GlobalDashboardSearchHelper {

    fun filter(
        query: String,
        customerSummaries: List<CustomerBalanceSummary>,
        allTransactions: List<com.example.data.TransactionEntity>,
        allExpenses: List<MonthlyExpenseEntity>,
        locale: Locale = Locale.getDefault()
    ): DashboardGlobalSearchResults {
        val clean = query.trim()
        if (clean.isBlank()) {
            return DashboardGlobalSearchResults(query = "")
        }

        val q = clean.lowercase(locale)
        val qNumeric = q.replace("₹", "").replace(",", "").replace(" ", "").trim()
        val hasDigits = qNumeric.any { it.isDigit() }

        val fmtShort = SimpleDateFormat("dd MMM yyyy", locale)
        val fmtCompact = SimpleDateFormat("d MMM yyyy", locale)
        val fmtSlash = SimpleDateFormat("dd/MM/yyyy", locale)
        val fmtDash = SimpleDateFormat("dd-MM-yyyy", locale)
        val fmtIso = SimpleDateFormat("yyyy-MM-dd", locale)
        val fmtMonth = SimpleDateFormat("MMMM yyyy", locale)

        fun matchesDate(timestamp: Long): Boolean {
            if (timestamp <= 0L) return false
            val d = Date(timestamp)
            return fmtShort.format(d).lowercase(locale).contains(q) ||
                fmtCompact.format(d).lowercase(locale).contains(q) ||
                fmtSlash.format(d).lowercase(locale).contains(q) ||
                fmtDash.format(d).lowercase(locale).contains(q) ||
                fmtIso.format(d).lowercase(locale).contains(q) ||
                fmtMonth.format(d).lowercase(locale).contains(q)
        }

        fun matchesAmount(amount: Double): Boolean {
            if (!hasDigits || qNumeric.isEmpty()) return false
            val absVal = kotlin.math.abs(amount)
            val plain = if (absVal % 1.0 == 0.0) {
                String.format(Locale.US, "%.0f", absVal)
            } else {
                String.format(Locale.US, "%.2f", absVal)
            }
            val twoDecimals = String.format(Locale.US, "%.2f", absVal)
            val withCommas = if (absVal % 1.0 == 0.0) {
                String.format(Locale.US, "%,.0f", absVal)
            } else {
                String.format(Locale.US, "%,.2f", absVal)
            }
            return plain.contains(qNumeric) ||
                twoDecimals.contains(qNumeric) ||
                withCommas.lowercase(locale).contains(q)
        }

        val matchedCustomers = customerSummaries.filter { summary ->
            val cust = summary.customer
            if (cust.mobileNumber == "System Expense") return@filter false
            cust.name.lowercase(locale).contains(q) ||
                cust.mobileNumber.lowercase(locale).contains(q) ||
                cust.address.lowercase(locale).contains(q) ||
                cust.email.lowercase(locale).contains(q) ||
                cust.notes.lowercase(locale).contains(q) ||
                matchesAmount(summary.netBalance) ||
                matchesDate(summary.lastTransactionDate ?: cust.lastUpdatedTimestamp)
        }

        val customerById = customerSummaries.associate { it.customer.id to it.customer }
        val matchedTransactions = allTransactions.mapNotNull { tx ->
            val cust = customerById[tx.customerId] ?: return@mapNotNull null
            val matches = cust.name.lowercase(locale).contains(q) ||
                cust.mobileNumber.lowercase(locale).contains(q) ||
                tx.comment.lowercase(locale).contains(q) ||
                tx.category.lowercase(locale).contains(q) ||
                tx.paymentMode.lowercase(locale).contains(q) ||
                tx.status.lowercase(locale).contains(q) ||
                matchesAmount(tx.amount) ||
                matchesDate(tx.dateTimestamp)
            if (matches) RecentTransactionEntry(transaction = tx, customer = cust) else null
        }

        val matchedExpenses = allExpenses.filter { exp ->
            exp.title.lowercase(locale).contains(q) ||
                exp.notes.lowercase(locale).contains(q) ||
                exp.category.lowercase(locale).contains(q) ||
                exp.monthYear.lowercase(locale).contains(q) ||
                matchesAmount(exp.amount) ||
                matchesDate(exp.dateTimestamp)
        }

        return DashboardGlobalSearchResults(
            query = clean,
            customers = matchedCustomers,
            transactions = matchedTransactions,
            expenses = matchedExpenses
        )
    }
}
