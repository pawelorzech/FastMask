package com.fastmask.data.local

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import com.fastmask.domain.model.RowMetadataField
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RowMetadataDataStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun createStore(): SettingsDataStore = SettingsDataStore(
        PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            produceFile = { File(temp.newFolder(), "settings.preferences_pb") },
        ),
    )

    @Test
    fun `unset preference defaults to all row metadata fields`() = runTest {
        val store = createStore()
        assertEquals(RowMetadataField.DEFAULT, store.visibleRowMetadata.first())
    }

    @Test
    fun `persists subset and explicit empty address-only selection`() = runTest {
        val store = createStore()

        val subset = setOf(RowMetadataField.DOMAIN, RowMetadataField.TIME)
        store.setVisibleRowMetadata(subset)
        assertEquals(subset, store.visibleRowMetadata.first())

        store.setVisibleRowMetadata(emptySet())
        assertEquals(emptySet<RowMetadataField>(), store.visibleRowMetadata.first())

        store.setVisibleRowMetadata(RowMetadataField.DEFAULT)
        assertEquals(RowMetadataField.DEFAULT, store.visibleRowMetadata.first())
    }
}
