package com.fastmask.ui.common

import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.RowMetadataField
import org.junit.Assert.assertEquals
import org.junit.Test

class RowMetadataSupportingFormatterTest {

    @Test
    fun enabledMaskOmitsStateLabelEvenWhenStateFieldIsSelected() {
        val result = formatRowMetadataSupporting(
            visibleRowMetadata = RowMetadataField.DEFAULT,
            domain = "acme.com",
            state = EmailState.ENABLED,
            stateLabel = "Enabled",
            timeText = "2h ago",
            note = "Shopping account",
        )

        assertEquals("acme.com · 2h ago · Shopping account", result)
    }

    @Test
    fun disabledMaskIncludesStateLabelOnlyWhenStateFieldIsSelected() {
        val withState = formatRowMetadataSupporting(
            visibleRowMetadata = RowMetadataField.DEFAULT,
            domain = "acme.com",
            state = EmailState.DISABLED,
            stateLabel = "Disabled",
            timeText = "2h ago",
            note = "Shopping account",
        )
        val withoutState = formatRowMetadataSupporting(
            visibleRowMetadata = RowMetadataField.DEFAULT - RowMetadataField.STATE,
            domain = "acme.com",
            state = EmailState.DISABLED,
            stateLabel = "Disabled",
            timeText = "2h ago",
            note = "Shopping account",
        )

        assertEquals("acme.com · Disabled · 2h ago · Shopping account", withState)
        assertEquals("acme.com · 2h ago · Shopping account", withoutState)
    }

    @Test
    fun pendingAndDeletedMasksIncludeStateLabelWhenSelected() {
        val pending = formatRowMetadataSupporting(
            visibleRowMetadata = setOf(RowMetadataField.STATE),
            domain = "acme.com",
            state = EmailState.PENDING,
            stateLabel = "Pending",
            timeText = "2h ago",
            note = "Shopping account",
        )
        val deleted = formatRowMetadataSupporting(
            visibleRowMetadata = setOf(RowMetadataField.STATE),
            domain = "acme.com",
            state = EmailState.DELETED,
            stateLabel = "Deleted",
            timeText = "2h ago",
            note = "Shopping account",
        )

        assertEquals("Pending", pending)
        assertEquals("Deleted", deleted)
    }

    @Test
    fun emptySelectionReturnsEmptyString() {
        val result = formatRowMetadataSupporting(
            visibleRowMetadata = emptySet(),
            domain = "acme.com",
            state = EmailState.DISABLED,
            stateLabel = "Disabled",
            timeText = "2h ago",
            note = "Shopping account",
        )

        assertEquals("", result)
    }

    @Test
    fun blankOrNullFieldsAreOmitted() {
        val result = formatRowMetadataSupporting(
            visibleRowMetadata = RowMetadataField.DEFAULT,
            domain = "   ",
            state = EmailState.DISABLED,
            stateLabel = "Disabled",
            timeText = null,
            note = "",
        )

        assertEquals("Disabled", result)
    }
}
