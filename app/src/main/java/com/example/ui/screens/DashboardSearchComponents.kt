package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.MonthlyExpenseEntity
import com.example.ui.CustomerBalanceSummary
import com.example.ui.theme.LedgerTheme
import com.example.utils.LedgerDateFormatter
import com.example.utils.LocalAppStrings
import java.util.Locale

@Composable
fun DashboardGlobalSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LedgerTheme.colors
    val s = LocalAppStrings.current
    val focusManager = LocalFocusManager.current

    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = {
            Text(
                text = s.dashboardGlobalSearchPlaceholder,
                fontSize = 13.sp,
                color = c.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        leadingIcon = {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = null,
                tint = c.greenPrimary
            )
        },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(
                    onClick = onClear,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("dashboard_global_search_clear")
                ) {
                    Icon(
                        imageVector = Icons.Default.Clear,
                        contentDescription = s.close,
                        tint = c.textSecondary
                    )
                }
            }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        textStyle = LocalTextStyle.current.copy(
            color = c.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium
        ),
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedBorderColor = c.borderStrong,
            focusedBorderColor = c.greenPrimary,
            cursorColor = c.greenPrimary,
            focusedTextColor = c.textPrimary,
            unfocusedTextColor = c.textPrimary,
            focusedContainerColor = c.card,
            unfocusedContainerColor = c.card,
            focusedPlaceholderColor = c.textMuted,
            unfocusedPlaceholderColor = c.textMuted
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("dashboard_global_search_input")
    )
}

@Composable
fun GlobalSearchSectionHeader(
    title: String,
    count: Int,
    modifier: Modifier = Modifier
) {
    val c = LedgerTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title.uppercase(Locale.getDefault()),
            fontSize = 11.sp,
            fontWeight = FontWeight.ExtraBold,
            color = c.textSecondary,
            letterSpacing = 0.6.sp
        )
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = c.cardElevated
        ) {
            Text(
                text = count.toString(),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = c.textPrimary,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
fun GlobalSearchCustomerCard(
    summary: CustomerBalanceSummary,
    onClick: () -> Unit
) {
    val c = LedgerTheme.colors
    val s = LocalAppStrings.current
    val customer = summary.customer
    val netBalance = summary.netBalance
    val lastActivityMs = summary.lastTransactionDate ?: customer.lastUpdatedTimestamp

    val formattedBalance = formatDashboardCurrency(kotlin.math.abs(netBalance))
    val isCollect = netBalance > 0.01
    val isPay = netBalance < -0.01
    val amountColor = when {
        isCollect -> c.greenPrimary
        isPay -> c.redDebit
        else -> c.textMuted
    }
    val statusLabel = when {
        isCollect -> s.youllGet
        isPay -> s.youGave
        else -> s.settled
    }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = c.card),
        border = BorderStroke(1.dp, c.border),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.5.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .testTag("global_search_customer_${customer.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(c.greenTint),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = customer.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = c.greenPrimary
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = customer.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = c.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = buildString {
                    if (customer.mobileNumber.isNotBlank()) {
                        append(customer.mobileNumber)
                    }
                    val dateStr = LedgerDateFormatter.formatLastEntryDateTime(lastActivityMs)
                    if (dateStr.isNotBlank()) {
                        if (isNotEmpty()) append(" • ")
                        append(dateStr)
                    }
                }
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        fontSize = 11.5.sp,
                        color = c.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = formattedBalance,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = amountColor
                )
                Text(
                    text = statusLabel,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = amountColor
                )
            }
        }
    }
}

@Composable
fun GlobalSearchExpenseCard(
    expense: MonthlyExpenseEntity,
    onClick: () -> Unit
) {
    val c = LedgerTheme.colors
    val s = LocalAppStrings.current
    val formattedAmount = formatDashboardCurrency(expense.amount)
    val dateLabel = LedgerDateFormatter.formatDateWithYear(expense.dateTimestamp)

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = c.card),
        border = BorderStroke(1.dp, c.border),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.5.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .testTag("global_search_expense_${expense.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(c.redTint),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ReceiptLong,
                    contentDescription = s.expenses,
                    tint = c.redDebit,
                    modifier = Modifier.size(20.dp)
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = expense.title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = c.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = buildString {
                    if (expense.category.isNotBlank()) {
                        append(expense.category)
                    }
                    if (dateLabel.isNotBlank()) {
                        if (isNotEmpty()) append(" • ")
                        append(dateLabel)
                    }
                }
                if (meta.isNotBlank()) {
                    Text(
                        text = meta,
                        fontSize = 11.5.sp,
                        color = c.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (expense.notes.isNotBlank()) {
                    Text(
                        text = expense.notes,
                        fontSize = 10.5.sp,
                        color = c.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = formattedAmount,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = c.redDebit
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = c.redTint
                ) {
                    Text(
                        text = s.expenses.uppercase(Locale.getDefault()),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = c.redDebit,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun GlobalSearchEmptyCard(modifier: Modifier = Modifier) {
    val c = LedgerTheme.colors
    val s = LocalAppStrings.current
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = c.card),
        border = BorderStroke(1.dp, c.border),
        modifier = modifier
            .fillMaxWidth()
            .testTag("global_search_empty_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Default.SearchOff,
                contentDescription = null,
                tint = c.textMuted,
                modifier = Modifier.size(44.dp)
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = s.noGlobalSearchResults,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = c.textPrimary
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = s.noGlobalSearchResultsHint,
                fontSize = 12.sp,
                color = c.textMuted
            )
        }
    }
}

private fun formatDashboardCurrency(amount: Double): String {
    return if (amount % 1.0 == 0.0) {
        String.format(Locale.US, "₹%,.0f", amount)
    } else {
        String.format(Locale.US, "₹%,.2f", amount)
    }
}
