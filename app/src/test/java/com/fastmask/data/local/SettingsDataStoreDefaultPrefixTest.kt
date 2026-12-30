package com.fastmask.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.fastmask.domain.model.MaskPrefix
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
class SettingsDataStoreDefaultPrefixTest {

    private lateinit var context: Context
    private lateinit var store: SettingsDataStore

    @Before
    fun setUp() = runTest {
        context = ApplicationProvider.getApplicationContext()
        context.settingsDataStore.edit { it.clear() }
        store = SettingsDataStore(context)
    }

    @Test
    fun defaultsToEmptyString() = runTest {
        assertEquals("", store.defaultPrefix.first())
        assertEquals("", store.currentDefaultPrefix())
    }

    @Test
    fun persistsSanitizesAndBoundsDefaultPrefix() = runTest {
        store.setDefaultPrefix("My_Site-2026!@#")

        val reopened = SettingsDataStore(context)
        assertEquals("my_site2026", reopened.defaultPrefix.first())
        assertEquals("my_site2026", reopened.currentDefaultPrefix())

        val oversized = "A".repeat(MaskPrefix.MAX_LENGTH + 20)
        store.setDefaultPrefix(oversized)
        assertEquals("a".repeat(MaskPrefix.MAX_LENGTH), store.currentDefaultPrefix())
    }

    @Test
    fun sanitizesRawCorruptValueOnRead() = runTest {
        context.settingsDataStore.edit { prefs ->
            prefs[stringPreferencesKey("default_mask_prefix")] = "Bad-Prefix! " + "Z".repeat(80)
        }

        val expected = ("badprefix" + "z".repeat(80)).take(MaskPrefix.MAX_LENGTH)
        assertEquals(expected, store.defaultPrefix.first())
        assertEquals(expected, store.currentDefaultPrefix())
    }

    @Test
    fun clearingPersistsEmptyString() = runTest {
        store.setDefaultPrefix("mysite_")
        assertEquals("mysite_", store.currentDefaultPrefix())

        store.setDefaultPrefix("")
        assertEquals("", store.defaultPrefix.first())
        assertEquals("", store.currentDefaultPrefix())
    }
}
