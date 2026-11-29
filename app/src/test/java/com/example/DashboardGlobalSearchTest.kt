package com.example

import com.example.data.CustomerEntity
import com.example.data.MonthlyExpenseEntity
import com.example.data.TransactionEntity
import com.example.ui.CustomerBalanceSummary
import com.example.utils.GlobalDashboardSearchHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Locale

class DashboardGlobalSearchTest {

    private fun dateMillis(year: Int, monthZeroBased: Int, day: Int): Long {
        return Calendar.getInstance(Locale.US).apply {
            set(year, monthZeroBased, day, 14, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun sampleData(): Triple<List<CustomerBalanceSummary>, List<TransactionEntity>, List<MonthlyExpenseEntity>> {
        val nov24 = dateMillis(2026, Calendar.NOVEMBER, 24)
        val oct12 = dateMillis(2026, Calendar.OCTOBER, 12)

        val ramesh = CustomerEntity(
            id = 1L,
            name = "Ramesh Traders",
            mobileNumber = "9876543210",
            address = "MG Road",
            notes = "Wholesale rice supplier",
            lastUpdatedTimestamp = nov24
        )
        val priya = CustomerEntity(
            id = 2L,
            name = "Priya Kirana",
            mobileNumber = "9123456789",
            address = "Station Road",
            lastUpdatedTimestamp = oct12
        )
        val syntheticExpenseCustomer = CustomerEntity(
            id = 3L,
            name = "Monthly Expenses",
            mobileNumber = "System Expense",
            lastUpdatedTimestamp = nov24
        )

        val summaries = listOf(
            CustomerBalanceSummary(
                customer = ramesh,
                totalPaid = 2500.0,
                totalReceived = 1250.0,
                netBalance = 1250.0,
                lastTransactionDate = nov24
            ),
            CustomerBalanceSummary(
                customer = priya,
                totalPaid = 500.0,
                totalReceived = 1000.0,
                netBalance = -500.0,
                lastTransactionDate = oct12
            ),
            CustomerBalanceSummary(
                customer = syntheticExpenseCustomer,
                totalPaid = 4500.0,
                totalReceived = 0.0,
                netBalance = 4500.0,
                lastTransactionDate = nov24
            )
        )

        val transactions = listOf(
            TransactionEntity(
                id = 10L,
                customerId = 1L,
                transactionType = "I_PAID",
                amount = 1250.0,
                dateTimestamp = nov24,
                comment = "Basmati bags invoice",
                category = "Stock",
                paymentMode = "UPI"
            ),
            TransactionEntity(
                id = 11L,
                customerId = 2L,
                transactionType = "I_RECEIVED",
                amount = 750.50,
                dateTimestamp = oct12,
                comment = "Morning milk payment",
                category = "Dairy",
                paymentMode = "CASH"
            )
        )

        val expenses = listOf(
            MonthlyExpenseEntity(
                id = 100L,
                monthYear = "2026-11",
                title = "Shop Electricity Bill",
                category = "Utilities",
                amount = 4500.0,
                dateTimestamp = nov24,
                notes = "November meter reading"
            )
        )

        return Triple(summaries, transactions, expenses)
    }

    @Test
    fun blankQueryReturnsInactiveEmptyResults() {
        val (summaries, transactions, expenses) = sampleData()
        val result = GlobalDashboardSearchHelper.filter("   ", summaries, transactions, expenses, Locale.US)

        assertFalse(result.isActive)
        assertTrue(result.isEmpty)
        assertTrue(result.customers.isEmpty())
        assertTrue(result.transactions.isEmpty())
        assertTrue(result.expenses.isEmpty())
    }

    @Test
    fun filtersCustomersTransactionsAndExpensesByDescriptionAndExcludesSystemExpenseCustomer() {
        val (summaries, transactions, expenses) = sampleData()

        val customerMatch = GlobalDashboardSearchHelper.filter("Ramesh", summaries, transactions, expenses, Locale.US)
        assertTrue(customerMatch.isActive)
        assertEquals(listOf(1L), customerMatch.customers.map { it.customer.id })
        assertEquals(listOf(10L), customerMatch.transactions.map { it.transaction.id })
        assertTrue(customerMatch.expenses.isEmpty())

        val descMatch = GlobalDashboardSearchHelper.filter("Basmati", summaries, transactions, expenses, Locale.US)
        assertEquals(listOf(10L), descMatch.transactions.map { it.transaction.id })

        val expenseMatch = GlobalDashboardSearchHelper.filter("Electricity", summaries, transactions, expenses, Locale.US)
        assertEquals(listOf(100L), expenseMatch.expenses.map { it.id })
        assertTrue(expenseMatch.customers.isEmpty())

        // Synthetic "System Expense" customer should never surface in customer results
        val syntheticQuery = GlobalDashboardSearchHelper.filter("Monthly Expenses", summaries, transactions, expenses, Locale.US)
        assertTrue(syntheticQuery.customers.isEmpty())
    }

    @Test
    fun filtersAcrossFormattedAndPlainAmounts() {
        val (summaries, transactions, expenses) = sampleData()

        val commaRupee = GlobalDashboardSearchHelper.filter("₹1,250", summaries, transactions, expenses, Locale.US)
        assertEquals(listOf(1L), commaRupee.customers.map { it.customer.id })
        assertEquals(listOf(10L), commaRupee.transactions.map { it.transaction.id })

        val decimalAmount = GlobalDashboardSearchHelper.filter("750.50", summaries, transactions, expenses, Locale.US)
        assertEquals(listOf(11L), decimalAmount.transactions.map { it.transaction.id })

        val expenseAmount = GlobalDashboardSearchHelper.filter("4500", summaries, transactions, expenses, Locale.US)
        assertEquals(listOf(100L), expenseAmount.expenses.map { it.id })
    }

    @Test
    fun filtersAcrossMultipleDateFormats() {
        val (summaries, transactions, expenses) = sampleData()

        val shortDate = GlobalDashboardSearchHelper.filter("24 Nov 2026", summaries, transactions, expenses, Locale.US)
        assertEquals(listOf(1L), shortDate.customers.map { it.customer.id })
        assertEquals(listOf(10L), shortDate.transactions.map { it.transaction.id })
        assertEquals(listOf(100L), shortDate.expenses.map { it.id })

        val slashDate = GlobalDashboardSearchHelper.filter("12/10/2026", summaries, transactions, expenses, Locale.US)
        assertEquals(listOf(2L), slashDate.customers.map { it.customer.id })
        assertEquals(listOf(11L), slashDate.transactions.map { it.transaction.id })
        assertTrue(slashDate.expenses.isEmpty())

        val isoDate = GlobalDashboardSearchHelper.filter("2026-11-24", summaries, transactions, expenses, Locale.US)
        assertEquals(listOf(10L), isoDate.transactions.map { it.transaction.id })
        assertEquals(listOf(100L), isoDate.expenses.map { it.id })
    }
}
