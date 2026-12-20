package com.fastmask.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.MaskSortField
import com.fastmask.domain.model.SortDirection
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
class SettingsDataStoreSortTest {

    private lateinit var context: Context
    private lateinit var store: SettingsDataStore

    @Before
    fun setUp() = runTest {
        context = ApplicationProvider.getApplicationContext()
        context.settingsDataStore.edit { it.clear() }
        store = SettingsDataStore(context)
    }

    @Test
    fun defaultsToLastActivityDescendingWhenUnset() = runTest {
        assertEquals(MaskSort.DEFAULT, store.sort.first())
    }

    @Test
    fun persistsAndRestoresSortCriterionAndDirection() = runTest {
        val chosen = MaskSort(MaskSortField.CREATED_AT, SortDirection.ASCENDING)
        store.setSort(chosen)

        val reopened = SettingsDataStore(context)
        assertEquals(chosen, reopened.sort.first())
    }

    @Test
    fun fallsBackToDefaultWhenStoredValuesAreCorrupt() = runTest {
        context.settingsDataStore.edit { prefs ->
            prefs[stringPreferencesKey("mask_sort_field")] = "INVALID_FIELD"
            prefs[stringPreferencesKey("mask_sort_direction")] = "SIDEWAYS"
        }

        assertEquals(MaskSort.DEFAULT, store.sort.first())
    }
}
