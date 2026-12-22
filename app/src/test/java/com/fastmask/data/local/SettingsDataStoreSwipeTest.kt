package com.fastmask.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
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
    fun defaultsToToggleStateStartToEndAndArchiveEndToStart() = runTest {
        assertEquals(SwipeAction.TOGGLE_STATE, store.swipeStartToEnd.first())
        assertEquals(SwipeAction.ARCHIVE, store.swipeEndToStart.first())
    }

    @Test
    fun persistsAndRestoresConfiguredSwipeDirections() = runTest {
        store.setSwipeStartToEnd(SwipeAction.PIN_UNPIN)
        store.setSwipeEndToStart(SwipeAction.NONE)

        val reopened = SettingsDataStore(context)
        assertEquals(SwipeAction.PIN_UNPIN, reopened.swipeStartToEnd.first())
        assertEquals(SwipeAction.NONE, reopened.swipeEndToStart.first())
    }

    @Test
    fun fallsBackToSafeDefaultsWhenStoredValuesAreCorrupt() = runTest {
        context.settingsDataStore.edit { prefs ->
            prefs[stringPreferencesKey("swipe_start_to_end")] = "CORRUPT_VALUE"
            prefs[stringPreferencesKey("swipe_end_to_start")] = "UNKNOWN_ACTION"
        }

        assertEquals(SwipeAction.DEFAULT_START_TO_END, store.swipeStartToEnd.first())
        assertEquals(SwipeAction.DEFAULT_END_TO_START, store.swipeEndToStart.first())
    }
}
