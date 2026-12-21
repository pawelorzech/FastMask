package com.fastmask.ui.list

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.review.ReviewTrigger
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.mask
import com.fastmask.ui.workspace.WorkspaceDetailPane
import com.fastmask.ui.workspace.WorkspaceViewModel
import com.fastmask.ui.create.CreateMaskedEmailViewModel
import com.fastmask.ui.theme.FastMaskTheme
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class NoMatchesCreateFromSearchUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    @Test
    fun noMatchesBlockShowsCreateForQueryAlongsideClearSearch() {
        var cleared = false
        var createdFor: String? = null

        composeRule.setContent {
            FastMaskTheme {
                NoMatchesBlock(
                    hasQuery = true,
                    query = "  stripe.com  ",
                    onClearSearch = { cleared = true },
                    onCreateForQuery = { createdFor = it },
                )
            }
        }

        val createLabel = string(R.string.email_list_create_for_query, "stripe.com")
        composeRule.onNodeWithText(createLabel).assertIsDisplayed().performClick()
        assertEquals("stripe.com", createdFor)

        composeRule.onNodeWithText(string(R.string.email_list_clear_search))
            .assertIsDisplayed()
            .performClick()
        assertTrue(cleared)
    }

    @Test
    fun compactListNoMatchesOpensCreatePrefilledWithQuery() {
        var navigatedQuery: String? = null
        val uiState = MaskedEmailListUiState(
            emails = listOf(mask("m-1", forDomain = "https://github.com")),
            searchQuery = "notion.so",
            isLoading = false,
        )

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = uiState,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                    highlightEmail = null,
                    onSearchQueryChange = {},
                    onFilterSelect = {},
                    onRowOpen = {},
                    onRowCopy = { true },
                    onReauthenticate = {},
                    onRefresh = {},
                    onNavigateToCreate = {},
                    onNavigateToCreateForQuery = { navigatedQuery = it },
                    onRandomMask = {},
                    onNavigateToSettings = {},
                    onTutorialBounds = { _, _ -> },
                    demoBanner = {},
                )
            }
        }

        val createLabel = string(R.string.email_list_create_for_query, "notion.so")
        composeRule.onNodeWithText(createLabel).assertIsDisplayed().performClick()
        assertEquals("notion.so", navigatedQuery)
    }

    @Test
    fun adaptiveWorkspaceListNoMatchesPrefillsCreateVmAndOpensCreatePane() {
        val workspaceVm = WorkspaceViewModel(SavedStateHandle())
        val createVm = CreateMaskedEmailViewModel(
            savedStateHandle = SavedStateHandle(),
            maskedEmailRepository = FakeMaskedEmailRepository(),
            reviewTrigger = object : ReviewTrigger {
                override suspend fun onMaskCreated() = Unit
            },
            defaultDispatcher = Dispatchers.Unconfined,
        )
        val uiState = MaskedEmailListUiState(
            emails = listOf(mask("m-1", forDomain = "https://github.com")),
            searchQuery = "linear.app",
            isLoading = false,
        )

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = uiState,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                    highlightEmail = null,
                    onSearchQueryChange = {},
                    onFilterSelect = {},
                    onRowOpen = {},
                    onRowCopy = { true },
                    onReauthenticate = {},
                    onRefresh = {},
                    onNavigateToCreate = { workspaceVm.openCreate() },
                    onNavigateToCreateForQuery = { query ->
                        createVm.resetForm(forDomain = query)
                        workspaceVm.openCreate()
                    },
                    onRandomMask = {},
                    onNavigateToSettings = {},
                    onTutorialBounds = { _, _ -> },
                    demoBanner = {},
                    inPane = true,
                )
            }
        }

        val createLabel = string(R.string.email_list_create_for_query, "linear.app")
        composeRule.onNodeWithText(createLabel).assertIsDisplayed().performClick()

        assertEquals(WorkspaceDetailPane.Create, workspaceVm.detailPane.value)
        assertEquals("linear.app", createVm.uiState.value.forDomain)
        assertEquals("linear.app", createVm.uiState.value.prefilledDomain)
    }
}
