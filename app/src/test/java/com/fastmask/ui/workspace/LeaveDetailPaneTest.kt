@file:OptIn(androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi::class)

package com.fastmask.ui.workspace

import androidx.activity.ComponentActivity
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import androidx.compose.material3.adaptive.navigation.BackNavigationBehavior
import androidx.compose.material3.adaptive.navigation.ThreePaneScaffoldNavigator
import androidx.compose.material3.adaptive.navigation.rememberListDetailPaneScaffoldNavigator
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LeaveDetailPaneTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `leaving the detail pane returns to list without leaving a stale entry behind`() {
        lateinit var navigator: ThreePaneScaffoldNavigator<String>
        lateinit var scope: CoroutineScope

        composeRule.setContent {
            navigator = rememberListDetailPaneScaffoldNavigator<String>()
            scope = rememberCoroutineScope()
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            scope.launch { navigator.navigateTo(ListDetailPaneScaffoldRole.Detail, "detail") }
        }
        composeRule.waitForIdle()
        assertEquals(ListDetailPaneScaffoldRole.Detail, navigator.currentDestination?.pane)

        composeRule.runOnIdle { scope.launch { navigator.leaveDetailPane() } }
        composeRule.waitForIdle()

        assertEquals(ListDetailPaneScaffoldRole.List, navigator.currentDestination?.pane)
        // navigateTo(List) after a pop would leave [List, Detail, List] and a back press would
        // land on the Detail the user just closed.
        assertFalse(navigator.canNavigateBack(BackNavigationBehavior.PopLatest))
    }

    @Test
    fun `leaving when detail is not current does nothing`() {
        lateinit var navigator: ThreePaneScaffoldNavigator<String>
        lateinit var scope: CoroutineScope

        composeRule.setContent {
            navigator = rememberListDetailPaneScaffoldNavigator<String>()
            scope = rememberCoroutineScope()
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle { scope.launch { navigator.leaveDetailPane() } }
        composeRule.waitForIdle()

        assertEquals(ListDetailPaneScaffoldRole.List, navigator.currentDestination?.pane)
        assertFalse(navigator.canNavigateBack(BackNavigationBehavior.PopLatest))
    }
}
