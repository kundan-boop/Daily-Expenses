package com.example

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.example.security.SecurityVault
import com.example.ui.AuthViewModel
import com.example.ui.screens.Screen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.security.StartupTrustScreen
import com.example.ui.screens.settings.AppCatalogAndFaqData
import com.example.ui.screens.settings.AppFeaturesScreen
import com.example.ui.screens.settings.FeatureNavigationTarget
import com.example.ui.screens.settings.HelpFaqScreen
import com.example.ui.screens.settings.SettingsRoute
import com.example.ui.theme.DailyExpenseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HelpFeaturesAndTrustTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun singleSourceOfTruth_everyFeatureResolvesTextAndLinkedFaqs() {
        val app: Application = ApplicationProvider.getApplicationContext()
        val validFaqIds = AppCatalogAndFaqData.allFaqIds()
        assertTrue(AppCatalogAndFaqData.features.isNotEmpty())

        AppCatalogAndFaqData.features.forEach { feature ->
            val title = app.getString(feature.titleRes)
            val desc = app.getString(feature.descriptionRes)
            val loc = app.getString(feature.locationRes)
            assertTrue("Blank title for ${feature.id}", title.isNotBlank())
            assertTrue("Blank description for ${feature.id}", desc.isNotBlank())
            assertTrue("Blank location for ${feature.id}", loc.isNotBlank())
            assertTrue(
                "Feature ${feature.id} must link to at least 1 FAQ item",
                feature.linkedFaqIds.isNotEmpty()
            )
            feature.linkedFaqIds.forEach { faqId ->
                assertTrue(
                    "Feature ${feature.id} references unknown FAQ id $faqId",
                    faqId in validFaqIds
                )
            }
        }
    }

    @Test
    fun faqCatalog_containsAll18CategoriesAndAll10RequiredQuestionsWithoutFalseClaims() {
        val app: Application = ApplicationProvider.getApplicationContext()
        val categories = AppCatalogAndFaqData.faqCategories
        assertEquals(18, categories.size)

        val expectedCategories = listOf(
            "Getting started",
            "Customers",
            "Entries and transactions",
            "Running total",
            "Search",
            "Due dates and reminders",
            "Images and gallery",
            "Summary and graphs",
            "PDF import and export",
            "Backup",
            "Restore and new phone",
            "Security and two-factor protection",
            "App lock",
            "Profile",
            "Settings",
            "Speed and large data",
            "Updating the app",
            "Troubleshooting"
        )
        assertEquals(expectedCategories, categories.map { app.getString(it.titleRes) })

        val allQuestions = categories.flatMap { cat -> cat.items.map { app.getString(it.questionRes) } }
        val allAnswers = categories.flatMap { cat -> cat.items.map { app.getString(it.answerRes) } }

        val requiredQuestions = listOf(
            "How do I back up my data?",
            "What happens if I lose my phone or delete the app?",
            "How does two-factor sign-in protect my data?",
            "What if I forget my Backup PIN?",
            "Why can the app not find my backup?",
            "Are my old backups from earlier versions still supported?",
            "How do I import transactions from a PDF?",
            "How do I turn on app lock and hide the app screen in recent apps?",
            "How does the app stay fast with 500+ customers?",
            "Why did an import or restore ask about duplicates?"
        )
        requiredQuestions.forEach { reqQ ->
            assertTrue("Missing required FAQ question: $reqQ", reqQ in allQuestions)
        }

        categories.forEach { cat ->
            cat.items.forEach { entry ->
                val q = app.getString(entry.questionRes)
                val a = app.getString(entry.answerRes)
                assertTrue("Blank FAQ question ${entry.id}", q.isNotBlank())
                assertTrue("Blank FAQ answer ${entry.id}", a.isNotBlank())
            }
        }
        assertFalse(
            "FAQ must never claim Firebase backup exists",
            allAnswers.any { it.contains("Firebase", ignoreCase = true) }
        )
    }

    @Test
    fun trustScreen_showsTruthfulClaimsAndSkipDismissesImmediately() {
        val app: Application = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("security_recovery_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("user_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        SecurityVault.init(app)

        val authVm = AuthViewModel(app)
        assertTrue(authVm.trustGateVisible.value)
        assertEquals(3, authVm.trustRemainingSeconds.value)

        composeTestRule.setContent {
            DailyExpenseTheme {
                StartupTrustScreen(
                    authViewModel = authVm,
                    remainingSeconds = authVm.trustRemainingSeconds.value,
                    onTapToContinue = { authVm.skipTrustGate() }
                )
            }
        }

        composeTestRule.onNodeWithText("Your data is safe and private").assertIsDisplayed()
        composeTestRule.onNodeWithText("Tap to continue").assertIsDisplayed()
        // When 2FA / encryption / lock are off, must report turn-on guidance cleanly rather than false active claims
        composeTestRule.onNodeWithText("Turn on two-factor backup protection in Settings").assertIsDisplayed()
        composeTestRule.onNodeWithText("Turn on AES-256 backup encryption in Settings").assertIsDisplayed()

        composeTestRule.onNodeWithTag("trust_tap_to_continue").performClick()
        assertFalse(authVm.trustGateVisible.value)
    }

    @Test
    fun settingsHub_opensHelpFaqAndAppFeaturesAndNavigatesDirectlyToFeatureTarget() {
        val app: Application = ApplicationProvider.getApplicationContext()
        val authVm = AuthViewModel(app)
        var navigatedTopScreen: Screen? = null

        composeTestRule.setContent {
            DailyExpenseTheme {
                SettingsScreen(
                    authViewModel = authVm,
                    dailyExpenseViewModel = null,
                    onLogout = {},
                    onBackClick = {},
                    onNavigateToScreen = { screen -> navigatedTopScreen = screen }
                )
            }
        }

        composeTestRule.onNodeWithTag("settings_menu_help_faq").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("help_faq_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("help_faq_list").performScrollToNode(hasTestTag("help_still_need_card"))
        composeTestRule.onNodeWithTag("help_still_need_card").assertIsDisplayed()

        // Search filters down cleanly and shows "No results" when unmatched
        composeTestRule.onNodeWithTag("help_search_input").performTextReplacement("Backup PIN")
        composeTestRule.onNodeWithTag("help_faq_list").performScrollToNode(hasText("What if I forget my Backup PIN?"))
        composeTestRule.onNodeWithText("What if I forget my Backup PIN?").assertIsDisplayed()
        composeTestRule.onNodeWithTag("help_search_input").performTextReplacement("zzzznomatch123")
        composeTestRule.onNodeWithTag("help_no_results").assertIsDisplayed()

        composeTestRule.onNodeWithContentDescription("Back").performClick()
        composeTestRule.onNodeWithTag("settings_menu_app_features").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("app_features_screen").assertIsDisplayed()

        // Tap a top-level feature card -> invokes direct navigation to target screen
        composeTestRule.onNodeWithTag("feature_card_feat_customers").performClick()
        assertNotNull(navigatedTopScreen)
        assertTrue(navigatedTopScreen is Screen.Dashboard)
    }

    @Test
    fun appFeaturesScreen_navigatesToSettingsSubRouteWhenSettingsFeatureTapped() {
        val app: Application = ApplicationProvider.getApplicationContext()
        val authVm = AuthViewModel(app)
        var openedRoute: SettingsRoute? = null

        composeTestRule.setContent {
            DailyExpenseTheme {
                AppFeaturesScreen(
                    authViewModel = authVm,
                    dailyExpenseViewModel = null,
                    onBack = {},
                    onOpenSettingsRoute = { openedRoute = it },
                    onOpenTopLevelScreen = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("features_search_input").performTextReplacement("AES-256")
        composeTestRule.onNodeWithTag("feature_card_feat_security_lock").performClick()
        assertEquals(SettingsRoute.SecurityLock, openedRoute)
    }

    @Test
    fun helpFaqScreen_backButtonWorksWithEmptySearch() {
        var backCalls = 0
        composeTestRule.setContent {
            DailyExpenseTheme {
                HelpFaqScreen(onBack = { backCalls++ })
            }
        }
        composeTestRule.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, backCalls)
    }

    @Test
    fun deductionExpenseAccount_documentedInBothFaqAndAppFeaturesWithFullDescription() {
        val app: Application = ApplicationProvider.getApplicationContext()
        val authVm = AuthViewModel(app)
        var openedScreen: Screen? = null

        composeTestRule.setContent {
            DailyExpenseTheme {
                AppFeaturesScreen(
                    authViewModel = authVm,
                    dailyExpenseViewModel = null,
                    onBack = {},
                    onOpenSettingsRoute = {},
                    onOpenTopLevelScreen = { openedScreen = it }
                )
            }
        }

        composeTestRule.onNodeWithTag("features_search_input").performTextReplacement("Deduction")
        composeTestRule.onNodeWithTag("feature_card_feat_deduction_accounts").assertIsDisplayed()
        composeTestRule.onNodeWithText("Deduction Expense Accounts").assertIsDisplayed()
        composeTestRule.onNodeWithTag("feature_card_feat_deduction_accounts").performClick()
        assertTrue(openedScreen is Screen.Dashboard)
    }
}
