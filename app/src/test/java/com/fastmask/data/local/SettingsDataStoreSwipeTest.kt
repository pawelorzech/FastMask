package com.fastmask.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.fastmask.domain.model.RowTapAction
import com.fastmask.domain.model.SwipeAction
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
class SettingsDataStoreSwipeTest {

    private lateinit var context: Context
    private lateinit var store: SettingsDataStore

    @Before
    fun setUp() = runTest {
        context = ApplicationProvider.getApplicationContext()
        context.settingsDataStore.edit { it.clear() }
        store = SettingsDataStore(context)
    }

    @Test
    fun defaultsToOpenDetailsRowTapAndToggleStateArchiveSwipes() = runTest {
        assertEquals(RowTapAction.OPEN_DETAILS, store.rowTapAction.first())
        assertEquals(SwipeAction.TOGGLE_STATE, store.swipeStartToEnd.first())
        assertEquals(SwipeAction.ARCHIVE, store.swipeEndToStart.first())
    }

    @Test
    fun persistsAndRestoresConfiguredRowTapAndSwipeDirections() = runTest {
        store.setRowTapAction(RowTapAction.COPY_EMAIL)
        store.setSwipeStartToEnd(SwipeAction.COPY)
        store.setSwipeEndToStart(SwipeAction.NONE)

        val reopened = SettingsDataStore(context)
        assertEquals(RowTapAction.COPY_EMAIL, reopened.rowTapAction.first())
        assertEquals(SwipeAction.COPY, reopened.swipeStartToEnd.first())
        assertEquals(SwipeAction.NONE, reopened.swipeEndToStart.first())
    }

    @Test
    fun existingUserUpgradeWithoutRowTapKeyPreservesOpenDetails() = runTest {
        context.settingsDataStore.edit { prefs ->
            prefs[stringPreferencesKey("accent")] = "BLUE"
            prefs[stringPreferencesKey("swipe_start_to_end")] = SwipeAction.PIN_UNPIN.name
            prefs[stringPreferencesKey("swipe_end_to_start")] = SwipeAction.ARCHIVE.name
        }

        val upgraded = SettingsDataStore(context)
        assertEquals(RowTapAction.OPEN_DETAILS, upgraded.rowTapAction.first())
        assertEquals(SwipeAction.PIN_UNPIN, upgraded.swipeStartToEnd.first())
        assertEquals(SwipeAction.ARCHIVE, upgraded.swipeEndToStart.first())
    }

    @Test
    fun fallsBackToSafeDefaultsWhenStoredValuesAreCorrupt() = runTest {
        context.settingsDataStore.edit { prefs ->
            prefs[stringPreferencesKey("row_tap_action")] = "UNKNOWN_TAP_ACTION"
            prefs[stringPreferencesKey("swipe_start_to_end")] = "CORRUPT_VALUE"
            prefs[stringPreferencesKey("swipe_end_to_start")] = "UNKNOWN_ACTION"
        }

        assertEquals(RowTapAction.OPEN_DETAILS, store.rowTapAction.first())
        assertEquals(SwipeAction.DEFAULT_START_TO_END, store.swipeStartToEnd.first())
        assertEquals(SwipeAction.DEFAULT_END_TO_START, store.swipeEndToStart.first())
    }
}
