package com.example.ui.screens.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.security.SecurityVault
import com.example.ui.AuthViewModel
import com.example.ui.DailyExpenseViewModel
import com.example.ui.DashboardSummary
import com.example.ui.screens.Screen
import com.example.ui.theme.LedgerTheme
import com.example.utils.AppPreferencesManager
import com.example.utils.DriveBackupStatus

private data class ResolvedFeatureCard(
    val item: AppFeatureItem,
    val title: String,
    val description: String,
    val location: String,
    val badge: FeatureLiveStatusBadge?
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppFeaturesScreen(
    authViewModel: AuthViewModel,
    dailyExpenseViewModel: DailyExpenseViewModel?,
    onBack: () -> Unit,
    onOpenSettingsRoute: (SettingsRoute) -> Unit,
    onOpenTopLevelScreen: (Screen) -> Unit
) {
    val c = LedgerTheme.colors
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val view = LocalView.current
    val isImeVisible = WindowInsets.isImeVisible

    var searchQuery by rememberSaveable { mutableStateOf("") }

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

    val userProfile by authViewModel.userProfile.collectAsStateWithLifecycle()
    val encryptionOn by SecurityVault.protectionConfiguredFlow.collectAsStateWithLifecycle()
    val googleAccount by SecurityVault.googleAccountFlow.collectAsStateWithLifecycle()
    val themeMode by AppPreferencesManager.themeModeFlow.collectAsStateWithLifecycle()
    val language by AppPreferencesManager.languageFlow.collectAsStateWithLifecycle()
    val notificationsEnabled by AppPreferencesManager.notificationsEnabledFlow.collectAsStateWithLifecycle()
    val driveStatus by (dailyExpenseViewModel?.backupStatus?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(DriveBackupStatus()) })
    val driveFolderName by (dailyExpenseViewModel?.driveFolderName?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(null) })
    val dashboardSummary by (dailyExpenseViewModel?.dashboardSummary?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(DashboardSummary()) })

    val liveSnapshot = FeatureLiveStatusSnapshot(
        appLockProtected = userProfile.isPinEnabled || userProfile.isBiometricLockEnabled,
        encryptionConfigured = encryptionOn,
        googleDriveConnected = driveFolderName != null || (googleAccount.signedIn && googleAccount.driveAuthorized),
        driveBackupState = driveStatus.state,
        notificationsEnabled = notificationsEnabled,
        themeMode = themeMode,
        language = language,
        customersCount = dashboardSummary.totalCustomersCount
    )

    val resolvedGroups = FeatureGroup.entries.map { group ->
        val groupTitle = stringResource(group.titleRes)
        val groupFeatures = AppCatalogAndFaqData.features
            .filter { it.group == group }
            .map { feat ->
                ResolvedFeatureCard(
                    item = feat,
                    title = stringResource(feat.titleRes),
                    description = stringResource(feat.descriptionRes),
                    location = stringResource(feat.locationRes),
                    badge = feat.statusBadge(liveSnapshot)
                )
            }
        group to (groupTitle to groupFeatures)
    }

    val trimmedQuery = searchQuery.trim().lowercase()
    val listState = rememberLazyListState()
    LaunchedEffect(trimmedQuery) {
        listState.scrollToItem(0)
    }
    val filteredGroups = remember(resolvedGroups, trimmedQuery) {
        if (trimmedQuery.isEmpty()) {
            resolvedGroups
        } else {
            resolvedGroups.mapNotNull { (group, pair) ->
                val (groupTitle, cards) = pair
                val matched = if (groupTitle.lowercase().contains(trimmedQuery)) {
                    cards
                } else {
                    cards.filter { card ->
                        card.title.lowercase().contains(trimmedQuery) ||
                            card.description.lowercase().contains(trimmedQuery) ||
                            card.location.lowercase().contains(trimmedQuery)
                    }
                }
                if (matched.isEmpty()) null else group to (groupTitle to matched)
            }
        }
    }

    SettingsSubScreenScaffold(
        title = stringResource(R.string.settings_app_features_title),
        subtitle = stringResource(R.string.settings_app_features_subtitle),
        onBack = onBack,
        useInternalScroll = false
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .testTag("app_features_screen")
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = {
                    Text(
                        text = stringResource(R.string.features_search_placeholder),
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
                    .testTag("features_search_input")
            )

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("features_list"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (filteredGroups.isEmpty()) {
                    item(key = "features_no_results") {
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = c.card),
                            border = BorderStroke(1.dp, c.border),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("features_no_results")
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
                                    text = stringResource(R.string.features_no_results),
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = c.textPrimary
                                )
                                Text(
                                    text = stringResource(R.string.features_no_results_hint),
                                    fontSize = 12.5.sp,
                                    color = c.textMuted
                                )
                            }
                        }
                    }
                } else {
                    filteredGroups.forEach { (group, pair) ->
                        val (groupTitle, cards) = pair
                        item(key = "group_${group.name}") {
                            Text(
                                text = groupTitle.uppercase(),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = c.textMuted,
                                letterSpacing = 0.8.sp,
                                modifier = Modifier.padding(top = 6.dp, start = 4.dp, end = 4.dp)
                            )
                        }
                        items(
                            items = cards,
                            key = { it.item.id }
                        ) { card ->
                            val badgeBg = when (card.badge?.tone) {
                                BadgeTone.POSITIVE -> c.greenTint
                                BadgeTone.INFO -> c.blueTint
                                BadgeTone.WARNING -> c.amberTint
                                BadgeTone.NEUTRAL, null -> c.cardElevated
                            }
                            val badgeFg = when (card.badge?.tone) {
                                BadgeTone.POSITIVE -> c.greenPrimary
                                BadgeTone.INFO -> c.blueAccent
                                BadgeTone.WARNING -> c.amberAccent
                                BadgeTone.NEUTRAL, null -> c.textSecondary
                            }
                            Card(
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = c.card),
                                border = BorderStroke(1.dp, c.border),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 72.dp)
                                    .clickable {
                                        keyboardController?.hide()
                                        focusManager.clearFocus()
                                        when (val target = card.item.target) {
                                            is FeatureNavigationTarget.SettingsDestination ->
                                                onOpenSettingsRoute(target.route)
                                            is FeatureNavigationTarget.TopLevelScreen ->
                                                onOpenTopLevelScreen(target.screen)
                                        }
                                    }
                                    .testTag("feature_card_${card.item.id}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = c.greenTint,
                                        modifier = Modifier
                                            .padding(top = 2.dp)
                                            .size(40.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = card.item.icon,
                                                contentDescription = null,
                                                tint = c.greenPrimary,
                                                modifier = Modifier.size(21.dp)
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.width(12.dp))

                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = card.title,
                                                fontSize = 14.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = c.textPrimary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            if (card.badge != null) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Surface(
                                                    shape = RoundedCornerShape(50),
                                                    color = badgeBg
                                                ) {
                                                    Text(
                                                        text = card.badge.text,
                                                        fontSize = 9.sp,
                                                        fontWeight = FontWeight.ExtraBold,
                                                        color = badgeFg,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                        }
                                        Text(
                                            text = card.description,
                                            fontSize = 12.5.sp,
                                            lineHeight = 18.sp,
                                            color = c.textSecondary
                                        )
                                        Text(
                                            text = stringResource(R.string.features_where_prefix, card.location),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = c.greenPrimary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(6.dp))

                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = c.textMuted,
                                        modifier = Modifier
                                            .padding(top = 10.dp)
                                            .size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
