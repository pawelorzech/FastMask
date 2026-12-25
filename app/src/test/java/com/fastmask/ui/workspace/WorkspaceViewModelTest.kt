package com.fastmask.ui.workspace

import androidx.lifecycle.SavedStateHandle
import com.fastmask.domain.model.EmailState
import com.fastmask.ui.detail.RotationNotice
import com.fastmask.ui.list.ListResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

        restoredDetail.openCreate()
        val restoredCreate = WorkspaceViewModel(handle)
        assertEquals(WorkspaceDetailPane.Create(), restoredCreate.detailPane.value)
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
        assertNull(archived.toWatchUndoSnapshot())
    }

    @Test
    fun `archiving watched mask preserves WatchUndoSnapshot in posted ListResult`() {
        val vm = WorkspaceViewModel(SavedStateHandle())
        vm.selectEmail("m-1")
        val snapshot = com.fastmask.domain.repository.WatchUndoSnapshot(
            owner = "owner-a",
            generation = 5L,
            watermarks = mapOf("m-1" to 9_900L),
        )

        vm.onMaskArchived(
            id = "m-1",
            previousState = EmailState.ENABLED,
            removedWatch = snapshot,
        )

        assertEquals(WorkspaceDetailPane.None, vm.detailPane.value)
        val archived = vm.pendingListResult.value as ListResult.Archived
        assertEquals("m-1", archived.id)
        assertEquals(EmailState.ENABLED, archived.previousState)
        assertEquals(snapshot, archived.toWatchUndoSnapshot())
    }

    @Test
    fun `switching masks with a clean detail selects immediately`() {
        val vm = WorkspaceViewModel(SavedStateHandle())
        vm.selectEmail("m-1")

        vm.requestSelectEmail("m-2", hasUnsavedChanges = false)

        assertEquals(WorkspaceDetailPane.Detail("m-2"), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)
    }

    @Test
    fun `switching masks with unsaved edits waits for confirmation`() {
        val vm = WorkspaceViewModel(SavedStateHandle())
        vm.selectEmail("m-1")

        vm.requestSelectEmail("m-2", hasUnsavedChanges = true)

        assertEquals(WorkspaceDetailPane.Detail("m-1"), vm.detailPane.value)
        assertEquals(PendingWorkspaceNavigation.SelectEmail("m-2"), vm.pendingNavigation.value)

        vm.confirmPendingNavigation()

        assertEquals(WorkspaceDetailPane.Detail("m-2"), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)
    }

    @Test
    fun `dismissing the discard dialog keeps the selection`() {
        val vm = WorkspaceViewModel(SavedStateHandle())
        vm.selectEmail("m-1")
        vm.requestSelectEmail("m-2", hasUnsavedChanges = true)

        vm.dismissPendingNavigation()

        assertEquals(WorkspaceDetailPane.Detail("m-1"), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)
    }

    @Test
    fun `reselecting the open mask never asks and a pending switch survives recreation`() {
        val handle = SavedStateHandle()
        val vm = WorkspaceViewModel(handle)
        vm.selectEmail("m-1")

        vm.requestSelectEmail("m-1", hasUnsavedChanges = true)
        assertNull(vm.pendingNavigation.value)

        vm.requestSelectEmail("m-2", hasUnsavedChanges = true)
        assertEquals(
            PendingWorkspaceNavigation.SelectEmail("m-2"),
            WorkspaceViewModel(handle).pendingNavigation.value,
        )
    }

    @Test
    fun `selecting a mask from a dirty create pane waits for confirmation`() {
        val vm = WorkspaceViewModel(SavedStateHandle())
        vm.openCreate()

        vm.requestSelectEmail("m-2", hasUnsavedChanges = true)

        assertEquals(WorkspaceDetailPane.Create(), vm.detailPane.value)
        assertEquals(PendingWorkspaceNavigation.SelectEmail("m-2"), vm.pendingNavigation.value)

        vm.dismissPendingNavigation()
        assertEquals(WorkspaceDetailPane.Create(), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)

        vm.requestSelectEmail("m-2", hasUnsavedChanges = true)
        vm.confirmPendingNavigation()
        assertEquals(WorkspaceDetailPane.Detail("m-2"), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)
    }

    @Test
    fun `selecting a mask from a clean create pane switches immediately`() {
        val vm = WorkspaceViewModel(SavedStateHandle())
        vm.openCreate()

        vm.requestSelectEmail("m-2", hasUnsavedChanges = false)

        assertEquals(WorkspaceDetailPane.Detail("m-2"), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)
    }

    @Test
    fun `opening create from a dirty detail pane waits for confirmation and survives recreation`() {
        val handle = SavedStateHandle()
        val vm = WorkspaceViewModel(handle)
        vm.selectEmail("m-1")

        vm.requestOpenCreate(hasUnsavedChanges = true)

        assertEquals(WorkspaceDetailPane.Detail("m-1"), vm.detailPane.value)
        assertEquals(PendingWorkspaceNavigation.OpenCreate(), vm.pendingNavigation.value)

        val restored = WorkspaceViewModel(handle)
        assertEquals(WorkspaceDetailPane.Detail("m-1"), restored.detailPane.value)
        assertEquals(PendingWorkspaceNavigation.OpenCreate(), restored.pendingNavigation.value)

        restored.confirmPendingNavigation()
        assertEquals(WorkspaceDetailPane.Create(), restored.detailPane.value)
        assertNull(restored.pendingNavigation.value)
    }

    @Test
    fun `dismissing pending create keeps the open detail`() {
        val vm = WorkspaceViewModel(SavedStateHandle())
        vm.selectEmail("m-1")
        vm.requestOpenCreate(hasUnsavedChanges = true)

        vm.dismissPendingNavigation()

        assertEquals(WorkspaceDetailPane.Detail("m-1"), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)
    }

    @Test
    fun `opening create from a clean detail or while already in create never asks`() {
        val vm = WorkspaceViewModel(SavedStateHandle())
        vm.selectEmail("m-1")

        vm.requestOpenCreate(hasUnsavedChanges = false)
        assertEquals(WorkspaceDetailPane.Create(), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)

        vm.requestOpenCreate(hasUnsavedChanges = true)
        assertEquals(WorkspaceDetailPane.Create(), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)
    }

    @Test
    fun `dirty flag does not gate navigation from empty pane and clearDetail clears pending navigation`() {
        val vm = WorkspaceViewModel(SavedStateHandle())

        vm.requestOpenCreate(hasUnsavedChanges = true)
        assertEquals(WorkspaceDetailPane.Create(), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)

        vm.clearDetail()
        vm.requestSelectEmail("m-2", hasUnsavedChanges = true)
        assertEquals(WorkspaceDetailPane.Detail("m-2"), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)

        vm.requestSelectEmail("m-3", hasUnsavedChanges = true)
        assertEquals(PendingWorkspaceNavigation.SelectEmail("m-3"), vm.pendingNavigation.value)
        vm.clearDetail()
        assertNull(vm.pendingNavigation.value)
    }

    @Test
    fun `external detail handoff posts to SavedStateHandle, selects mask, and consumes key`() {
        val navHandle = SavedStateHandle()
        val vm = WorkspaceViewModel(SavedStateHandle())

        navHandle.postPendingWorkspaceDetail("mask-notif-1")
        assertEquals("mask-notif-1", navHandle.pendingWorkspaceDetail().value)

        // Clean workspace selects immediately and consumes the pending detail key.
        val pendingId = requireNotNull(navHandle.pendingWorkspaceDetail().value)
        vm.requestSelectEmail(pendingId, hasUnsavedChanges = false)
        navHandle.consumePendingWorkspaceDetail(pendingId)

        assertEquals(WorkspaceDetailPane.Detail("mask-notif-1"), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)
        assertNull(navHandle.pendingWorkspaceDetail().value)

        // Consuming an old key does not clobber a newer pending handoff.
        navHandle.postPendingWorkspaceDetail("mask-notif-2")
        navHandle.consumePendingWorkspaceDetail("mask-notif-1")
        assertEquals("mask-notif-2", navHandle.pendingWorkspaceDetail().value)
    }

    @Test
    fun `external detail handoff respects unsaved changes in detail or create pane`() {
        val navHandle = SavedStateHandle()
        val vm = WorkspaceViewModel(SavedStateHandle())
        vm.selectEmail("mask-editing")

        navHandle.postPendingWorkspaceDetail("mask-from-notification")
        val targetId = requireNotNull(navHandle.pendingWorkspaceDetail().value)
        vm.requestSelectEmail(targetId, hasUnsavedChanges = true)
        navHandle.consumePendingWorkspaceDetail(targetId)

        assertEquals(WorkspaceDetailPane.Detail("mask-editing"), vm.detailPane.value)
        assertEquals(PendingWorkspaceNavigation.SelectEmail("mask-from-notification"), vm.pendingNavigation.value)
        assertNull(navHandle.pendingWorkspaceDetail().value)

        vm.confirmPendingNavigation()
        assertEquals(WorkspaceDetailPane.Detail("mask-from-notification"), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)
    }

    @Test
    fun `rotating a mask switches detail pane to replacement and posts rotation notice`() {
        val vm = WorkspaceViewModel(SavedStateHandle())
        vm.selectEmail("m-old")

        val notice = RotationNotice(
            newEmailId = "m-new",
            newEmailAddress = "m-new@fastmail.com",
            oldEmailId = "m-old",
            oldPreviousState = EmailState.ENABLED,
            oldMaskPaused = true,
            oldMaskPauseFailed = false,
            copied = true,
        )
        vm.onMaskRotated(notice)

        assertEquals(WorkspaceDetailPane.Detail("m-new"), vm.detailPane.value)
        assertEquals(notice, vm.pendingRotationNotice.value)

        vm.consumeRotationNotice(notice)
        assertNull(vm.pendingRotationNotice.value)
    }

    @Test
    fun `requesting create for domain while create pane is dirty queues pending navigation and survives recreation`() {
        val handle = SavedStateHandle()
        val vm = WorkspaceViewModel(handle)
        vm.openCreate()

        val openedImmediately = vm.requestOpenCreate(hasUnsavedChanges = true, forDomain = "example.com")

        assertEquals(false, openedImmediately)
        assertEquals(WorkspaceDetailPane.Create(), vm.detailPane.value)
        assertEquals(PendingWorkspaceNavigation.OpenCreate(forDomain = "example.com"), vm.pendingNavigation.value)

        val restored = WorkspaceViewModel(handle)
        assertEquals(WorkspaceDetailPane.Create(), restored.detailPane.value)
        assertEquals(
            PendingWorkspaceNavigation.OpenCreate(forDomain = "example.com"),
            restored.pendingNavigation.value,
        )

        restored.confirmPendingNavigation()
        assertEquals(WorkspaceDetailPane.Create(), restored.detailPane.value)
        assertNull(restored.pendingNavigation.value)
        assertNull(WorkspaceViewModel(handle).pendingNavigation.value)
    }

    @Test
    fun `requesting create for domain while create pane is clean opens immediately without pending navigation`() {
        val vm = WorkspaceViewModel(SavedStateHandle())
        vm.openCreate()

        val openedImmediately = vm.requestOpenCreate(hasUnsavedChanges = false, forDomain = "example.com")

        assertEquals(true, openedImmediately)
        assertEquals(WorkspaceDetailPane.Create(), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)
    }

    @Test
    fun `requesting create for domain from dirty detail preserves forDomain and clears on dismiss`() {
        val handle = SavedStateHandle()
        val vm = WorkspaceViewModel(handle)
        vm.selectEmail("m-1")

        val openedImmediately = vm.requestOpenCreate(hasUnsavedChanges = true, forDomain = "figma.com")

        assertEquals(false, openedImmediately)
        assertEquals(WorkspaceDetailPane.Detail("m-1"), vm.detailPane.value)
        assertEquals(PendingWorkspaceNavigation.OpenCreate(forDomain = "figma.com"), vm.pendingNavigation.value)
        assertEquals(
            PendingWorkspaceNavigation.OpenCreate(forDomain = "figma.com"),
            WorkspaceViewModel(handle).pendingNavigation.value,
        )

        vm.dismissPendingNavigation()
        assertEquals(WorkspaceDetailPane.Detail("m-1"), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)
        assertNull(WorkspaceViewModel(handle).pendingNavigation.value)
    }

    @Test
    fun `external create handoff posts to SavedStateHandle, opens create, and consumes key`() {
        val navHandle = SavedStateHandle()
        val vm = WorkspaceViewModel(SavedStateHandle())

        navHandle.postPendingWorkspaceCreate("https://example.com")
        val pendingRequest = requireNotNull(navHandle.pendingWorkspaceCreate().value)
        assertEquals("https://example.com", pendingRequest.forDomain)
        assertFalse(pendingRequest.expandCustom)

        val openedImmediately = vm.requestOpenCreate(
            hasUnsavedChanges = false,
            forDomain = pendingRequest.forDomain,
            expandCustom = pendingRequest.expandCustom,
        )
        navHandle.consumePendingWorkspaceCreate(pendingRequest)

        assertEquals(true, openedImmediately)
        assertEquals(WorkspaceDetailPane.Create(), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)
        assertNull(navHandle.pendingWorkspaceCreate().value)

        // Consuming an old key does not clobber a newer pending handoff.
        navHandle.postPendingWorkspaceCreate("https://newer.example")
        navHandle.consumePendingWorkspaceCreate(pendingRequest)
        assertEquals("https://newer.example", navHandle.pendingWorkspaceCreate().value?.forDomain)
    }

    @Test
    fun `external create handoff respects unsaved changes in detail or create pane including empty prefill`() {
        val navHandle = SavedStateHandle()
        val vm = WorkspaceViewModel(SavedStateHandle())
        vm.selectEmail("mask-editing")

        navHandle.postPendingWorkspaceCreate("https://shared.example")
        val targetRequest = requireNotNull(navHandle.pendingWorkspaceCreate().value)
        val openedImmediately = vm.requestOpenCreate(
            hasUnsavedChanges = true,
            forDomain = targetRequest.forDomain,
            expandCustom = targetRequest.expandCustom,
        )
        navHandle.consumePendingWorkspaceCreate(targetRequest)

        assertEquals(false, openedImmediately)
        assertEquals(WorkspaceDetailPane.Detail("mask-editing"), vm.detailPane.value)
        assertEquals(
            PendingWorkspaceNavigation.OpenCreate(forDomain = "https://shared.example"),
            vm.pendingNavigation.value,
        )
        assertNull(navHandle.pendingWorkspaceCreate().value)

        vm.confirmPendingNavigation()
        assertEquals(WorkspaceDetailPane.Create(), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)

        // An external share with no URL (empty string prefill) still protects a dirty create form.
        navHandle.postPendingWorkspaceCreate("")
        val emptyRequest = requireNotNull(navHandle.pendingWorkspaceCreate().value)
        val openedEmpty = vm.requestOpenCreate(
            hasUnsavedChanges = true,
            forDomain = emptyRequest.forDomain,
            expandCustom = emptyRequest.expandCustom,
        )
        navHandle.consumePendingWorkspaceCreate(emptyRequest)

        assertEquals(false, openedEmpty)
        assertEquals(WorkspaceDetailPane.Create(), vm.detailPane.value)
        assertEquals(PendingWorkspaceNavigation.OpenCreate(forDomain = ""), vm.pendingNavigation.value)
        assertNull(navHandle.pendingWorkspaceCreate().value)
    }

    @Test
    fun `expandCustom survives SavedStateHandle recreation for active and pending create`() {
        val handle = SavedStateHandle()
        val vm = WorkspaceViewModel(handle)
        vm.selectEmail("m-1")

        val openedImmediately = vm.requestOpenCreate(
            hasUnsavedChanges = true,
            expandCustom = true,
        )
        assertFalse(openedImmediately)
        assertEquals(
            PendingWorkspaceNavigation.OpenCreate(forDomain = null, expandCustom = true),
            vm.pendingNavigation.value,
        )

        val restoredPending = WorkspaceViewModel(handle)
        assertEquals(
            PendingWorkspaceNavigation.OpenCreate(forDomain = null, expandCustom = true),
            restoredPending.pendingNavigation.value,
        )

        restoredPending.confirmPendingNavigation()
        assertEquals(WorkspaceDetailPane.Create(expandCustom = true), restoredPending.detailPane.value)
        assertNull(restoredPending.pendingNavigation.value)

        val restoredActive = WorkspaceViewModel(handle)
        assertEquals(WorkspaceDetailPane.Create(expandCustom = true), restoredActive.detailPane.value)

        restoredActive.selectEmail("m-2")
        assertEquals(WorkspaceDetailPane.Detail("m-2"), WorkspaceViewModel(handle).detailPane.value)
    }

    @Test
    fun `requesting expandCustom while create pane is already open expands immediately without discard dialog`() {
        val handle = SavedStateHandle()
        val vm = WorkspaceViewModel(handle)
        vm.openCreate(expandCustom = false)

        val opened = vm.requestOpenCreate(hasUnsavedChanges = true, expandCustom = true)

        assertTrue(opened)
        assertEquals(WorkspaceDetailPane.Create(expandCustom = true, expandCustomRequestId = 1), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)
        assertEquals(
            WorkspaceDetailPane.Create(expandCustom = true, expandCustomRequestId = 1),
            WorkspaceViewModel(handle).detailPane.value,
        )

        val reopened = vm.requestOpenCreate(hasUnsavedChanges = true, expandCustom = true)

        assertTrue(reopened)
        assertEquals(WorkspaceDetailPane.Create(expandCustom = true, expandCustomRequestId = 2), vm.detailPane.value)
        assertNull(vm.pendingNavigation.value)
        assertEquals(
            WorkspaceDetailPane.Create(expandCustom = true, expandCustomRequestId = 2),
            WorkspaceViewModel(handle).detailPane.value,
        )
    }

    @Test
    fun `repeated identical external create handoffs emit distinct delivery tokens`() {
        val navHandle = SavedStateHandle()

        navHandle.postPendingWorkspaceCreate(expandCustom = true)
        val first = requireNotNull(navHandle.pendingWorkspaceCreate().value)
        assertNull(first.forDomain)
        assertTrue(first.expandCustom)

        navHandle.postPendingWorkspaceCreate(expandCustom = true)
        val second = requireNotNull(navHandle.pendingWorkspaceCreate().value)
        assertNull(second.forDomain)
        assertTrue(second.expandCustom)
        assertNotEquals(first, second)
        assertNotEquals(first.delivery, second.delivery)

        navHandle.consumePendingWorkspaceCreate(first)
        assertEquals(second, navHandle.pendingWorkspaceCreate().value)

        navHandle.consumePendingWorkspaceCreate(second)
        assertNull(navHandle.pendingWorkspaceCreate().value)
    }
}
