package com.fastmask.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.fastmask.domain.model.Accent
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.RowTapAction
import com.fastmask.domain.model.SwipeAction
import com.fastmask.domain.model.ThemeMode
import com.fastmask.domain.model.WatchInterval
import com.fastmask.domain.repository.AccentSetting
import com.fastmask.domain.repository.MaskSortSetting
import com.fastmask.domain.repository.NotificationPromptSetting
import com.fastmask.domain.repository.SwipeActionSetting
import com.fastmask.domain.repository.ThemeModeSetting
import com.fastmask.domain.repository.WatchSettings
import com.fastmask.domain.repository.WidgetPreviewStore
import com.fastmask.domain.repository.WidgetSetting
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A corrupt preferences file is unreadable for good once it happens (interrupted
 * write, full disk), and every read then throws. The handler trades the stored
 * settings for an app that still starts. It resets to "never set", so only keys
 * where that is safe may live here. Nothing whose default is the permissive side
 * belongs in this file.
 */
val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

private const val READ_RETRY_MS = 5_000L

@Singleton
class SettingsDataStore @Inject constructor(
    @ApplicationContext private val context: Context
) : NotificationPromptSetting, AccentSetting, ThemeModeSetting, MaskSortSetting, WidgetSetting, WidgetPreviewStore, SwipeActionSetting, WatchSettings {

    private val accentKey = stringPreferencesKey("accent")

    override val accent: Flow<Accent> = context.settingsDataStore.data.map { preferences ->
        Accent.fromName(preferences[accentKey])
    }

    override suspend fun setAccent(accent: Accent) {
        context.settingsDataStore.edit { preferences ->
            preferences[accentKey] = accent.name
        }
    }

    private val themeModeKey = stringPreferencesKey("theme_mode")

    override val themeMode: Flow<ThemeMode> = context.settingsDataStore.data
        .map { preferences -> ThemeMode.fromName(preferences[themeModeKey]) }
        .distinctUntilChanged()

    override suspend fun setThemeMode(mode: ThemeMode) {
        context.settingsDataStore.edit { preferences ->
            preferences[themeModeKey] = mode.name
        }
    }

    private val sortFieldKey = stringPreferencesKey("mask_sort_field")
    private val sortDirectionKey = stringPreferencesKey("mask_sort_direction")

    override val sort: Flow<MaskSort> = context.settingsDataStore.data.map { preferences ->
        MaskSort.fromStored(
            fieldName = preferences[sortFieldKey],
            directionName = preferences[sortDirectionKey],
        )
    }

    override suspend fun setSort(sort: MaskSort) {
        context.settingsDataStore.edit { preferences ->
            preferences[sortFieldKey] = sort.field.name
            preferences[sortDirectionKey] = sort.direction.name
        }
    }

    private val rowTapActionKey = stringPreferencesKey("row_tap_action")
    private val swipeStartToEndKey = stringPreferencesKey("swipe_start_to_end")
    private val swipeEndToStartKey = stringPreferencesKey("swipe_end_to_start")

    override val rowTapAction: Flow<RowTapAction> = context.settingsDataStore.data
        .map { preferences -> RowTapAction.fromName(preferences[rowTapActionKey]) }
        .distinctUntilChanged()

    override val swipeStartToEnd: Flow<SwipeAction> = context.settingsDataStore.data
        .map { preferences ->
            SwipeAction.fromName(preferences[swipeStartToEndKey], SwipeAction.DEFAULT_START_TO_END)
        }
        .distinctUntilChanged()

    override val swipeEndToStart: Flow<SwipeAction> = context.settingsDataStore.data
        .map { preferences ->
            SwipeAction.fromName(preferences[swipeEndToStartKey], SwipeAction.DEFAULT_END_TO_START)
        }
        .distinctUntilChanged()

    override suspend fun setRowTapAction(action: RowTapAction) {
        context.settingsDataStore.edit { preferences ->
            preferences[rowTapActionKey] = action.name
        }
    }

    override suspend fun setSwipeStartToEnd(action: SwipeAction) {
        context.settingsDataStore.edit { preferences ->
            preferences[swipeStartToEndKey] = action.name
        }
    }

    override suspend fun setSwipeEndToStart(action: SwipeAction) {
        context.settingsDataStore.edit { preferences ->
            preferences[swipeEndToStartKey] = action.name
        }
    }

    private val widgetShowAddressesKey = booleanPreferencesKey("widget_show_addresses")

    // "Never set" (also after a corrupt file or a read error) is off: the hidden side.
    override val showAddresses: Flow<Boolean> = context.settingsDataStore.data
        .map { preferences -> preferences[widgetShowAddressesKey] ?: false }
        .retryWhen { cause, _ ->
            if (cause !is IOException) return@retryWhen false
            emit(false)
            delay(READ_RETRY_MS)
            true
        }
        .distinctUntilChanged()

    override suspend fun setShowAddresses(show: Boolean) {
        context.settingsDataStore.edit { preferences ->
            preferences[widgetShowAddressesKey] = show
        }
    }

    private val widgetPreviewFingerprintKey = stringPreferencesKey("widget_preview_fingerprint")

    override suspend fun widgetPreviewFingerprint(): String? =
        context.settingsDataStore.data.first()[widgetPreviewFingerprintKey]

    override suspend fun setWidgetPreviewFingerprint(fingerprint: String) {
        context.settingsDataStore.edit { preferences ->
            preferences[widgetPreviewFingerprintKey] = fingerprint
        }
    }

    private val notificationPromptShownKey = booleanPreferencesKey("notification_prompt_shown")
    private val notificationRationaleDismissedKey = booleanPreferencesKey("notification_rationale_dismissed")
    private val quickMaskUsedKey = booleanPreferencesKey("quick_mask_used")

    override val quickMaskUsed: Flow<Boolean> = context.settingsDataStore.data.map { preferences ->
        preferences[quickMaskUsedKey] ?: false
    }

    // A second `launch()` on a permanently denied permission returns instantly
    // with no dialog, so the app must ask only once.
    override suspend fun notificationPromptShown(): Boolean =
        context.settingsDataStore.data.first()[notificationPromptShownKey] ?: false

    override suspend fun setNotificationPromptShown(shown: Boolean) {
        context.settingsDataStore.edit { preferences ->
            preferences[notificationPromptShownKey] = shown
        }
    }

    override suspend fun notificationRationaleDismissed(): Boolean =
        context.settingsDataStore.data.first()[notificationRationaleDismissedKey] ?: false

    override suspend fun setNotificationRationaleDismissed(dismissed: Boolean) {
        context.settingsDataStore.edit { preferences ->
            preferences[notificationRationaleDismissedKey] = dismissed
        }
    }

    override suspend fun quickMaskUsed(): Boolean =
        context.settingsDataStore.data.first()[quickMaskUsedKey] ?: false

    override suspend fun setQuickMaskUsed(used: Boolean) {
        context.settingsDataStore.edit { preferences ->
            preferences[quickMaskUsedKey] = used
        }
    }

    private val watchCheckIntervalKey = stringPreferencesKey("watch_check_interval")

    override val checkInterval: Flow<WatchInterval> = context.settingsDataStore.data
        .map { preferences -> WatchInterval.fromName(preferences[watchCheckIntervalKey]) }
        .distinctUntilChanged()

    override suspend fun currentCheckInterval(): WatchInterval =
        WatchInterval.fromName(context.settingsDataStore.data.first()[watchCheckIntervalKey])

    override suspend fun setCheckInterval(interval: WatchInterval) {
        context.settingsDataStore.edit { preferences ->
            preferences[watchCheckIntervalKey] = interval.name
        }
    }
}
