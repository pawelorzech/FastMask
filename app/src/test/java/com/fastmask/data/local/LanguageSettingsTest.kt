package com.fastmask.data.local

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.fastmask.domain.model.Language
import com.fastmask.testutil.FakePreferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanguageSettingsTest {
    private val key = stringPreferencesKey("language_code")

    private class FakeLocales(
        var current: String = "",
    ) : AppLocales {
        val setCalls = mutableListOf<String>()

        override suspend fun tags() = current

        override suspend fun set(tags: String) {
            setCalls += tags
            current = tags
        }
    }

    private fun stored(store: FakePreferencesDataStore): String? = runBlocking { store.data.first()[key] }

    private fun store(code: String?): FakePreferencesDataStore {
        val s = FakePreferencesDataStore()
        if (code != null) runBlocking { s.edit { it[key] = code } }
        return s
    }

    @Test
    fun `api 33 restore does not overwrite the system language`() =
        runBlocking {
            val locales = FakeLocales("de")
            val settings = LanguageSettings(store("pl"), 33, locales)
            settings.restore()
            assertEquals(emptyList<String>(), locales.setCalls)
            assertEquals("de", locales.current)
        }

    @Test
    fun `api 33 restore mirrors the system value into the store`() =
        runBlocking {
            val ds = store("pl")
            LanguageSettings(ds, 34, FakeLocales("de-DE")).restore()
            assertEquals("de", stored(ds))
            val cleared = store("pl")
            LanguageSettings(cleared, 34, FakeLocales("")).restore()
            assertNull(stored(cleared))
        }

    @Test
    fun `api 33 language reads the system value, not the store`() =
        runBlocking {
            val settings = LanguageSettings(store("pl"), 33, FakeLocales("zh-Hans-CN"))
            assertEquals(Language.CHINESE, settings.language.first())
            assertEquals(Language.CHINESE, settings.current())
        }

    @Test
    fun `api 33 set writes through the system and mirrors`() =
        runBlocking {
            val ds = store(null)
            val locales = FakeLocales()
            val settings = LanguageSettings(ds, 33, locales)
            settings.set(Language.FRENCH)
            assertEquals(listOf("fr"), locales.setCalls)
            assertEquals("fr", stored(ds))
            settings.set(null)
            assertEquals("", locales.current)
            assertNull(stored(ds))
        }

    @Test
    fun `below 33 restore applies the stored language`() =
        runBlocking {
            val locales = FakeLocales("de")
            LanguageSettings(store("pl"), 32, locales).restore()
            assertEquals(listOf("pl"), locales.setCalls)
        }

    @Test
    fun `below 33 restore with nothing stored leaves locales alone`() =
        runBlocking {
            val locales = FakeLocales("de")
            LanguageSettings(store(null), 32, locales).restore()
            assertEquals(emptyList<String>(), locales.setCalls)
        }

    @Test
    fun `below 33 language follows the store`() =
        runBlocking {
            val settings = LanguageSettings(store("pl"), 31, FakeLocales("de"))
            assertEquals(Language.POLISH, settings.language.first())
            assertEquals(Language.POLISH, settings.current())
        }

    @Test
    fun `system tags map to the closest supported language`() {
        assertEquals(Language.POLISH, languageFromSystemTags("pl-PL"))
        assertEquals(Language.POLISH, languageFromSystemTags("pl"))
        assertEquals(Language.CHINESE, languageFromSystemTags("zh-Hans-CN"))
        assertEquals(Language.CHINESE, languageFromSystemTags("zh-CN"))
        assertEquals(Language.CHINESE, languageFromSystemTags("zh"))
        assertEquals(Language.INDONESIAN, languageFromSystemTags("id-ID"))
        assertEquals(Language.PORTUGUESE, languageFromSystemTags("pt-BR,en"))
        assertEquals(Language.ENGLISH, languageFromSystemTags("en-GB"))
    }

    @Test
    fun `unsupported, traditional chinese and empty map to system default`() {
        assertNull(languageFromSystemTags(""))
        assertNull(languageFromSystemTags(null))
        assertNull(languageFromSystemTags("zh-Hant-TW"))
        assertNull(languageFromSystemTags("zh-TW"))
        assertNull(languageFromSystemTags("sv-SE"))
    }
}
