package com.fastmask.ui.workspace

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaneBusyTest {

    @Test
    fun `a running rotation keeps the workspace busy whatever the pane shows`() {
        assertTrue(isPaneBusy(WorkspaceDetailPane.None, createIsLoading = false, detailIsRotating = true))
        assertFalse(isPaneBusy(WorkspaceDetailPane.None, createIsLoading = true, detailIsRotating = false))
    }
}
