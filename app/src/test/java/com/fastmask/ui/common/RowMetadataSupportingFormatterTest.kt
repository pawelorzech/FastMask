package com.fastmask.ui.common

import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.RowMetadataField
import org.junit.Assert.assertEquals
import org.junit.Test

class RowMetadataSupportingFormatterTest {

    @Test
    fun enabledStateOmitsStatusAcrossSubsets() {
        assertEquals(
            "acme.com · 2h ago · Shopping",
            formatRowMetadataSupporting(
                visibleRowMetadata = RowMetadataField.DEFAULT,
                domain = "acme.com",
                state = EmailState.ENABLED,
                stateLabel = "Enabled",
                timeText = "2h ago",
                note = "Shopping",
            ),
        )
        assertEquals(
            "",
            formatRowMetadataSupporting(
                visibleRowMetadata = setOf(RowMetadataField.STATE),
                domain = "acme.com",
                state = EmailState.ENABLED,
                stateLabel = "Enabled",
                timeText = "2h ago",
                note = "Shopping",
            ),
        )
    }

    @Test
    fun nonEnabledStatesIncludeStatusWhenSelected() {
        for (state in listOf(EmailState.DISABLED, EmailState.PENDING, EmailState.DELETED)) {
            val label = state.name.lowercase().replaceFirstChar { it.uppercase() }
            assertEquals(
                "acme.com · $label · 2h ago · Shopping",
                formatRowMetadataSupporting(
                    visibleRowMetadata = RowMetadataField.DEFAULT,
                    domain = "acme.com",
                    state = state,
                    stateLabel = label,
                    timeText = "2h ago",
                    note = "Shopping",
                ),
            )
            assertEquals(
                label,
                formatRowMetadataSupporting(
                    visibleRowMetadata = setOf(RowMetadataField.STATE),
                    domain = "acme.com",
                    state = state,
                    stateLabel = label,
                    timeText = "2h ago",
                    note = "Shopping",
                ),
            )
            assertEquals(
                "acme.com · Shopping",
                formatRowMetadataSupporting(
                    visibleRowMetadata = setOf(RowMetadataField.DOMAIN, RowMetadataField.NOTE),
                    domain = "acme.com",
                    state = state,
                    stateLabel = label,
                    timeText = "2h ago",
                    note = "Shopping",
                ),
            )
            assertEquals(
                "",
                formatRowMetadataSupporting(
                    visibleRowMetadata = emptySet(),
                    domain = "acme.com",
                    state = state,
                    stateLabel = label,
                    timeText = "2h ago",
                    note = "Shopping",
                ),
            )
        }
    }
}
