package com.fastmask.data.local

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SettingsDataStoreSystemSearchTest {

    private lateinit var context: Context

    @Before
    fun setUp() = runTest {
        context = ApplicationProvider.getApplicationContext()
        context.settingsDataStore.edit { it.clear() }
    }

    @Test
    fun systemSearchDefaultsToFalseAndPersistsChanges() = runTest {
        val store = SettingsDataStore(context)
        assertFalse(store.enabled.first())

        store.setEnabled(true)
        assertTrue(store.enabled.first())

        store.setEnabled(false)
        assertFalse(store.enabled.first())
    }
}
