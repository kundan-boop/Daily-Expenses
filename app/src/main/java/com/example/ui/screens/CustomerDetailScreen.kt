package com.example.ui.screens

import android.app.DatePickerDialog
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import com.example.data.CustomerDetailTotalsTuple
import com.example.data.CustomerEntity
import com.example.data.TransactionEntity
import com.example.ui.DailyExpenseViewModel
import com.example.ui.gallery.CustomerGalleryItem
import com.example.ui.gallery.CustomerGalleryScreen
import com.example.ui.gallery.FullScreenImageViewer
import com.example.ui.theme.*
import com.example.utils.LedgerDateFormatter
import com.example.utils.LocalAppStrings
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CustomerDetailScreen(
    customerId: Long,
    viewModel: DailyExpenseViewModel,
    onBackClick: () -> Unit,
    onAddEntryClick: (type: String) -> Unit, // "I_PAID" or "I_RECEIVED"
    onEditEntryClick: (TransactionEntity) -> Unit,
    onEditCustomerClick: (CustomerEntity) -> Unit
) {
    val context = LocalContext.current
    val c = LedgerTheme.colors
    val s = LocalAppStrings.current

    val customerState by remember(customerId) {
        viewModel.getCustomerFlow(customerId)
    }.collectAsStateWithLifecycle(initialValue = null)

    val customer = customerState
    if (customer == null) {
        BackHandler(enabled = true) { onBackClick() }
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            containerColor = c.background,
            topBar = {
                Surface(color = c.card, shadowElevation = 2.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = onBackClick,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("customer_detail_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = s.back,
                                tint = c.textPrimary
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = c.greenPrimary)
            }
        }
        return
    }

    val scope = rememberCoroutineScope()
    val detailTotals by viewModel.customerDetailTotalsFlow.collectAsStateWithLifecycle()
    val galleryCount by viewModel.customerGalleryCountFlow.collectAsStateWithLifecycle()

    // Independent Transaction Search State & Paging 3 SQL Results from ViewModel
    val searchQuery by viewModel.transactionSearchQuery.collectAsStateWithLifecycle()
    val pagedTxTuples = viewModel.customerDetailTransactionsPagedFlow.collectAsLazyPagingItems()
    var isSearchVisible by remember { mutableStateOf(false) }

    // Set active customer in ViewModel for transaction search and clear on exit
    DisposableEffect(customer.id) {
        viewModel.setActiveCustomerDetailId(customer.id)
        onDispose {
            viewModel.clearTransactionSearchQuery()
            viewModel.setActiveCustomerDetailId(null)
        }
    }

    val view = LocalView.current
    val isImeVisible = WindowInsets.isImeVisible
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    // Single deterministic BackHandler so predictive back & IME transitions never race
    var showGalleryOverlay by remember { mutableStateOf(false) }
    var viewingImageTarget by remember { mutableStateOf<Pair<Long, String>?>(null) }
    var viewerItems by remember { mutableStateOf<List<CustomerGalleryItem>>(emptyList()) }
    var viewerInitialIndex by remember { mutableIntStateOf(0) }

    BackHandler(enabled = !showGalleryOverlay && viewingImageTarget == null) {
        val liveImeVisible = isImeVisible ||
            (ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true)
        when {
            liveImeVisible -> {
                keyboardController?.hide()
                focusManager.clearFocus()
            }
            isSearchVisible || searchQuery.isNotEmpty() -> {
                isSearchVisible = false
                viewModel.clearTransactionSearchQuery()
                focusManager.clearFocus()
            }
            else -> {
                viewModel.clearTransactionSearchQuery()
                onBackClick()
            }
        }
    }

    val totalPaid = detailTotals.totalPaid
    val totalReceived = detailTotals.totalReceived
    val netBalance = totalPaid - totalReceived // Positive = YOU GET, Negative = YOU GIVE

    var showDeleteCustomerDialog by remember { mutableStateOf(false) }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }
    var selectedTxForDelete by remember { mutableStateOf<TransactionEntity?>(null) }
    var showPdfExportSheet by remember { mutableStateOf(false) }

    val txListState = rememberLazyListState()
    val searchTxListState = rememberLazyListState()
    var lastTopTxId by remember(customer.id) { mutableStateOf<Long?>(null) }
    val topTxId by remember {
        derivedStateOf {
            if (pagedTxTuples.itemCount > 0) pagedTxTuples.peek(0)?.id else null
        }
    }
    LaunchedEffect(topTxId) {
        if (topTxId != null) {
            if (lastTopTxId != null && topTxId != lastTopTxId && !txListState.isScrollInProgress && searchQuery.isBlank()) {
                txListState.animateScrollToItem(0)
            }
            lastTopTxId = topTxId
        }
    }

    var isHeaderExpanded by remember { mutableStateOf(true) }
    val nestedScrollConnection = remember {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPreScroll(
                available: androidx.compose.ui.geometry.Offset,
                source: androidx.compose.ui.input.nestedscroll.NestedScrollSource
            ): androidx.compose.ui.geometry.Offset {
                val delta = available.y
                if (delta < -8f) {
                    // Scrolling top -> down: only customer name bar stays sticky at top
                    isHeaderExpanded = false
                } else if (delta > 8f) {
                    // Scrolling bottom -> top: customer name bar, balance card, and search become sticky together
                    isHeaderExpanded = true
                }
                return androidx.compose.ui.geometry.Offset.Zero
            }
        }
    }

    val activeListState = if (searchQuery.isNotBlank()) searchTxListState else txListState
    val firstVisibleItemIndex by remember { derivedStateOf { activeListState.firstVisibleItemIndex } }
    val firstVisibleItemScrollOffset by remember { derivedStateOf { activeListState.firstVisibleItemScrollOffset } }

    LaunchedEffect(firstVisibleItemIndex, firstVisibleItemScrollOffset) {
        if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset <= 5) {
            isHeaderExpanded = true
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Surface(
                color = c.card,
                shadowElevation = 2.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(bottom = 8.dp)
                ) {
                    // Top row: Back button, Customer Name (auto-adjusts height/lines), and Action Icons (Call, Edit, Delete)
                    val isDeduction = customer.name.contains("Deduction", ignoreCase = true)
                    val hasSubDetails = customer.mobileNumber.isNotBlank() || isDeduction || customer.collectToday || customer.collectDueDate != null

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .wrapContentHeight()
                            .padding(start = 2.dp, end = 6.dp, top = 2.dp, bottom = if (hasSubDetails) 2.dp else 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = {
                                keyboardController?.hide()
                                focusManager.clearFocus()
                                isSearchVisible = false
                                viewModel.clearTransactionSearchQuery()
                                onBackClick()
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("customer_detail_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = s.back,
                                tint = c.textPrimary
                            )
                        }

                        Text(
                            text = customer.name,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 18.sp,
                            color = c.textPrimary,
                            lineHeight = 22.sp,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                                .wrapContentHeight()
                                .testTag("customer_detail_name")
                        )

                        // Right-side Action Icons (Call, Edit, Delete) - 48dp min touch targets for accessibility
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(0.dp),
                            modifier = Modifier.wrapContentHeight()
                        ) {
                            if (customer.mobileNumber.isNotBlank()) {
                                IconButton(
                                    onClick = {
                                        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${customer.mobileNumber}"))
                                        context.startActivity(intent)
                                    },
                                    modifier = Modifier.size(44.dp)
                                ) {
                                    Icon(Icons.Default.Call, contentDescription = "Call Customer", tint = c.blueAccent, modifier = Modifier.size(20.dp))
                                }
                            }

                            IconButton(
                                onClick = { onEditCustomerClick(customer) },
                                modifier = Modifier
                                    .size(44.dp)
                                    .testTag("customer_detail_edit_button")
                            ) {
                                Icon(Icons.Default.Edit, contentDescription = s.editCustomer, tint = c.greenPrimary, modifier = Modifier.size(20.dp))
                            }

                            IconButton(
                                onClick = { showDeleteCustomerDialog = true },
                                modifier = Modifier.size(44.dp)
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete Customer", tint = c.redDebit, modifier = Modifier.size(20.dp))
                            }
                        }
                    }

                    // Second row (if present): Left-aligned Phone Number & Badges directly under name
                    if (hasSubDetails) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 52.dp, end = 12.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (customer.mobileNumber.isNotBlank()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Phone,
                                        contentDescription = "Phone Number",
                                        tint = c.textMuted,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = customer.mobileNumber,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = c.textMuted
                                    )
                                }
                            }

                            if (isDeduction) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = c.redTint
                                ) {
                                    Text(
                                        text = "EXPENSE ACCOUNT",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = c.redDebit,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                    )
                                }
                            }

                            if (customer.collectToday || customer.collectDueDate != null) {
                                val endOfTodayMs = remember {
                                    Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                                        set(Calendar.HOUR_OF_DAY, 23)
                                        set(Calendar.MINUTE, 59)
                                        set(Calendar.SECOND, 59)
                                        set(Calendar.MILLISECOND, 999)
                                    }.timeInMillis
                                }

                                val isPastOrToday = if (customer.collectDueDate != null) {
                                    customer.collectDueDate <= endOfTodayMs
                                } else {
                                    true
                                }

                                val badgeBgColor = if (isPastOrToday) c.redTint else c.greenTint
                                val badgeTextColor = if (isPastOrToday) c.redDebit else c.greenPrimary

                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = badgeBgColor
                                ) {
                                    val dateStr = remember(customer.collectDueDate, s.collectTodayBadge) {
                                        val dueMs = customer.collectDueDate
                                        if (dueMs != null) {
                                            "DUE: " + LedgerDateFormatter.formatDateUtc(dueMs).uppercase(Locale.getDefault())
                                        } else {
                                            s.collectTodayBadge.uppercase(Locale.getDefault())
                                        }
                                    }
                                    Text(
                                        text = dateStr,
                                        fontSize = 8.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = badgeTextColor,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        bottomBar = {
            // "I PAID" and "I RECEIVED" Fixed Action Bar
            Surface(
                shadowElevation = 12.dp,
                color = c.card,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp)
                            .navigationBarsPadding()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                    // I PAID (You Gave Money) Button
                    Button(
                        onClick = { onAddEntryClick("I_PAID") },
                        colors = ButtonDefaults.buttonColors(containerColor = c.redDebit, contentColor = Color.White),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("i_paid_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.RemoveCircleOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            s.iPaidGave,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                    }

                    // I RECEIVED (Customer Paid You) Button
                    Button(
                        onClick = { onAddEntryClick("I_RECEIVED") },
                        colors = ButtonDefaults.buttonColors(containerColor = c.greenPrimary, contentColor = Color.White),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("i_received_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.AddCircleOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            s.iReceivedGot,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                    }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(c.background)
        ) {
            val isDeductionCustomer = customer.name.contains("Deduction", ignoreCase = true)

            // Collapsible Header Details (Balance Card, Transactions Header & Search Input)
            AnimatedVisibility(
                visible = isHeaderExpanded,
                enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut()
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    // Compact Balance Header Card
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = when {
                                isDeductionCustomer -> c.redTint
                                netBalance > 0.01 -> c.greenTint
                                netBalance < -0.01 -> c.redTint
                                else -> c.cardElevated
                            }
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Column(modifier = Modifier.padding(end = 8.dp)) {
                                    Text(
                                        text = if (isDeductionCustomer) "TOTAL EXPENSE" else "NET CURRENT BALANCE",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = c.textMuted,
                                        letterSpacing = 0.5.sp
                                    )
                                    Text(
                                        text = String.format(Locale.US, "₹ %,.2f", Math.abs(netBalance)),
                                        fontSize = 20.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = when {
                                            isDeductionCustomer -> c.redDebit
                                            netBalance > 0.01 -> c.greenPrimary
                                            netBalance < -0.01 -> c.redDebit
                                            else -> c.textSecondary
                                        }
                                    )
                                    Text(
                                        text = when {
                                            isDeductionCustomer -> "EXPENSE ACCOUNT"
                                            netBalance > 0.01 -> s.youllGet
                                            netBalance < -0.01 -> s.youGave
                                            else -> s.settled
                                        },
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = when {
                                            isDeductionCustomer -> c.redDebit
                                            netBalance > 0.01 -> c.greenPrimary
                                            netBalance < -0.01 -> c.redDebit
                                            else -> c.textMuted
                                        }
                                    )
                                }

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            showPdfExportSheet = true
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, c.blueAccent.copy(alpha = 0.5f)),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.heightIn(min = 38.dp)
                                    ) {
                                        Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(14.dp), tint = c.blueAccent)
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(s.exportPdf, fontSize = 11.sp, color = c.blueAccent, fontWeight = FontWeight.Bold, maxLines = 1)
                                    }

                                    Button(
                                        onClick = {
                                            val message = viewModel.getWhatsAppReminderText(customer.name, netBalance)
                                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_TEXT, message)
                                            }
                                            context.startActivity(Intent.createChooser(shareIntent, "Send Payment Reminder"))
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = c.blueAccent, contentColor = Color.White),
                                        shape = RoundedCornerShape(8.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.heightIn(min = 38.dp)
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(14.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Reminder", fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(6.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${s.totalGaveLabel}: ₹${String.format(Locale.US, "%,.0f", totalPaid)}",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = c.redDebit
                                )
                                Text(
                                    text = "${s.totalGotLabel}: ₹${String.format(Locale.US, "%,.0f", totalReceived)}",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = c.greenPrimary
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Transaction History",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = c.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            OutlinedButton(
                                onClick = { showGalleryOverlay = true },
                                shape = RoundedCornerShape(10.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, c.greenPrimary.copy(alpha = 0.45f)),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = c.greenTint,
                                    contentColor = c.greenPrimary
                                ),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                modifier = Modifier
                                    .heightIn(min = 36.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("customer_gallery_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PhotoLibrary,
                                    contentDescription = "Open Customer Gallery",
                                    tint = c.greenPrimary,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (galleryCount > 0) "${s.viewGallery} ($galleryCount)" else s.viewGallery,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = c.greenPrimary,
                                    maxLines = 1
                                )
                            }

                            IconButton(
                                onClick = {
                                    isSearchVisible = !isSearchVisible
                                    if (!isSearchVisible) {
                                        viewModel.clearTransactionSearchQuery()
                                    }
                                },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("customer_detail_search_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = s.searchTransactionsPlaceholder,
                                    tint = if (isSearchVisible || searchQuery.isNotEmpty()) c.blueAccent else c.textSecondary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    if (isSearchVisible) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { viewModel.setTransactionSearchQuery(it) },
                            placeholder = { Text(s.searchTransactionsPlaceholder, fontSize = 12.sp, color = c.textMuted) },
                            leadingIcon = {
                                Icon(Icons.Default.Search, contentDescription = null, tint = c.textMuted, modifier = Modifier.size(18.dp))
                            },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { viewModel.clearTransactionSearchQuery() }) {
                                        Icon(Icons.Default.Close, contentDescription = "Clear search", tint = c.textMuted, modifier = Modifier.size(18.dp))
                                    }
                                }
                            },
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = c.textPrimary,
                                unfocusedTextColor = c.textPrimary,
                                focusedBorderColor = c.blueAccent,
                                unfocusedBorderColor = c.border,
                                focusedContainerColor = c.card,
                                unfocusedContainerColor = c.card
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            val isInitialLoading = pagedTxTuples.loadState.refresh is LoadState.Loading && pagedTxTuples.itemCount == 0
            if (isInitialLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = c.greenPrimary)
                }
            } else if (searchQuery.isBlank() && detailTotals.entryCount == 0 && pagedTxTuples.itemCount == 0) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.AutoMirrored.Filled.ReceiptLong,
                            contentDescription = null,
                            tint = c.textMuted,
                            modifier = Modifier.size(48.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(s.noTransactionsYet, color = c.textSecondary)
                        Text(s.noRecentEntriesHint, fontSize = 12.sp, color = c.textMuted)
                    }
                }
            } else if (searchQuery.isNotBlank() && pagedTxTuples.itemCount == 0) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.SearchOff,
                            contentDescription = null,
                            tint = c.textMuted,
                            modifier = Modifier.size(48.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(s.noTransactionsFound, fontWeight = FontWeight.SemiBold, color = c.textPrimary)
                        Text("No entry found for '$searchQuery'", fontSize = 12.sp, color = c.textMuted)
                    }
                }
            } else {
                LazyColumn(
                    state = if (searchQuery.isNotBlank()) searchTxListState else txListState,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .nestedScroll(nestedScrollConnection)
                ) {
                    items(
                        count = pagedTxTuples.itemCount,
                        key = pagedTxTuples.itemKey { it.id },
                        contentType = pagedTxTuples.itemContentType { "tx_row" }
                    ) { index ->
                        val tuple = pagedTxTuples[index]
                        if (tuple != null) {
                            val tx = remember(tuple) { tuple.toTransactionEntity() }
                            TransactionItemCard(
                                transaction = tx,
                                runningTotal = tuple.runningTotal,
                                onEdit = { onEditEntryClick(tx) },
                                onDelete = {
                                    selectedTxForDelete = tx
                                    showDeleteConfirmDialog = true
                                },
                                onImageClick = { clickedPath ->
                                    scope.launch {
                                        val loaded = viewModel.loadCustomerGalleryItems(customer.id)
                                        if (loaded.isNotEmpty()) {
                                            val matchIdx = loaded.indexOfFirst {
                                                it.transaction.id == tx.id && it.imagePath == clickedPath
                                            }
                                            viewerItems = loaded
                                            viewerInitialIndex = if (matchIdx >= 0) matchIdx else 0
                                            viewingImageTarget = tx.id to clickedPath
                                        }
                                    }
                                }
                            )
                        }
                    }

                    if (pagedTxTuples.loadState.append is LoadState.Loading) {
                        item(key = "tx_append_loading", contentType = "loading_spinner") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    strokeWidth = 2.dp,
                                    color = c.greenPrimary
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Full-Screen Paging Image Viewer (opened when tapping any entry photo pill)
    if (viewingImageTarget != null && viewerItems.isNotEmpty()) {
        FullScreenImageViewer(
            items = viewerItems,
            initialIndex = viewerInitialIndex.coerceIn(0, viewerItems.lastIndex),
            onDismiss = {
                viewingImageTarget = null
                viewerItems = emptyList()
            },
            onDeleteImage = { tx, imagePath ->
                viewModel.removeTransactionImage(tx, imagePath)
                viewerItems = viewerItems.filterNot {
                    it.transaction.id == tx.id && it.imagePath == imagePath
                }
                if (viewerItems.isEmpty()) {
                    viewingImageTarget = null
                }
            }
        )
    }

    // Customer Images Gallery Overlay (preserves LazyColumn scroll state beneath)
    if (showGalleryOverlay) {
        Surface(modifier = Modifier.fillMaxSize()) {
            CustomerGalleryScreen(
                customer = customer,
                viewModel = viewModel,
                photoCount = galleryCount,
                onBackClick = { showGalleryOverlay = false },
                onDeleteImage = { tx, imagePath ->
                    viewModel.removeTransactionImage(tx, imagePath)
                }
            )
        }
    }

    if (showDeleteCustomerDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteCustomerDialog = false },
            containerColor = c.card,
            shape = RoundedCornerShape(20.dp),
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 480.dp)
                .padding(horizontal = 16.dp),
            title = { Text("Delete Customer?", fontWeight = FontWeight.Bold, color = c.textPrimary) },
            text = { Text("Are you sure you want to delete ${customer.name}? All transaction history for this customer will be deleted.", color = c.textSecondary) },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteCustomer(customer)
                        showDeleteCustomerDialog = false
                        onBackClick()
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = c.redDebit)
                ) {
                    Text(s.remove, fontWeight = FontWeight.Bold, color = Color.White)
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showDeleteCustomerDialog = false },
                    shape = RoundedCornerShape(10.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, c.borderStrong)
                ) {
                    Text(s.cancel, color = c.textSecondary, fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }

    if (showDeleteConfirmDialog && selectedTxForDelete != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmDialog = false },
            containerColor = c.card,
            shape = RoundedCornerShape(20.dp),
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 480.dp)
                .padding(horizontal = 16.dp),
            title = { Text("Delete Entry?", fontWeight = FontWeight.Bold, color = c.textPrimary) },
            text = { Text("Are you sure you want to delete this transaction entry of ₹${selectedTxForDelete?.amount}?", color = c.textSecondary) },
            confirmButton = {
                Button(
                    onClick = {
                        selectedTxForDelete?.let { viewModel.deleteTransaction(it) }
                        showDeleteConfirmDialog = false
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = c.redDebit)
                ) {
                    Text(s.remove, fontWeight = FontWeight.Bold, color = Color.White)
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showDeleteConfirmDialog = false },
                    shape = RoundedCornerShape(10.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, c.borderStrong)
                ) {
                    Text(s.cancel, color = c.textSecondary, fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }

    if (showPdfExportSheet) {
        CustomerPdfExportSheet(
            customer = customer,
            viewModel = viewModel,
            totalEntryCount = detailTotals.entryCount,
            onDismiss = { showPdfExportSheet = false }
        )
    }
}

