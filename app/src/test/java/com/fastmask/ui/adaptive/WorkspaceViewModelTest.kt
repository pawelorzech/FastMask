package com.fastmask.ui.adaptive

import androidx.lifecycle.SavedStateHandle
import com.fastmask.domain.model.EmailState
import com.fastmask.ui.list.ListResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceViewModelTest {

    @Test
    fun `selection and create pane survive recreation via SavedStateHandle`() {
        val handle = SavedStateHandle()
        val first = WorkspaceViewModel(handle)
        assertEquals(WorkspaceDetailPane.None, first.detailPane.value)
        assertNull(first.selectedEmailId)

        first.selectEmail("mask-42")
        assertEquals(WorkspaceDetailPane.Detail("mask-42"), first.detailPane.value)
        assertEquals("mask-42", first.selectedEmailId)

        val restoredDetail = WorkspaceViewModel(handle)
        assertEquals(WorkspaceDetailPane.Detail("mask-42"), restoredDetail.detailPane.value)

        restoredDetail.openCreate("https://example.com")
        val restoredCreate = WorkspaceViewModel(handle)
        assertEquals(WorkspaceDetailPane.Create("https://example.com"), restoredCreate.detailPane.value)
        assertNull(restoredCreate.selectedEmailId)

        restoredCreate.clearDetail()
        val restoredEmpty = WorkspaceViewModel(handle)
        assertEquals(WorkspaceDetailPane.None, restoredEmpty.detailPane.value)
    }

    @Test
    fun `creating a mask from detail pane selects it and posts list result`() {
        val vm = WorkspaceViewModel(SavedStateHandle())
        vm.openCreate()

        vm.onMaskCreated(id = "m-new", email = "fresh.mask@fastmail.com")

        assertEquals(WorkspaceDetailPane.Detail("m-new"), vm.detailPane.value)
        assertEquals(ListResult.Created("fresh.mask@fastmail.com"), vm.pendingListResult.value)

        vm.consumeListResult(ListResult.Created("fresh.mask@fastmail.com"))
        assertNull(vm.pendingListResult.value)
    }

    @Test
    fun `archiving selected mask posts undo result and clears detail pane`() {
        val vm = WorkspaceViewModel(SavedStateHandle())
        vm.selectEmail("m-1")

        vm.onMaskArchived(id = "m-1", previousState = EmailState.DISABLED)

        assertEquals(WorkspaceDetailPane.None, vm.detailPane.value)
        val result = vm.pendingListResult.value
        assertTrue(result is ListResult.Archived)
        val archived = result as ListResult.Archived
        assertEquals("m-1", archived.id)
        assertEquals(EmailState.DISABLED, archived.previousState)
    }

    @Test
    fun `switching masks with a clean detail selects immediately`() {
        val vm = WorkspaceViewModel(SavedStateHandle())
        vm.selectEmail("m-1")

        vm.requestSelectEmail("m-2", detailHasUnsavedEdits = false)

        assertEquals(WorkspaceDetailPane.Detail("m-2"), vm.detailPane.value)
        assertNull(vm.pendingSelection.value)
    }

    @Test
    fun `switching masks with unsaved edits waits for confirmation`() {
        val vm = WorkspaceViewModel(SavedStateHandle())
        vm.selectEmail("m-1")

        vm.requestSelectEmail("m-2", detailHasUnsavedEdits = true)

        assertEquals(WorkspaceDetailPane.Detail("m-1"), vm.detailPane.value)
        assertEquals("m-2", vm.pendingSelection.value)

        vm.confirmPendingSelection()

        assertEquals(WorkspaceDetailPane.Detail("m-2"), vm.detailPane.value)
        assertNull(vm.pendingSelection.value)
    }

    @Test
    fun `dismissing the discard dialog keeps the selection`() {
        val vm = WorkspaceViewModel(SavedStateHandle())
        vm.selectEmail("m-1")
        vm.requestSelectEmail("m-2", detailHasUnsavedEdits = true)

        vm.dismissPendingSelection()

        assertEquals(WorkspaceDetailPane.Detail("m-1"), vm.detailPane.value)
        assertNull(vm.pendingSelection.value)
    }

    @Test
    fun `reselecting the open mask never asks and a pending switch survives recreation`() {
        val handle = SavedStateHandle()
        val vm = WorkspaceViewModel(handle)
        vm.selectEmail("m-1")

        vm.requestSelectEmail("m-1", detailHasUnsavedEdits = true)
        assertNull(vm.pendingSelection.value)

        vm.requestSelectEmail("m-2", detailHasUnsavedEdits = true)
        assertEquals("m-2", WorkspaceViewModel(handle).pendingSelection.value)
    }

    @Test
    fun `dirty edits do not gate selecting from the create pane or after the pane closes`() {
        val vm = WorkspaceViewModel(SavedStateHandle())
        vm.openCreate()
        vm.requestSelectEmail("m-2", detailHasUnsavedEdits = true)
        assertEquals(WorkspaceDetailPane.Detail("m-2"), vm.detailPane.value)

        vm.requestSelectEmail("m-3", detailHasUnsavedEdits = true)
        vm.clearDetail()
        assertNull(vm.pendingSelection.value)
    }
}
