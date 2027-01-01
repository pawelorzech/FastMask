@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.fastmask.ui.list

import androidx.lifecycle.SavedStateHandle
import com.fastmask.domain.model.RowMetadataField
import com.fastmask.domain.model.Session
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeRowMetadataSetting
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.MainDispatcherRule
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MaskedEmailListRowMetadataTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun `list viewModel reflects row metadata setting updates including address-only`() = runTest {
        val rowMetadataSetting = FakeRowMetadataSetting(setOf(RowMetadataField.DOMAIN, RowMetadataField.TIME))
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = FakeMaskedEmailRepository(),
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            rowMetadataSetting = rowMetadataSetting,
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        advanceUntilIdle()

        assertEquals(
            setOf(RowMetadataField.DOMAIN, RowMetadataField.TIME),
            viewModel.uiState.value.visibleRowMetadata,
        )

        rowMetadataSetting.setVisibleRowMetadata(emptySet())
        advanceUntilIdle()

        assertEquals(emptySet<RowMetadataField>(), viewModel.uiState.value.visibleRowMetadata)
    }
}