@Composable
fun TransactionItemCard(
    transaction: TransactionEntity,
    runningTotal: Double? = null,
    sdf: SimpleDateFormat? = null,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onImageClick: (String) -> Unit
) {
    val c = LedgerTheme.colors
    val s = LocalAppStrings.current
    val isPaid = transaction.transactionType == "I_PAID"
    val formattedDate = remember(transaction.dateTimestamp, sdf) {
        sdf?.format(Date(transaction.dateTimestamp)) ?: LedgerDateFormatter.formatDateTimeWithYear(transaction.dateTimestamp)
    }
    val formattedTxAmount = remember(transaction.amount) {
        String.format(Locale.US, "₹%,.2f", transaction.amount)
    }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = c.card),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onEdit() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(if (isPaid) c.redTint else c.greenTint),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isPaid) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                    contentDescription = null,
                    tint = if (isPaid) c.redDebit else c.greenPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }

            Spacer(modifier = Modifier.width(10.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isPaid) s.gaveCredit else s.gotPayment,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isPaid) c.redDebit else c.greenPrimary
                    )

                    Text(
                        text = formattedTxAmount,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = if (isPaid) c.redDebit else c.greenPrimary
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))

                if (transaction.comment.isNotEmpty()) {
                    Text(
                        text = transaction.comment,
                        fontSize = 12.sp,
                        color = c.textPrimary,
                        fontWeight = FontWeight.Medium
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "$formattedDate • ${transaction.paymentMode}",
                        fontSize = 10.sp,
                        color = c.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 6.dp)
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        IconButton(
                            onClick = onEdit,
                            modifier = Modifier
                                .size(36.dp)
                                .minimumInteractiveComponentSize()
                        ) {
                            Icon(
                                Icons.Default.Edit,
                                contentDescription = "Edit Entry",
                                tint = c.blueAccent,
                                modifier = Modifier.size(16.dp)
                            )
                        }

                        IconButton(
                            onClick = onDelete,
                            modifier = Modifier
                                .size(36.dp)
                                .minimumInteractiveComponentSize()
                        ) {
                            Icon(
                                Icons.Default.DeleteOutline,
                                contentDescription = "Delete Entry",
                                tint = c.redDebit,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                // Dedicated Row for attached photo pills (handles >2 images cleanly without distorting layout)
                if (!transaction.attachmentPath.isNullOrBlank()) {
                    val images = remember(transaction.attachmentPath) {
                        transaction.attachmentPath.split("|").filter { it.isNotBlank() }
                    }
                    if (images.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            itemsIndexed(
                                items = images,
                                key = { idx, _ -> "${transaction.id}_$idx" },
                                contentType = { _, _ -> "photo_pill" }
                            ) { idx, imgUri ->
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = c.greenTint,
                                    border = androidx.compose.foundation.BorderStroke(1.dp, c.greenPrimary.copy(alpha = 0.3f)),
                                    modifier = Modifier.clickable { onImageClick(imgUri) }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Default.Image,
                                            contentDescription = "View Attachment",
                                            tint = c.greenPrimary,
                                            modifier = Modifier.size(12.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "Photo ${idx + 1}",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = c.greenPrimary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Small, muted running total at bottom-right of each entry card
                if (runningTotal != null) {
                    Spacer(modifier = Modifier.height(3.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val formattedAmount = if (Math.abs(runningTotal) % 1.0 == 0.0) {
                            String.format(Locale.US, "₹%,.0f", Math.abs(runningTotal))
                        } else {
                            String.format(Locale.US, "₹%,.2f", Math.abs(runningTotal))
                        }
                        val totalDisplay = when {
                            runningTotal > 0.009 -> "Total: $formattedAmount"
                            runningTotal < -0.009 -> "Total: -$formattedAmount"
                            else -> "Total: ₹0"
                        }

                        Text(
                            text = totalDisplay,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = c.textSecondary
                        )
                    }
                }
            }
        }
    }
}

typealias PdfDateFilterMode = com.example.utils.PdfDateFilterMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomerPdfExportSheet(
    customer: CustomerEntity,
    viewModel: DailyExpenseViewModel,
    totalEntryCount: Int,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val calNow = remember { Calendar.getInstance() }

    var filterMode by remember { mutableStateOf(PdfDateFilterMode.ALL) }
    var selectedMonth by remember { mutableStateOf(calNow.get(Calendar.MONTH)) }
    var selectedMonthYear by remember { mutableStateOf(calNow.get(Calendar.YEAR)) }
    var selectedYearOnly by remember { mutableStateOf(calNow.get(Calendar.YEAR)) }

    var startDateMillis by remember {
        mutableStateOf(
            Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        )
    }

    var endDateMillis by remember {
        mutableStateOf(
            Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 23)
                set(Calendar.MINUTE, 59)
                set(Calendar.SECOND, 59)
                set(Calendar.MILLISECOND, 999)
            }.timeInMillis
        )
    }

    var selectedPreset by remember { mutableStateOf("Today") }

    val monthNames = remember {
        listOf(
            "January", "February", "March", "April", "May", "June",
            "July", "August", "September", "October", "November", "December"
        )
    }
    val shortMonthNames = remember {
        listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    }
    var availableYears by remember {
        val currentYr = calNow.get(Calendar.YEAR)
        val minYr = minOf(2022, currentYr - 2)
        val maxYr = maxOf(2030, currentYr + 2)
        mutableStateOf((minYr..maxYr).toList())
    }
    LaunchedEffect(customer.id) {
        val txYears = viewModel.getCustomerTransactionYears(customer.id)
        val currentYr = calNow.get(Calendar.YEAR)
        val minYr = minOf(2022, txYears.minOrNull() ?: currentYr, currentYr - 2)
        val maxYr = maxOf(2030, txYears.maxOrNull() ?: currentYr, currentYr + 2)
        availableYears = (minYr..maxYr).toList()
    }

    // Start Date Picker Dialog
    val startDatePickerDialog = remember(startDateMillis) {
        val cal = Calendar.getInstance().apply { timeInMillis = startDateMillis }
        DatePickerDialog(
            context,
            { _, year, month, dayOfMonth ->
                val newCal = Calendar.getInstance().apply {
                    set(Calendar.YEAR, year)
                    set(Calendar.MONTH, month)
                    set(Calendar.DAY_OF_MONTH, dayOfMonth)
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                startDateMillis = newCal.timeInMillis
                if (endDateMillis < startDateMillis) {
                    endDateMillis = Calendar.getInstance().apply {
                        timeInMillis = startDateMillis
                        set(Calendar.HOUR_OF_DAY, 23)
                        set(Calendar.MINUTE, 59)
                        set(Calendar.SECOND, 59)
                        set(Calendar.MILLISECOND, 999)
                    }.timeInMillis
                }
                selectedPreset = "Custom"
            },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH)
        )
    }

    // End Date Picker Dialog
    val endDatePickerDialog = remember(endDateMillis) {
        val cal = Calendar.getInstance().apply { timeInMillis = endDateMillis }
        DatePickerDialog(
            context,
            { _, year, month, dayOfMonth ->
                val newCal = Calendar.getInstance().apply {
                    set(Calendar.YEAR, year)
                    set(Calendar.MONTH, month)
                    set(Calendar.DAY_OF_MONTH, dayOfMonth)
                    set(Calendar.HOUR_OF_DAY, 23)
                    set(Calendar.MINUTE, 59)
                    set(Calendar.SECOND, 59)
                    set(Calendar.MILLISECOND, 999)
                }
                endDateMillis = newCal.timeInMillis
                if (startDateMillis > endDateMillis) {
                    startDateMillis = Calendar.getInstance().apply {
                        timeInMillis = endDateMillis
                        set(Calendar.HOUR_OF_DAY, 0)
                        set(Calendar.MINUTE, 0)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
                }
                selectedPreset = "Custom"
            },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH)
        )
    }

    var periodLabel by remember { mutableStateOf("All Available Dates") }
    var periodTotals by remember { mutableStateOf(CustomerDetailTotalsTuple(0.0, 0.0, totalEntryCount)) }
    var isExporting by remember { mutableStateOf(false) }

    LaunchedEffect(
        customer.id,
        totalEntryCount,
        filterMode,
        selectedMonth,
        selectedMonthYear,
        selectedYearOnly,
        startDateMillis,
        endDateMillis
    ) {
        val preview = viewModel.computeCustomerPdfPeriodPreview(
            customerId = customer.id,
            filterMode = filterMode,
            selectedMonth = selectedMonth,
            selectedMonthYear = selectedMonthYear,
            selectedYearOnly = selectedYearOnly,
            startDateMillis = startDateMillis,
            endDateMillis = endDateMillis
        )
        periodLabel = preview.first
        periodTotals = preview.second
    }

    val filteredEntryCount = periodTotals.entryCount
    val filteredReceived = periodTotals.totalReceived
    val filteredPaid = periodTotals.totalPaid
    val filteredBalance = filteredPaid - filteredReceived
    val isDeductionCustomer = customer.name.contains("Deduction", ignoreCase = true)

    fun exportPdf() {
        if (isExporting) return
        if (filteredEntryCount == 0) {
            Toast.makeText(context, "No data available for the selected period", Toast.LENGTH_SHORT).show()
            return
        }
        isExporting = true
        scope.launch {
            try {
                val pdfFile = viewModel.exportCustomerPdf(
                    context = context,
                    customer = customer,
                    filterMode = filterMode,
                    selectedMonth = selectedMonth,
                    selectedMonthYear = selectedMonthYear,
                    selectedYearOnly = selectedYearOnly,
                    startDateMillis = startDateMillis,
                    endDateMillis = endDateMillis
                )
                isExporting = false
                if (pdfFile == null) {
                    Toast.makeText(context, "No data available for the selected period", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val pdfUri = androidx.core.content.FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    pdfFile
                )
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/pdf"
                    putExtra(Intent.EXTRA_STREAM, pdfUri)
                    putExtra(Intent.EXTRA_SUBJECT, "Customer Ledger Report ($periodLabel) - ${customer.name}")
                    putExtra(Intent.EXTRA_TEXT, "Daily Expense & Ledger – Customer Report for ${customer.name} ($periodLabel)")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(shareIntent, "Export PDF Report"))
                onDismiss()
            } catch (e: Exception) {
                isExporting = false
                Toast.makeText(context, "Error generating PDF: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val c = LedgerTheme.colors
    val s = LocalAppStrings.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.card,
        scrimColor = Color.Black.copy(alpha = 0.5f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .align(Alignment.CenterHorizontally)
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            // Header Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Export Customer PDF Report",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = c.textPrimary
                    )
                    Text(
                        text = "Choose date, month, year, or export all transactions.",
                        fontSize = 12.sp,
                        color = c.textMuted
                    )
                }

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = s.close,
                        tint = c.textMuted,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Filter Mode Selector Chips
            Text(
                text = "FILTER BY",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = c.textMuted,
                letterSpacing = 0.5.sp
            )

            Spacer(modifier = Modifier.height(6.dp))

            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(
                    items = PdfDateFilterMode.values().toList(),
                    key = { it.name },
                    contentType = { "pdf_filter_chip" }
                ) { mode ->
                    val isSelected = filterMode == mode
                    FilterChip(
                        selected = isSelected,
                        onClick = { filterMode = mode },
                        label = {
                            Text(
                                text = mode.label,
                                fontSize = 12.sp,
                                maxLines = 1,
                                softWrap = false,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = when (mode) {
                                    PdfDateFilterMode.ALL -> Icons.Default.AllInclusive
                                    PdfDateFilterMode.SPECIFIC_MONTH -> Icons.Default.CalendarMonth
                                    PdfDateFilterMode.DATE_RANGE -> Icons.Default.DateRange
                                    PdfDateFilterMode.SPECIFIC_YEAR -> Icons.Default.CalendarToday
                                },
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = c.blueAccent,
                            selectedLabelColor = Color.White,
                            selectedLeadingIconColor = Color.White,
                            containerColor = c.surfaceSubtle,
                            labelColor = c.textSecondary,
                            iconColor = c.textMuted
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = isSelected,
                            borderColor = c.border,
                            selectedBorderColor = c.blueAccent
                        ),
                        shape = RoundedCornerShape(8.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Dynamic Control Section based on Selected Filter Mode
            when (filterMode) {
                PdfDateFilterMode.ALL -> {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = c.surfaceSubtle,
                        border = androidx.compose.foundation.BorderStroke(1.dp, c.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Info,
                                contentDescription = null,
                                tint = c.blueAccent,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Exporting all $totalEntryCount available transactions recorded for ${customer.name}.",
                                fontSize = 12.sp,
                                color = c.textSecondary
                            )
                        }
                    }
                }

                PdfDateFilterMode.SPECIFIC_MONTH -> {
                    Card(
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = c.surfaceSubtle),
                        border = androidx.compose.foundation.BorderStroke(1.dp, c.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            // Month & Year Header with Navigation Arrows
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = {
                                        if (selectedMonth == 0) {
                                            selectedMonth = 11
                                            selectedMonthYear--
                                        } else {
                                            selectedMonth--
                                        }
                                    },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(Icons.Default.ChevronLeft, contentDescription = "Previous Month", tint = c.textSecondary)
                                }

                                Text(
                                    text = "${monthNames[selectedMonth]} $selectedMonthYear",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = c.textPrimary
                                )

                                IconButton(
                                    onClick = {
                                        if (selectedMonth == 11) {
                                            selectedMonth = 0
                                            selectedMonthYear++
                                        } else {
                                            selectedMonth++
                                        }
                                    },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(Icons.Default.ChevronRight, contentDescription = "Next Month", tint = c.textSecondary)
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            // Month Grid (12 chips)
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                for (row in 0 until 3) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        for (col in 0 until 4) {
                                            val mIdx = row * 4 + col
                                            val isMonthSelected = selectedMonth == mIdx
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = if (isMonthSelected) c.blueAccent else c.card,
                                                border = androidx.compose.foundation.BorderStroke(
                                                    1.dp,
                                                    if (isMonthSelected) c.blueAccent else c.border
                                                ),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clickable { selectedMonth = mIdx }
                                            ) {
                                                Text(
                                                    text = shortMonthNames[mIdx],
                                                    fontSize = 11.sp,
                                                    fontWeight = if (isMonthSelected) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (isMonthSelected) Color.White else c.textSecondary,
                                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                                    modifier = Modifier.padding(vertical = 6.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            // Year Row
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                items(
                                    items = availableYears,
                                    key = { it },
                                    contentType = { "year_chip" }
                                ) { yr ->
                                    val isYrSelected = selectedMonthYear == yr
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = if (isYrSelected) c.blueAccent else c.card,
                                        border = androidx.compose.foundation.BorderStroke(
                                            1.dp,
                                            if (isYrSelected) c.blueAccent else c.border
                                        ),
                                        modifier = Modifier.clickable { selectedMonthYear = yr }
                                    ) {
                                        Text(
                                            text = yr.toString(),
                                            fontSize = 11.sp,
                                            fontWeight = if (isYrSelected) FontWeight.Bold else FontWeight.Normal,
                                            color = if (isYrSelected) Color.White else c.textSecondary,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                PdfDateFilterMode.SPECIFIC_YEAR -> {
                    Card(
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = c.surfaceSubtle),
                        border = androidx.compose.foundation.BorderStroke(1.dp, c.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = { selectedYearOnly-- },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(Icons.Default.ChevronLeft, contentDescription = "Previous Year", tint = c.textSecondary)
                                }

                                Text(
                                    text = "Year $selectedYearOnly",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = c.textPrimary
                                )

                                IconButton(
                                    onClick = { selectedYearOnly++ },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(Icons.Default.ChevronRight, contentDescription = "Next Year", tint = c.textSecondary)
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            // Year Selection Row
                            LazyRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                items(
                                    items = availableYears,
                                    key = { it },
                                    contentType = { "year_only_chip" }
                                ) { yr ->
                                    val isYrSelected = selectedYearOnly == yr
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (isYrSelected) c.blueAccent else c.card,
                                        border = androidx.compose.foundation.BorderStroke(
                                            1.dp,
                                            if (isYrSelected) c.blueAccent else c.border
                                        ),
                                        modifier = Modifier.clickable { selectedYearOnly = yr }
                                    ) {
                                        Text(
                                            text = yr.toString(),
                                            fontSize = 12.sp,
                                            fontWeight = if (isYrSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isYrSelected) Color.White else c.textSecondary,
                                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                PdfDateFilterMode.DATE_RANGE -> {
                    Card(
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = c.surfaceSubtle),
                        border = androidx.compose.foundation.BorderStroke(1.dp, c.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            // Quick Preset Chips
                            Text(
                                text = "QUICK PRESETS",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = c.textMuted,
                                letterSpacing = 0.5.sp
                            )

                            Spacer(modifier = Modifier.height(6.dp))

                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                val presets = listOf("Today", "Yesterday", "Last 7 Days", "Last 30 Days", "This Month")
                                items(
                                    items = presets,
                                    key = { it },
                                    contentType = { "preset_chip" }
                                ) { preset ->
                                    val isSelected = selectedPreset == preset
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = if (isSelected) c.blueAccent else c.card,
                                        border = androidx.compose.foundation.BorderStroke(
                                            1.dp,
                                            if (isSelected) c.blueAccent else c.border
                                        ),
                                        modifier = Modifier.clickable {
                                            selectedPreset = preset
                                            when (preset) {
                                                "Today" -> {
                                                    val start = Calendar.getInstance().apply {
                                                        set(Calendar.HOUR_OF_DAY, 0)
                                                        set(Calendar.MINUTE, 0)
                                                        set(Calendar.SECOND, 0)
                                                        set(Calendar.MILLISECOND, 0)
                                                    }
                                                    val end = Calendar.getInstance().apply {
                                                        set(Calendar.HOUR_OF_DAY, 23)
                                                        set(Calendar.MINUTE, 59)
                                                        set(Calendar.SECOND, 59)
                                                        set(Calendar.MILLISECOND, 999)
                                                    }
                                                    startDateMillis = start.timeInMillis
                                                    endDateMillis = end.timeInMillis
                                                }
                                                "Yesterday" -> {
                                                    val start = Calendar.getInstance().apply {
                                                        add(Calendar.DAY_OF_YEAR, -1)
                                                        set(Calendar.HOUR_OF_DAY, 0)
                                                        set(Calendar.MINUTE, 0)
                                                        set(Calendar.SECOND, 0)
                                                        set(Calendar.MILLISECOND, 0)
                                                    }
                                                    val end = Calendar.getInstance().apply {
                                                        add(Calendar.DAY_OF_YEAR, -1)
                                                        set(Calendar.HOUR_OF_DAY, 23)
                                                        set(Calendar.MINUTE, 59)
                                                        set(Calendar.SECOND, 59)
                                                        set(Calendar.MILLISECOND, 999)
                                                    }
                                                    startDateMillis = start.timeInMillis
                                                    endDateMillis = end.timeInMillis
                                                }
                                                "Last 7 Days" -> {
                                                    val start = Calendar.getInstance().apply {
                                                        add(Calendar.DAY_OF_YEAR, -6)
                                                        set(Calendar.HOUR_OF_DAY, 0)
                                                        set(Calendar.MINUTE, 0)
                                                        set(Calendar.SECOND, 0)
                                                        set(Calendar.MILLISECOND, 0)
                                                    }
                                                    val end = Calendar.getInstance().apply {
                                                        set(Calendar.HOUR_OF_DAY, 23)
                                                        set(Calendar.MINUTE, 59)
                                                        set(Calendar.SECOND, 59)
                                                        set(Calendar.MILLISECOND, 999)
                                                    }
                                                    startDateMillis = start.timeInMillis
                                                    endDateMillis = end.timeInMillis
                                                }
                                                "Last 30 Days" -> {
                                                    val start = Calendar.getInstance().apply {
                                                        add(Calendar.DAY_OF_YEAR, -29)
                                                        set(Calendar.HOUR_OF_DAY, 0)
                                                        set(Calendar.MINUTE, 0)
                                                        set(Calendar.SECOND, 0)
                                                        set(Calendar.MILLISECOND, 0)
                                                    }
                                                    val end = Calendar.getInstance().apply {
                                                        set(Calendar.HOUR_OF_DAY, 23)
                                                        set(Calendar.MINUTE, 59)
                                                        set(Calendar.SECOND, 59)
                                                        set(Calendar.MILLISECOND, 999)
                                                    }
                                                    startDateMillis = start.timeInMillis
                                                    endDateMillis = end.timeInMillis
                                                }
                                                "This Month" -> {
                                                    val start = Calendar.getInstance().apply {
                                                        set(Calendar.DAY_OF_MONTH, 1)
                                                        set(Calendar.HOUR_OF_DAY, 0)
                                                        set(Calendar.MINUTE, 0)
                                                        set(Calendar.SECOND, 0)
                                                        set(Calendar.MILLISECOND, 0)
                                                    }
                                                    val end = Calendar.getInstance().apply {
                                                        set(Calendar.HOUR_OF_DAY, 23)
                                                        set(Calendar.MINUTE, 59)
                                                        set(Calendar.SECOND, 59)
                                                        set(Calendar.MILLISECOND, 999)
                                                    }
                                                    startDateMillis = start.timeInMillis
                                                    endDateMillis = end.timeInMillis
                                                }
                                            }
                                        }
                                    ) {
                                        Text(
                                            text = preset,
                                            fontSize = 11.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isSelected) Color.White else c.textSecondary,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            // Start & End Date Pickers
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                // From Date
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = c.card,
                                    border = androidx.compose.foundation.BorderStroke(1.dp, c.borderStrong),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { startDatePickerDialog.show() }
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Text("From Date", fontSize = 10.sp, color = c.textMuted, fontWeight = FontWeight.SemiBold)
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Default.CalendarToday, contentDescription = null, modifier = Modifier.size(13.dp), tint = c.blueAccent)
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(
                                                text = LedgerDateFormatter.formatDateWithYear(startDateMillis),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = c.textPrimary
                                            )
                                        }
                                    }
                                }

                                // To Date
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = c.card,
                                    border = androidx.compose.foundation.BorderStroke(1.dp, c.borderStrong),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { endDatePickerDialog.show() }
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Text("To Date", fontSize = 10.sp, color = c.textMuted, fontWeight = FontWeight.SemiBold)
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Default.CalendarToday, contentDescription = null, modifier = Modifier.size(13.dp), tint = c.blueAccent)
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(
                                                text = LedgerDateFormatter.formatDateWithYear(endDateMillis),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = c.textPrimary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Filter Summary Snapshot Card
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (filteredEntryCount == 0) c.amberTint else c.surfaceSubtle
                ),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    if (filteredEntryCount == 0) c.amberBorder else c.border
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Report Period: $periodLabel",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = c.textPrimary
                        )

                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (filteredEntryCount == 0) c.amberTint else c.cardElevated
                        ) {
                            Text(
                                text = "$filteredEntryCount entries",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (filteredEntryCount == 0) c.amberAccent else c.textSecondary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }

                    if (filteredEntryCount == 0) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Info,
                                contentDescription = null,
                                tint = c.amberAccent,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "No data available for the selected period",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = c.amberAccent
                            )
                        }
                        Text(
                            text = "No records exist for $periodLabel. Please choose another date, month, or year to export.",
                            fontSize = 11.sp,
                            color = c.textSecondary,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    } else {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text("Total Received", fontSize = 10.sp, color = c.textMuted)
                                Text(
                                    String.format(Locale.US, "₹ %,.2f", filteredReceived),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = c.greenPrimary
                                )
                            }

                            Column {
                                Text("Total Paid", fontSize = 10.sp, color = c.textMuted)
                                Text(
                                    String.format(Locale.US, "₹ %,.2f", filteredPaid),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = c.redDebit
                                )
                            }

                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    if (isDeductionCustomer) "Total Expense" else "Net Balance",
                                    fontSize = 10.sp,
                                    color = c.textMuted
                                )
                                Text(
                                    String.format(Locale.US, "₹ %,.2f", Math.abs(filteredBalance)),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isDeductionCustomer) c.redDebit else if (filteredBalance >= 0) c.greenPrimary else c.redDebit
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(10.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, c.borderStrong),
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                ) {
                    Text(s.cancel, color = c.textSecondary, fontWeight = FontWeight.SemiBold)
                }

                Button(
                    onClick = { exportPdf() },
                    enabled = !isExporting,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = c.greenPrimary),
                    modifier = Modifier
                        .weight(2f)
                        .height(46.dp)
                ) {
                    if (isExporting) {
                        CircularProgressIndicator(
                            color = Color.White,
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.FileDownload,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = Color.White
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isExporting) "Generating PDF..." else if (filteredEntryCount == 0) "Export PDF (0 entries)" else "${s.exportPdf} ($filteredEntryCount)",
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }
        }
    }
}

