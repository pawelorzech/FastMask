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
import com.fastmask.domain.model.MaskPrefix
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.RowMetadataField
import com.fastmask.domain.model.RowTapAction
import com.fastmask.domain.model.SwipeAction
import com.fastmask.domain.model.ThemeMode
import com.fastmask.domain.model.WatchInterval
import com.fastmask.domain.repository.AccentSetting
import com.fastmask.domain.repository.ConfirmDisableSetting
import com.fastmask.domain.repository.DefaultPrefixSetting
import com.fastmask.domain.repository.MaskSortSetting
import com.fastmask.domain.repository.NotificationPromptSetting
import com.fastmask.domain.repository.RowMetadataSetting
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

data class SettingsBackupSnapshot(
    val accent: Accent,
    val themeMode: ThemeMode,
    val sort: MaskSort,
    val rowTapAction: RowTapAction,
    val swipeStartToEnd: SwipeAction,
    val swipeEndToStart: SwipeAction,
    val widgetShowAddresses: Boolean,
    val watchCheckInterval: WatchInterval,
    val confirmBeforeDisable: Boolean = false,
    val defaultPrefix: String = "",
    val visibleRowMetadata: Set<RowMetadataField> = RowMetadataField.DEFAULT,
)

@Singleton
class SettingsDataStore internal constructor(
    private val dataStore: DataStore<Preferences>,
) : NotificationPromptSetting, AccentSetting, ThemeModeSetting, MaskSortSetting, WidgetSetting, WidgetPreviewStore, SwipeActionSetting, WatchSettings, ConfirmDisableSetting, DefaultPrefixSetting, RowMetadataSetting {

    @Inject
    constructor(@ApplicationContext context: Context) : this(context.settingsDataStore)

    private val accentKey = stringPreferencesKey("accent")

    override val accent: Flow<Accent> = dataStore.data
        .map { preferences -> Accent.fromName(preferences[accentKey]) }
        .distinctUntilChanged()

    override suspend fun setAccent(accent: Accent) {
        dataStore.edit { preferences ->
            preferences[accentKey] = accent.name
        }
    }

    private val themeModeKey = stringPreferencesKey("theme_mode")

    override val themeMode: Flow<ThemeMode> = dataStore.data
        .map { preferences -> ThemeMode.fromName(preferences[themeModeKey]) }
        .distinctUntilChanged()

    override suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { preferences ->
            preferences[themeModeKey] = mode.name
        }
    }

    private val sortFieldKey = stringPreferencesKey("mask_sort_field")
    private val sortDirectionKey = stringPreferencesKey("mask_sort_direction")

    override val sort: Flow<MaskSort> = dataStore.data
        .map { preferences ->
            MaskSort.fromStored(
                fieldName = preferences[sortFieldKey],
                directionName = preferences[sortDirectionKey],
            )
        }
        .distinctUntilChanged()

    override suspend fun setSort(sort: MaskSort) {
        dataStore.edit { preferences ->
            preferences[sortFieldKey] = sort.field.name
            preferences[sortDirectionKey] = sort.direction.name
        }
    }

    private val rowTapActionKey = stringPreferencesKey("row_tap_action")
    private val swipeStartToEndKey = stringPreferencesKey("swipe_start_to_end")
    private val swipeEndToStartKey = stringPreferencesKey("swipe_end_to_start")

    override val rowTapAction: Flow<RowTapAction> = dataStore.data
        .map { preferences -> RowTapAction.fromName(preferences[rowTapActionKey]) }
        .distinctUntilChanged()

    override val swipeStartToEnd: Flow<SwipeAction> = dataStore.data
        .map { preferences ->
            SwipeAction.fromName(preferences[swipeStartToEndKey], SwipeAction.DEFAULT_START_TO_END)
        }
        .distinctUntilChanged()

    override val swipeEndToStart: Flow<SwipeAction> = dataStore.data
        .map { preferences ->
            SwipeAction.fromName(preferences[swipeEndToStartKey], SwipeAction.DEFAULT_END_TO_START)
        }
        .distinctUntilChanged()

    override suspend fun setRowTapAction(action: RowTapAction) {
        dataStore.edit { preferences ->
            preferences[rowTapActionKey] = action.name
        }
    }

    override suspend fun setSwipeStartToEnd(action: SwipeAction) {
        dataStore.edit { preferences ->
            preferences[swipeStartToEndKey] = action.name
        }
    }

    override suspend fun setSwipeEndToStart(action: SwipeAction) {
        dataStore.edit { preferences ->
            preferences[swipeEndToStartKey] = action.name
        }
    }

    private val confirmBeforeDisableKey = booleanPreferencesKey("confirm_before_disable")

    override val confirmBeforeDisable: Flow<Boolean> = dataStore.data
        .map { preferences -> preferences[confirmBeforeDisableKey] ?: false }
        .distinctUntilChanged()

    override suspend fun setConfirmBeforeDisable(confirm: Boolean) {
        dataStore.edit { preferences ->
            preferences[confirmBeforeDisableKey] = confirm
        }
    }

    private val widgetShowAddressesKey = booleanPreferencesKey("widget_show_addresses")

    // "Never set" (also after a corrupt file or a read error) is off: the hidden side.
    override val showAddresses: Flow<Boolean> = dataStore.data
        .map { preferences -> preferences[widgetShowAddressesKey] ?: false }
        .retryWhen { cause, _ ->
            if (cause !is IOException) return@retryWhen false
            emit(false)
            delay(READ_RETRY_MS)
            true
        }
        .distinctUntilChanged()

    override suspend fun setShowAddresses(show: Boolean) {
        dataStore.edit { preferences ->
            preferences[widgetShowAddressesKey] = show
        }
    }

    private val widgetPreviewFingerprintKey = stringPreferencesKey("widget_preview_fingerprint")

    override suspend fun widgetPreviewFingerprint(): String? =
        dataStore.data.first()[widgetPreviewFingerprintKey]

    override suspend fun setWidgetPreviewFingerprint(fingerprint: String) {
        dataStore.edit { preferences ->
            preferences[widgetPreviewFingerprintKey] = fingerprint
        }
    }

    private val notificationPromptShownKey = booleanPreferencesKey("notification_prompt_shown")
    private val notificationRationaleDismissedKey = booleanPreferencesKey("notification_rationale_dismissed")
    private val quickMaskUsedKey = booleanPreferencesKey("quick_mask_used")

    override val quickMaskUsed: Flow<Boolean> = dataStore.data
        .map { preferences -> preferences[quickMaskUsedKey] ?: false }
        .distinctUntilChanged()

    // A second `launch()` on a permanently denied permission returns instantly
    // with no dialog, so the app must ask only once.
    override suspend fun notificationPromptShown(): Boolean =
        dataStore.data.first()[notificationPromptShownKey] ?: false

    override suspend fun setNotificationPromptShown(shown: Boolean) {
        dataStore.edit { preferences ->
            preferences[notificationPromptShownKey] = shown
        }
    }

    override suspend fun notificationRationaleDismissed(): Boolean =
        dataStore.data.first()[notificationRationaleDismissedKey] ?: false

    override suspend fun setNotificationRationaleDismissed(dismissed: Boolean) {
        dataStore.edit { preferences ->
            preferences[notificationRationaleDismissedKey] = dismissed
        }
    }

    override suspend fun quickMaskUsed(): Boolean =
        dataStore.data.first()[quickMaskUsedKey] ?: false

    override suspend fun setQuickMaskUsed(used: Boolean) {
        dataStore.edit { preferences ->
            preferences[quickMaskUsedKey] = used
        }
    }

    private val watchCheckIntervalKey = stringPreferencesKey("watch_check_interval")

    override val checkInterval: Flow<WatchInterval> = dataStore.data
        .map { preferences -> WatchInterval.fromName(preferences[watchCheckIntervalKey]) }
        .distinctUntilChanged()

    override suspend fun currentCheckInterval(): WatchInterval =
        WatchInterval.fromName(dataStore.data.first()[watchCheckIntervalKey])

    override suspend fun setCheckInterval(interval: WatchInterval) {
        dataStore.edit { preferences ->
            preferences[watchCheckIntervalKey] = interval.name
        }
    }

    private val defaultMaskPrefixKey = stringPreferencesKey("default_mask_prefix")

    private fun sanitizeDefaultPrefix(raw: String?): String =
        raw?.let { MaskPrefix.sanitize(it).take(MaskPrefix.MAX_LENGTH) }.orEmpty()

    override val defaultPrefix: Flow<String> = dataStore.data
        .map { preferences -> sanitizeDefaultPrefix(preferences[defaultMaskPrefixKey]) }
        .distinctUntilChanged()

    override suspend fun currentDefaultPrefix(): String =
        sanitizeDefaultPrefix(dataStore.data.first()[defaultMaskPrefixKey])

    override suspend fun setDefaultPrefix(prefix: String) {
        val sanitized = sanitizeDefaultPrefix(prefix)
        dataStore.edit { preferences ->
            preferences[defaultMaskPrefixKey] = sanitized
        }
    }

    private val rowMetadataFieldsKey = stringPreferencesKey("row_metadata_fields")

    override val visibleRowMetadata: Flow<Set<RowMetadataField>> = dataStore.data
        .map { preferences -> RowMetadataField.fromStored(preferences[rowMetadataFieldsKey]) }
        .distinctUntilChanged()

    override suspend fun setVisibleRowMetadata(fields: Set<RowMetadataField>) {
        val encoded = RowMetadataField.encode(fields)
        dataStore.edit { preferences ->
            preferences[rowMetadataFieldsKey] = encoded
        }
    }

    suspend fun readBackupSnapshot(): SettingsBackupSnapshot {
        val preferences = dataStore.data.first()
        return SettingsBackupSnapshot(
            accent = Accent.fromName(preferences[accentKey]),
            themeMode = ThemeMode.fromName(preferences[themeModeKey]),
            sort = MaskSort.fromStored(
                fieldName = preferences[sortFieldKey],
                directionName = preferences[sortDirectionKey],
            ),
            rowTapAction = RowTapAction.fromName(preferences[rowTapActionKey]),
            swipeStartToEnd = SwipeAction.fromName(
                preferences[swipeStartToEndKey],
                SwipeAction.DEFAULT_START_TO_END,
            ),
            swipeEndToStart = SwipeAction.fromName(
                preferences[swipeEndToStartKey],
                SwipeAction.DEFAULT_END_TO_START,
            ),
            widgetShowAddresses = preferences[widgetShowAddressesKey] ?: false,
            watchCheckInterval = WatchInterval.fromName(preferences[watchCheckIntervalKey]),
            confirmBeforeDisable = preferences[confirmBeforeDisableKey] ?: false,
            defaultPrefix = sanitizeDefaultPrefix(preferences[defaultMaskPrefixKey]),
            visibleRowMetadata = RowMetadataField.fromStored(preferences[rowMetadataFieldsKey]),
        )
    }

    suspend fun applyBackupSnapshot(
        accent: Accent,
        sort: MaskSort,
        swipeStartToEnd: SwipeAction,
        swipeEndToStart: SwipeAction,
        watchCheckInterval: WatchInterval,
        widgetShowAddresses: Boolean? = null,
        themeMode: ThemeMode? = null,
        rowTapAction: RowTapAction? = null,
        confirmBeforeDisable: Boolean? = null,
        defaultPrefix: String? = null,
        visibleRowMetadata: Set<RowMetadataField>? = null,
    ) {
        dataStore.edit { preferences ->
            preferences[accentKey] = accent.name
            if (themeMode != null) {
                preferences[themeModeKey] = themeMode.name
            }
            preferences[sortFieldKey] = sort.field.name
            preferences[sortDirectionKey] = sort.direction.name
            if (rowTapAction != null) {
                preferences[rowTapActionKey] = rowTapAction.name
            }
            preferences[swipeStartToEndKey] = swipeStartToEnd.name
            preferences[swipeEndToStartKey] = swipeEndToStart.name
            preferences[watchCheckIntervalKey] = watchCheckInterval.name
            if (widgetShowAddresses != null) {
                preferences[widgetShowAddressesKey] = widgetShowAddresses
            }
            if (confirmBeforeDisable != null) {
                preferences[confirmBeforeDisableKey] = confirmBeforeDisable
            }
            if (defaultPrefix != null) {
                preferences[defaultMaskPrefixKey] = sanitizeDefaultPrefix(defaultPrefix)
            }
            if (visibleRowMetadata != null) {
                preferences[rowMetadataFieldsKey] = RowMetadataField.encode(visibleRowMetadata)
            }
        }
    }
}
