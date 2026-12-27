package com.fastmask.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.fastmask.domain.model.AutoBackupConfig
import com.fastmask.domain.model.AutoBackupFailureReason
import com.fastmask.domain.model.AutoBackupFrequency
import com.fastmask.domain.model.AutoBackupRetention
import com.fastmask.domain.repository.AutoBackupPassphraseStore
import com.fastmask.domain.repository.AutoBackupSettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

private val Context.autoBackupDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "auto_backup_settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * Persists non-secret automatic backup configuration and status metadata.
 *
 * Passphrases are NEVER stored here; they live exclusively in [AutoBackupPassphraseStore].
 */
@Singleton
class AutoBackupSettingsStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val passphraseStore: AutoBackupPassphraseStore,
) : AutoBackupSettingsRepository {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        passphraseStore: AutoBackupPassphraseStore,
    ) : this(context.autoBackupDataStore, passphraseStore)

    private val enabledKey = booleanPreferencesKey("auto_backup_enabled")
    private val folderUriKey = stringPreferencesKey("auto_backup_folder_uri")
    private val folderDisplayNameKey = stringPreferencesKey("auto_backup_folder_display_name")
    private val frequencyKey = stringPreferencesKey("auto_backup_frequency")
    private val retentionKey = stringPreferencesKey("auto_backup_retention")
    private val lastBackupEpochMsKey = longPreferencesKey("auto_backup_last_epoch_ms")
    private val lastBackupPinnedCountKey = intPreferencesKey("auto_backup_last_pinned_count")
    private val lastBackupWatchedCountKey = intPreferencesKey("auto_backup_last_watched_count")
    private val lastFailureReasonKey = stringPreferencesKey("auto_backup_last_failure_reason")
    private val lastFailureEpochMsKey = longPreferencesKey("auto_backup_last_failure_epoch_ms")

    override val config: Flow<AutoBackupConfig> = combine(
        dataStore.data,
        passphraseStore.hasPassphraseFlow,
    ) { preferences, hasPassphrase ->
        preferences.toConfig(hasPassphrase)
    }.distinctUntilChanged()

    override suspend fun currentConfig(): AutoBackupConfig {
        val preferences = dataStore.data.first()
        return preferences.toConfig(passphraseStore.hasPassphrase())
    }

    override suspend fun setEnabled(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[enabledKey] = enabled
            if (!enabled) {
                preferences.remove(lastFailureReasonKey)
                preferences.remove(lastFailureEpochMsKey)
            }
        }
    }

    override suspend fun setFolder(uri: String, displayName: String) {
        dataStore.edit { preferences ->
            preferences[folderUriKey] = uri
            preferences[folderDisplayNameKey] = displayName
            if (AutoBackupFailureReason.fromName(preferences[lastFailureReasonKey]) == AutoBackupFailureReason.FOLDER_PERMISSION_LOST) {
                preferences.remove(lastFailureReasonKey)
                preferences.remove(lastFailureEpochMsKey)
            }
        }
    }

    override suspend fun clearFolder() {
        dataStore.edit { preferences ->
            preferences.remove(folderUriKey)
            preferences.remove(folderDisplayNameKey)
        }
    }

    override suspend fun setFrequency(frequency: AutoBackupFrequency) {
        dataStore.edit { preferences ->
            preferences[frequencyKey] = frequency.name
        }
    }

    override suspend fun setRetention(retention: AutoBackupRetention) {
        dataStore.edit { preferences ->
            preferences[retentionKey] = retention.name
        }
    }

    override suspend fun recordSuccess(
        epochMs: Long,
        pinnedCount: Int,
        watchedCount: Int,
    ) {
        dataStore.edit { preferences ->
            preferences[lastBackupEpochMsKey] = epochMs
            preferences[lastBackupPinnedCountKey] = pinnedCount
            preferences[lastBackupWatchedCountKey] = watchedCount
            preferences.remove(lastFailureReasonKey)
            preferences.remove(lastFailureEpochMsKey)
        }
    }

    override suspend fun recordFailure(
        reason: AutoBackupFailureReason,
        epochMs: Long,
    ) {
        dataStore.edit { preferences ->
            preferences[lastFailureReasonKey] = reason.name
            preferences[lastFailureEpochMsKey] = epochMs
        }
    }

    override suspend fun clearFailure() {
        dataStore.edit { preferences ->
            preferences.remove(lastFailureReasonKey)
            preferences.remove(lastFailureEpochMsKey)
        }
    }

    override suspend fun clearAll() {
        dataStore.edit { preferences ->
            preferences.clear()
        }
    }

    private fun Preferences.toConfig(hasPassphrase: Boolean): AutoBackupConfig = AutoBackupConfig(
        enabled = this[enabledKey] ?: false,
        folderUri = this[folderUriKey]?.takeIf { it.isNotBlank() },
        folderDisplayName = this[folderDisplayNameKey]?.takeIf { it.isNotBlank() },
        frequency = AutoBackupFrequency.fromName(this[frequencyKey]),
        retention = AutoBackupRetention.fromName(this[retentionKey]),
        hasPassphrase = hasPassphrase,
        lastBackupEpochMs = this[lastBackupEpochMsKey],
        lastBackupPinnedCount = this[lastBackupPinnedCountKey],
        lastBackupWatchedCount = this[lastBackupWatchedCountKey],
        lastFailureReason = AutoBackupFailureReason.fromName(this[lastFailureReasonKey]),
        lastFailureEpochMs = this[lastFailureEpochMsKey],
    )
}
