package com.fastmask.ui.navigation

import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.fastmask.domain.model.EmailState
import com.fastmask.testutil.mask
import com.fastmask.ui.routes.NavRoutes
import com.fastmask.ui.workspace.pendingWorkspaceCreate
import com.fastmask.ui.workspace.pendingWorkspaceDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WorkspaceHandoffRoutingTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun shareIntent(text: String) =
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)

    @Test
    fun `expanded share create routes into EMAIL_LIST SavedStateHandle and pops intermediate screens`() {
        val pending = PendingShare()
        pending.onCreate(shareIntent("Check https://example.com/signup"), null)

        lateinit var navController: NavHostController
        composeRule.setContent {
            navController = rememberNavController()
            NavHost(navController = navController, startDestination = NavRoutes.EMAIL_LIST) {
                composable(NavRoutes.EMAIL_LIST) {}
                composable(NavRoutes.SETTINGS) {}
                composable(
                    route = NavRoutes.CREATE_EMAIL,
                    arguments = listOf(
                        navArgument(NavRoutes.ARG_FOR_DOMAIN) {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                        navArgument(NavRoutes.ARG_EXPAND_CUSTOM) {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                    ),
                ) {}
                composable(
                    route = NavRoutes.EMAIL_DETAIL,
                    arguments = listOf(navArgument(NavRoutes.ARG_EMAIL_ID) { type = NavType.StringType }),
                ) {}
            }
            RoutePendingShare(
                pending = pending,
                signedIn = true,
                locked = false,
                navController = navController,
                useWorkspace = true,
            )
        }

        composeRule.waitForIdle()
        assertEquals(NavRoutes.EMAIL_LIST, navController.currentDestination?.route)
        val listEntry = navController.getBackStackEntry(NavRoutes.EMAIL_LIST)
        assertEquals("https://example.com", listEntry.savedStateHandle.pendingWorkspaceCreate().value)
        assertNull(pending.request)
    }

    @Test
    fun `expanded share create without URL posts empty prefill string into workspace`() {
        val pending = PendingShare()
        pending.onCreate(shareIntent("Just some plain text without a link"), null)

        lateinit var navController: NavHostController
        composeRule.setContent {
            navController = rememberNavController()
            NavHost(navController = navController, startDestination = NavRoutes.EMAIL_LIST) {
                composable(NavRoutes.EMAIL_LIST) {}
                composable(NavRoutes.SETTINGS) {}
            }
            RoutePendingShare(
                pending = pending,
                signedIn = true,
                locked = false,
                navController = navController,
                useWorkspace = true,
            )
        }

        composeRule.waitForIdle()
        assertEquals(NavRoutes.EMAIL_LIST, navController.currentDestination?.route)
        val listEntry = navController.getBackStackEntry(NavRoutes.EMAIL_LIST)
        assertEquals("", listEntry.savedStateHandle.pendingWorkspaceCreate().value)
        assertNull(pending.request)
    }

    @Test
    fun `expanded share matching existing mask routes into workspace detail via SavedStateHandle`() {
        val existingMask = mask(
            id = "mask-existing-42",
            email = "shop.1234@fastmail.com",
            state = EmailState.ENABLED,
            forDomain = "https://shop.example",
            description = "Shop",
        )
        val pending = PendingShare()
        pending.onCreate(shareIntent("shop.1234@fastmail.com"), null)

        lateinit var navController: NavHostController
        composeRule.setContent {
            navController = rememberNavController()
            NavHost(navController = navController, startDestination = NavRoutes.EMAIL_LIST) {
                composable(NavRoutes.EMAIL_LIST) {}
                composable(
                    route = NavRoutes.EMAIL_DETAIL,
                    arguments = listOf(navArgument(NavRoutes.ARG_EMAIL_ID) { type = NavType.StringType }),
                ) {}
            }
            RoutePendingShare(
                pending = pending,
                signedIn = true,
                locked = false,
                navController = navController,
                useWorkspace = true,
                loadCachedMasks = { listOf(existingMask) },
            )
        }

        composeRule.waitForIdle()
        assertEquals(NavRoutes.EMAIL_LIST, navController.currentDestination?.route)
        val listEntry = navController.getBackStackEntry(NavRoutes.EMAIL_LIST)
        assertEquals("mask-existing-42", listEntry.savedStateHandle.pendingWorkspaceDetail().value)
        assertNull(pending.request)
    }

    @Test
    fun `compact share create and detail keep standalone navigation`() {
        val pending = PendingShare()
        pending.onCreate(shareIntent("https://compact.example"), null)

        lateinit var navController: NavHostController
        composeRule.setContent {
            navController = rememberNavController()
            NavHost(navController = navController, startDestination = NavRoutes.EMAIL_LIST) {
                composable(NavRoutes.EMAIL_LIST) {}
                composable(
                    route = NavRoutes.CREATE_EMAIL,
                    arguments = listOf(
                        navArgument(NavRoutes.ARG_FOR_DOMAIN) {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                        navArgument(NavRoutes.ARG_EXPAND_CUSTOM) {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                    ),
                ) {}
                composable(
                    route = NavRoutes.EMAIL_DETAIL,
                    arguments = listOf(navArgument(NavRoutes.ARG_EMAIL_ID) { type = NavType.StringType }),
                ) {}
            }
            RoutePendingShare(
                pending = pending,
                signedIn = true,
                locked = false,
                navController = navController,
                useWorkspace = false,
            )
        }

        composeRule.waitForIdle()
        assertEquals(NavRoutes.CREATE_EMAIL, navController.currentDestination?.route)
        assertEquals(
            "https://compact.example",
            navController.currentBackStackEntry?.arguments?.getString(NavRoutes.ARG_FOR_DOMAIN),
        )
        assertNull(pending.request)
    }

    @Test
    fun `locked share does not route into workspace or consume request`() {
        val pending = PendingShare()
        pending.onCreate(shareIntent("https://locked.example"), null)

        lateinit var navController: NavHostController
        composeRule.setContent {
            navController = rememberNavController()
            NavHost(navController = navController, startDestination = NavRoutes.EMAIL_LIST) {
                composable(NavRoutes.EMAIL_LIST) {}
            }
            RoutePendingShare(
                pending = pending,
                signedIn = true,
                locked = true,
                navController = navController,
                useWorkspace = true,
            )
        }

        composeRule.waitForIdle()
        val listEntry = navController.getBackStackEntry(NavRoutes.EMAIL_LIST)
        assertNull(listEntry.savedStateHandle.pendingWorkspaceCreate().value)
        assertNotNull(pending.request)
    }
}
