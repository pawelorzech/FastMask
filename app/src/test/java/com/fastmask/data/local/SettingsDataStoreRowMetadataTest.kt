package com.fastmask.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.fastmask.domain.model.RowMetadataField
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsDataStoreRowMetadataTest {

    private lateinit var context: Context
    private lateinit var store: SettingsDataStore

    @Before
    fun setUp() = runTest {
        context = ApplicationProvider.getApplicationContext()
        context.settingsDataStore.edit { it.clear() }
        store = SettingsDataStore(context)
    }

    @Test
    fun defaultsToAllRowMetadataFieldsWhenUnset() = runTest {
        assertEquals(RowMetadataField.DEFAULT, store.visibleRowMetadata.first())
    }

    @Test
    fun persistsSubsetsAndExplicitEmptySelectionAcrossReopen() = runTest {
        val subset = setOf(RowMetadataField.DOMAIN, RowMetadataField.TIME)
        store.setVisibleRowMetadata(subset)
        assertEquals(subset, SettingsDataStore(context).visibleRowMetadata.first())

        store.setVisibleRowMetadata(emptySet())
        assertEquals(emptySet<RowMetadataField>(), SettingsDataStore(context).visibleRowMetadata.first())
    }

    @Test
    fun fallsBackToDefaultWhenStoredValueIsCorrupt() = runTest {
        context.settingsDataStore.edit { prefs ->
            prefs[stringPreferencesKey("row_metadata_fields")] = "CORRUPT_METADATA"
        }
        assertEquals(RowMetadataField.DEFAULT, store.visibleRowMetadata.first())
    }
}
