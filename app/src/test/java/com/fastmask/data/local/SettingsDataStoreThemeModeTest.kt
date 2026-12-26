package com.fastmask.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.fastmask.domain.model.ThemeMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsDataStoreThemeModeTest {

    private lateinit var context: Context
    private lateinit var store: SettingsDataStore

    @Before
    fun setUp() = runTest {
        context = ApplicationProvider.getApplicationContext()
        context.settingsDataStore.edit { it.clear() }
        store = SettingsDataStore(context)
    }

    @Test
    fun defaultsToSystemThemeMode() = runTest {
        assertEquals(ThemeMode.SYSTEM, store.themeMode.first())
    }

    @Test
    fun persistsAndRestoresAllThemeModes() = runTest {
        for (mode in listOf(ThemeMode.DARK, ThemeMode.LIGHT, ThemeMode.SYSTEM)) {
            store.setThemeMode(mode)
            val reopened = SettingsDataStore(context)
            assertEquals(mode, reopened.themeMode.first())
        }
    }

    @Test
    fun fallsBackToSystemWhenStoredValueIsUnknown() = runTest {
        context.settingsDataStore.edit { prefs ->
            prefs[stringPreferencesKey("theme_mode")] = "CORRUPT_THEME_MODE"
        }

        assertEquals(ThemeMode.SYSTEM, store.themeMode.first())
    }

    @Test
    fun resolveDarkThemeMatchesModeAndSystemState() {
        assertTrue(ThemeMode.SYSTEM.resolveDarkTheme(systemInDarkTheme = true))
        assertFalse(ThemeMode.SYSTEM.resolveDarkTheme(systemInDarkTheme = false))
        assertFalse(ThemeMode.LIGHT.resolveDarkTheme(systemInDarkTheme = true))
        assertFalse(ThemeMode.LIGHT.resolveDarkTheme(systemInDarkTheme = false))
        assertTrue(ThemeMode.DARK.resolveDarkTheme(systemInDarkTheme = true))
        assertTrue(ThemeMode.DARK.resolveDarkTheme(systemInDarkTheme = false))
    }
}
