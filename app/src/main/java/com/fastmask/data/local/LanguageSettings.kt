package com.fastmask.data.local

import android.content.Context
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.fastmask.domain.model.Language
import com.fastmask.domain.repository.LanguageSetting
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** The live per-app locale list, as BCP 47 tags joined by commas; empty = no per-app locale. */
interface AppLocales {
    suspend fun tags(): String

    suspend fun set(tags: String)
}

/** AppCompatDelegate-backed [AppLocales]; on API 33+ that is the system LocaleManager. */
object AppCompatAppLocales : AppLocales {
    // AppCompatDelegate touches live activities on < API 33, so it belongs on Main.
    override suspend fun tags(): String =
        withContext(Dispatchers.Main.immediate) {
            AppCompatDelegate.getApplicationLocales().toLanguageTags()
        }

    override suspend fun set(tags: String) =
        withContext(Dispatchers.Main.immediate) {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tags))
        }
}

/**
 * The in-app language.
 *
 * API 33+: the system per-app language (Settings > Apps > FastMask > Language) is the single
 * source of truth. [restore] never applies anything, [language] reads it live and [set] writes
 * through it. The DataStore value is only a mirror.
 * Below 33: there is no system setting, so DataStore is the source of truth and [restore]
 * re-applies it on every start.
 */
@Singleton
class LanguageSettings internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val sdkInt: Int,
    private val locales: AppLocales,
) : LanguageSetting {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        context.settingsDataStore,
        Build.VERSION.SDK_INT,
        AppCompatAppLocales,
    )

    private val languageKey = stringPreferencesKey("language_code")

    private val systemIsSourceOfTruth get() = sdkInt >= Build.VERSION_CODES.TIRAMISU

    /**
     * Below 33 follows DataStore. On 33+ it reads the system value each time DataStore emits
     * (collection start, own writes); a system change made while a collector is already running
     * shows up on [refresh].
     */
    override val language: Flow<Language?> =
        dataStore.data.map { preferences ->
            if (systemIsSourceOfTruth) currentSystemLanguage() else Language.fromCode(preferences[languageKey])
        }

    /** The language the picker should show right now. */
    suspend fun current(): Language? =
        if (systemIsSourceOfTruth) {
            currentSystemLanguage()
        } else {
            Language.fromCode(dataStore.data.first()[languageKey])
        }

    override suspend fun set(language: Language?) {
        val code = language?.code
        dataStore.edit { preferences ->
            if (code == null) preferences.remove(languageKey) else preferences[languageKey] = code
        }
        locales.set(code.orEmpty())
    }

    suspend fun restore() {
        if (systemIsSourceOfTruth) {
            mirrorSystemLanguage()
            return
        }
        val code = dataStore.data.map { it[languageKey] }.first() ?: return
        if (locales.tags() != code) locales.set(code)
    }

    /** Re-syncs the DataStore mirror with the system value (API 33+), which re-emits [language]. */
    suspend fun refresh() {
        if (systemIsSourceOfTruth) mirrorSystemLanguage()
    }

    private suspend fun currentSystemLanguage(): Language? = languageFromSystemTags(locales.tags())

    private suspend fun mirrorSystemLanguage() {
        val code = currentSystemLanguage()?.code
        dataStore.edit { preferences ->
            if (code == null) preferences.remove(languageKey) else preferences[languageKey] = code
        }
    }
}

/**
 * Maps the system's per-app locale list (first entry wins) to the closest supported [Language].
 * "pl-PL" -> POLISH, "zh-Hans-CN" / "zh-CN" -> CHINESE, "id" -> INDONESIAN. Empty, unsupported
 * and Traditional Chinese (zh-Hant, zh-TW, zh-HK, which the app has no strings for) -> null.
 */
internal fun languageFromSystemTags(tags: String?): Language? {
    val first = tags?.split(',')?.firstOrNull { it.isNotBlank() }?.trim() ?: return null
    val locale = Locale.forLanguageTag(first)
    // toLanguageTag, not .language: the JVM/ICU still reports "id" as legacy "in".
    val lang = locale.toLanguageTag().substringBefore('-').lowercase()
    if (lang.isEmpty() || lang == "und") return null
    if (lang == "zh") {
        val simplified =
            locale.script == "Hans" ||
                (locale.script.isEmpty() && locale.country in setOf("", "CN", "SG"))
        return if (simplified) Language.CHINESE else null
    }
    return Language.entries.firstOrNull { it.code.substringBefore('-') == lang && it != Language.CHINESE }
}
