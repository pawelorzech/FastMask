package com.fastmask.ui.navigation

import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.mask
import com.fastmask.ui.list.MaskedEmailListScreen
import com.fastmask.ui.list.MaskedEmailListViewModel
import com.fastmask.ui.list.consumePendingHygieneAudit
import com.fastmask.ui.list.pendingHygieneAudit
import com.fastmask.ui.routes.NavRoutes
import com.fastmask.ui.settings.SettingsContent
import com.fastmask.ui.settings.SettingsUiState
import com.fastmask.ui.theme.FastMaskTheme
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SettingsMaskHygieneNavigationUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun settingsDataSectionShowsMaskHygieneInDemoModeWithoutMonetizationAndInvokesCallback() {
        var openedCount = 0

        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(isDemo = true),
                    snackbarHostState = remember { SnackbarHostState() },
                    monetizationEnabled = false,
                    onAction = {},
                    onOpenMaskHygiene = { openedCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        val dataHeader = composeRule.activity.getString(R.string.settings_data_section)
        val hygieneTitle = composeRule.activity.getString(R.string.list_hygiene_title)
        composeRule.onNodeWithText(dataHeader).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(hygieneTitle).performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, openedCount)
    }

    @Test
    fun tappingMaskHygieneInSettingsPopsBackAndOpensHygieneSheetOnce() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    "p1",
                    email = "pending@fastmail.com",
                    state = EmailState.PENDING,
                    forDomain = "one.com",
                    createdAt = now.minusSeconds(10 * 86_400L),
                ),
            ),
        )
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = FakeSessionRepository(),
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = Dispatchers.Unconfined,
        ).apply {
            clockMillis = { now.toEpochMilli() }
        }

        lateinit var navController: NavHostController
        composeRule.setContent {
            FastMaskTheme {
                navController = rememberNavController()
                NavHost(navController = navController, startDestination = NavRoutes.EMAIL_LIST) {
                    composable(NavRoutes.EMAIL_LIST) { entry ->
                        val pendingHygieneAudit by entry.savedStateHandle
                            .pendingHygieneAudit()
                            .collectAsStateWithLifecycle()
                        MaskedEmailListScreen(
                            onNavigateToCreate = {},
                            onNavigateToDetail = {},
                            onNavigateToSettings = {
                                navController.navigate(NavRoutes.settings()) { launchSingleTop = true }
                            },
                            onSignInFromBanner = {},
                            onReauthenticate = {},
                            pendingHygieneAudit = pendingHygieneAudit,
                            onHygieneAuditConsumed = { entry.savedStateHandle.consumePendingHygieneAudit() },
                            viewModel = viewModel,
                        )
                    }
                    composable(
                        route = NavRoutes.SETTINGS,
                        arguments = listOf(
                            navArgument(NavRoutes.ARG_SETTINGS_SECTION) {
                                type = NavType.StringType
                                defaultValue = ""
                            },
                        ),
                    ) {
                        SettingsContent(
                            state = SettingsUiState(),
                            snackbarHostState = remember { SnackbarHostState() },
                            onAction = {},
                            onOpenMaskHygiene = { navController.openMaskHygieneFromSettings() },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Navigate to Settings and tap Data -> Mask hygiene.
        composeRule.runOnIdle {
            navController.navigate(NavRoutes.settings())
        }
        composeRule.waitForIdle()
        assertEquals(NavRoutes.SETTINGS, navController.currentDestination?.route)

        val hygieneTitle = composeRule.activity.getString(R.string.list_hygiene_title)
        composeRule.onNodeWithText(hygieneTitle).performScrollTo().performClick()
        composeRule.waitForIdle()

        // Returned to EMAIL_LIST, opened MaskHygieneBottomSheet, and consumed the one-shot flag.
        assertEquals(NavRoutes.EMAIL_LIST, navController.currentDestination?.route)
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()
        val listEntry = navController.getBackStackEntry(NavRoutes.EMAIL_LIST)
        assertFalse(listEntry.savedStateHandle.pendingHygieneAudit().value)

        // Closing the sheet leaves it closed without re-triggering.
        composeRule.onNodeWithTag("hygiene_close_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertDoesNotExist()
    }

    @Test
    fun openMaskHygieneFromSettingsPopsIntermediateDetailScreenToList() {
        lateinit var navController: NavHostController
        composeRule.setContent {
            navController = rememberNavController()
            NavHost(navController = navController, startDestination = NavRoutes.EMAIL_LIST) {
                composable(NavRoutes.EMAIL_LIST) {}
                composable(
                    route = NavRoutes.EMAIL_DETAIL,
                    arguments = listOf(navArgument(NavRoutes.ARG_EMAIL_ID) { type = NavType.StringType }),
                ) {}
                composable(
                    route = NavRoutes.SETTINGS,
                    arguments = listOf(
                        navArgument(NavRoutes.ARG_SETTINGS_SECTION) {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                    ),
                ) {}
            }
        }

        composeRule.runOnIdle {
            navController.navigate(NavRoutes.emailDetail("m1"))
            navController.navigate(NavRoutes.settings())
        }
        composeRule.waitForIdle()
        assertEquals(NavRoutes.SETTINGS, navController.currentDestination?.route)

        composeRule.runOnIdle {
            navController.openMaskHygieneFromSettings()
        }
        composeRule.waitForIdle()

        assertEquals(NavRoutes.EMAIL_LIST, navController.currentDestination?.route)
        val listEntry = navController.getBackStackEntry(NavRoutes.EMAIL_LIST)
        assertTrue(listEntry.savedStateHandle.pendingHygieneAudit().value)
    }
}
