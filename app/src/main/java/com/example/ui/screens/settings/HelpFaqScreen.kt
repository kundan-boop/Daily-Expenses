package com.example.ui.screens.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.BuildConfig
import com.example.R
import com.example.ui.theme.LedgerTheme

private data class ResolvedFaqEntry(
    val id: String,
    val question: String,
    val answer: String
)

private data class ResolvedFaqCategory(
    val id: String,
    val title: String,
    val items: List<ResolvedFaqEntry>
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HelpFaqScreen(
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val c = LedgerTheme.colors
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val view = LocalView.current
    val isImeVisible = WindowInsets.isImeVisible

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showInstallDiagnostics by rememberSaveable { mutableStateOf(false) }
    val expandedCategories = remember { mutableStateMapOf<String, Boolean>() }
    val expandedQuestions = remember { mutableStateMapOf<String, Boolean>() }

    // Keyboard-first Back rule: hide IME & clear focus first -> clear search -> navigate back
    BackHandler(enabled = true) {
        val liveIme = isImeVisible ||
            (ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true)
        when {
            liveIme -> {
                keyboardController?.hide()
                focusManager.clearFocus()
            }
            searchQuery.isNotEmpty() -> {
                searchQuery = ""
            }
            else -> {
                onBack()
            }
        }
    }

    val resolvedCategories = AppCatalogAndFaqData.faqCategories.map { cat ->
        ResolvedFaqCategory(
            id = cat.id,
            title = stringResource(cat.titleRes),
            items = cat.items.map { item ->
                ResolvedFaqEntry(
                    id = item.id,
                    question = stringResource(item.questionRes),
                    answer = stringResource(item.answerRes)
                )
            }
        )
    }

    val trimmedQuery = searchQuery.trim()
    val listState = rememberLazyListState()
    LaunchedEffect(trimmedQuery) {
        listState.scrollToItem(0)
    }
    val filteredCategories = remember(resolvedCategories, trimmedQuery) {
        if (trimmedQuery.isEmpty()) {
            resolvedCategories
        } else {
            val q = trimmedQuery.lowercase()
            resolvedCategories.mapNotNull { cat ->
                val itemMatches = cat.items.filter {
                    it.question.lowercase().contains(q) || it.answer.lowercase().contains(q)
                }
                val matchingItems = when {
                    itemMatches.isNotEmpty() -> itemMatches
                    cat.title.lowercase().contains(q) -> cat.items
                    else -> emptyList()
                }
                if (matchingItems.isEmpty()) null else cat.copy(items = matchingItems)
            }
        }
    }

    val appName = stringResource(R.string.app_name)
    val copiedToast = stringResource(R.string.help_faq_copied_toast)

    SettingsSubScreenScaffold(
        title = stringResource(R.string.settings_help_faq_title),
        subtitle = stringResource(R.string.settings_help_faq_subtitle),
        onBack = onBack,
        useInternalScroll = false
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .testTag("help_faq_screen")
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = {
                    Text(
                        text = stringResource(R.string.help_faq_search_placeholder),
                        color = c.textMuted,
                        fontSize = 14.sp,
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
                    if (searchQuery.isNotEmpty()) {
                        IconButton(
                            onClick = { searchQuery = "" },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Clear,
                                contentDescription = "Clear search",
                                tint = c.textSecondary
                            )
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = c.greenPrimary,
                    unfocusedBorderColor = c.border,
                    focusedContainerColor = c.card,
                    unfocusedContainerColor = c.card
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .testTag("help_search_input")
            )

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("help_faq_list"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (filteredCategories.isEmpty()) {
                    item(key = "help_no_results") {
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = c.card),
                            border = BorderStroke(1.dp, c.border),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("help_no_results")
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SearchOff,
                                    contentDescription = null,
                                    tint = c.textMuted,
                                    modifier = Modifier.size(34.dp)
                                )
                                Text(
                                    text = stringResource(R.string.help_faq_no_results),
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = c.textPrimary
                                )
                                Text(
                                    text = stringResource(R.string.help_faq_no_results_hint),
                                    fontSize = 12.5.sp,
                                    color = c.textMuted
                                )
                            }
                        }
                    }
                } else {
                    items(
                        items = filteredCategories,
                        key = { it.id }
                    ) { category ->
                        val catExpanded = if (trimmedQuery.isNotEmpty()) {
                            true
                        } else {
                            expandedCategories[category.id] == true
                        }
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = c.card),
                            border = BorderStroke(1.dp, c.border),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("faq_category_${category.id}")
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 52.dp)
                                        .clickable {
                                            expandedCategories[category.id] = !catExpanded
                                        }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = category.title,
                                            fontSize = 14.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = c.textPrimary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = c.surfaceSubtle
                                    ) {
                                        Text(
                                            text = "${category.items.size}",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = c.textSecondary,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Icon(
                                        imageVector = if (catExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                        contentDescription = stringResource(
                                            if (catExpanded) R.string.help_faq_collapse_category else R.string.help_faq_expand_category
                                        ),
                                        tint = c.textMuted
                                    )
                                }

                                AnimatedVisibility(visible = catExpanded) {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        category.items.forEachIndexed { idx, entry ->
                                            val qExpanded = if (trimmedQuery.isNotEmpty()) {
                                                true
                                            } else {
                                                expandedQuestions[entry.id] == true
                                            }
                                            HorizontalDivider(color = c.divider)
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .semantics(mergeDescendants = true) {}
                                                    .clickable {
                                                        expandedQuestions[entry.id] = !qExpanded
                                                    }
                                                    .padding(horizontal = 14.dp, vertical = 12.dp)
                                                    .testTag("faq_item_${entry.id}")
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = entry.question,
                                                        fontSize = 13.5.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = if (qExpanded) c.greenPrimary else c.textPrimary,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    Spacer(modifier = Modifier.width(8.dp))
                                                    Icon(
                                                        imageVector = if (qExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                                        contentDescription = null,
                                                        tint = c.textMuted,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }

                                                AnimatedVisibility(visible = qExpanded) {
                                                    Text(
                                                        text = entry.answer,
                                                        fontSize = 12.5.sp,
                                                        lineHeight = 18.sp,
                                                        color = c.textSecondary,
                                                        modifier = Modifier.padding(top = 8.dp)
                                                    )
                                                }
                                            }
                                            if (idx == category.items.lastIndex) {
                                                Spacer(modifier = Modifier.height(2.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "help_still_need_help") {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = c.cardElevated),
                        border = BorderStroke(1.dp, c.border),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                            .testTag("help_still_need_card")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SupportAgent,
                                    contentDescription = null,
                                    tint = c.greenPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = stringResource(R.string.help_faq_still_need_title),
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = c.textPrimary
                                )
                            }
                            Text(
                                text = stringResource(R.string.help_faq_still_need_desc),
                                fontSize = 12.sp,
                                color = c.textMuted
                            )
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = c.card,
                                border = BorderStroke(1.dp, c.border),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Text(
                                        text = "App: $appName",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = c.textPrimary
                                    )
                                    Text(
                                        text = "Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                                        fontSize = 12.sp,
                                        color = c.textSecondary
                                    )
                                    Text(
                                        text = "Package: ${BuildConfig.APPLICATION_ID}",
                                        fontSize = 12.sp,
                                        color = c.textSecondary
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    val info = "$appName\nVersion: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\nPackage: ${BuildConfig.APPLICATION_ID}"
                                    cm?.setPrimaryClip(ClipData.newPlainText("App Support Info", info))
                                    Toast.makeText(context, copiedToast, Toast.LENGTH_SHORT).show()
                                },
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, c.greenPrimary),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("help_copy_info_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = null,
                                    tint = c.greenPrimary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.help_faq_copy_info),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = c.greenPrimary
                                )
                            }
                            OutlinedButton(
                                onClick = { showInstallDiagnostics = true },
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, c.border),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("help_install_diagnostics_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.BugReport,
                                    contentDescription = null,
                                    tint = c.textPrimary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.install_diag_open_button),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = c.textPrimary
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showInstallDiagnostics) {
        InstallDiagnosticsDialog(onDismiss = { showInstallDiagnostics = false })
    }
}
