package com.fastmask.ui.navigation

import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.fastmask.R
import com.fastmask.domain.model.Session
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.ui.auth.LoginScreen
import com.fastmask.ui.auth.LoginViewModel
import com.fastmask.ui.components.DemoBanner
import com.fastmask.ui.components.DemoBannerViewModel
import com.fastmask.ui.routes.NavRoutes
import com.fastmask.ui.routes.resetTo
import com.fastmask.ui.settings.SettingsAction
import com.fastmask.ui.settings.SettingsContent
import com.fastmask.ui.settings.SettingsUiState
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class DemoModalSignInNavigationUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun str(id: Int): String = composeRule.activity.getString(id)

    private fun setupNavGraph(
        sessions: FakeSessionRepository,
        startDestination: String,
    ): NavHostController {
        lateinit var navController: NavHostController
        val bannerViewModel = DemoBannerViewModel(sessions)
        composeRule.setContent {
            FastMaskTheme {
                navController = rememberNavController()
                val openModalLogin: () -> Unit = {
                    navController.navigate(NavRoutes.login(modal = true)) { launchSingleTop = true }
                }
                NavHost(navController = navController, startDestination = startDestination) {
                    composable(NavRoutes.EMAIL_LIST) {
                        DemoBanner(
                            onSignInClick = openModalLogin,
                            viewModel = bannerViewModel,
                        )
                    }
                    composable(NavRoutes.SETTINGS) {
                        val session by sessions.session.collectAsStateWithLifecycle()
                        SettingsContent(
                            state = SettingsUiState(isDemo = session.isDemo),
                            snackbarHostState = remember { SnackbarHostState() },
                            monetizationEnabled = false,
                            onAction = { action ->
                                if (action == SettingsAction.ExitDemoMode) {
                                    openModalLogin()
                                }
                            },
                        )
                    }
                    composable(
                        route = NavRoutes.LOGIN,
                        arguments = listOf(
                            navArgument(NavRoutes.ARG_LOGIN_MODAL) {
                                type = NavType.BoolType
                                defaultValue = false
                            },
                        ),
                    ) { entry ->
                        val isModal = entry.arguments?.getBoolean(NavRoutes.ARG_LOGIN_MODAL) == true
                        val loginViewModel = remember(entry) {
                            LoginViewModel(
                                sessionRepository = sessions,
                                savedStateHandle = SavedStateHandle(mapOf(NavRoutes.ARG_LOGIN_MODAL to isModal)),
                            )
                        }
                        LoginScreen(
                            onLoginSuccess = { navController.resetTo(NavRoutes.EMAIL_LIST) },
                            onEnterDemo = {},
                            isModal = isModal,
                            onNavigateBack = { navController.popBackStack() },
                            viewModel = loginViewModel,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        return navController
    }

    @Test
    fun closingModalLoginFromDemoBannerReturnsToListWithDemoSessionIntact() {
        val sessions = FakeSessionRepository(initial = Session.DEMO)
        val navController = setupNavGraph(sessions, startDestination = NavRoutes.EMAIL_LIST)

        composeRule.onNodeWithText(str(R.string.demo_banner_signin)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(NavRoutes.LOGIN, navController.currentDestination?.route)
        assertEquals(true, navController.currentBackStackEntry?.arguments?.getBoolean(NavRoutes.ARG_LOGIN_MODAL))
        assertEquals(Session.DEMO, sessions.session.value)
        assertEquals(0, sessions.signOutCalls)
        composeRule.onNodeWithText(str(R.string.login_try_demo)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(str(R.string.action_close)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(NavRoutes.EMAIL_LIST, navController.currentDestination?.route)
        assertEquals(Session.DEMO, sessions.session.value)
        composeRule.onNodeWithText(str(R.string.demo_banner_signin)).assertIsDisplayed()
    }

    @Test
    fun closingModalLoginFromSettingsReturnsToSettingsWithDemoSessionIntact() {
        val sessions = FakeSessionRepository(initial = Session.DEMO)
        val navController = setupNavGraph(sessions, startDestination = NavRoutes.SETTINGS)

        composeRule.onNodeWithText(str(R.string.settings_signin_with_fastmail))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(NavRoutes.LOGIN, navController.currentDestination?.route)
        assertEquals(true, navController.currentBackStackEntry?.arguments?.getBoolean(NavRoutes.ARG_LOGIN_MODAL))
        assertEquals(Session.DEMO, sessions.session.value)
        assertEquals(0, sessions.signOutCalls)
        composeRule.onNodeWithContentDescription(str(R.string.action_close)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(NavRoutes.SETTINGS, navController.currentDestination?.route)
        assertEquals(Session.DEMO, sessions.session.value)
    }

    @Test
    fun signingInFromModalLoginEndsDemoAndResetsNavigationToEmailList() {
        val sessions = FakeSessionRepository(initial = Session.DEMO)
        val navController = setupNavGraph(sessions, startDestination = NavRoutes.SETTINGS)

        composeRule.onNodeWithText(str(R.string.settings_signin_with_fastmail))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(str(R.string.login_api_token_label)).performTextInput("fmu1-example")
        composeRule.waitForIdle()
        composeRule.onNodeWithText(str(R.string.login_button)).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(Session.ACCOUNT, sessions.session.value)
        assertEquals(1, sessions.signInCalls)
        assertEquals(NavRoutes.EMAIL_LIST, navController.currentDestination?.route)
        assertNull("back stack should be reset to EMAIL_LIST", navController.previousBackStackEntry)
    }
}
