package com.fastmask.data.local

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
// A plain Application: the real one registers the widget preview at start-up and saves its own fingerprint.
@Config(application = Application::class, sdk = [35])
class SettingsDataStoreWidgetTest {

    private lateinit var context: Context

    @Before
    fun setUp() = runTest {
        context = ApplicationProvider.getApplicationContext()
        context.settingsDataStore.edit { it.clear() }
    }

    @Test
    fun widgetAddressesAreOffUntilChosenAndTheChoicePersists() = runTest {
        assertFalse(SettingsDataStore(context).showAddresses.first())

        SettingsDataStore(context).setShowAddresses(true)

        assertTrue(SettingsDataStore(context).showAddresses.first())
    }

    @Test
    fun widgetPreviewFingerprintIsNullUntilSavedAndPersists() = runTest {
        assertNull(SettingsDataStore(context).widgetPreviewFingerprint())

        SettingsDataStore(context).setWidgetPreviewFingerprint("48|en-US")

        assertEquals("48|en-US", SettingsDataStore(context).widgetPreviewFingerprint())
    }
}
