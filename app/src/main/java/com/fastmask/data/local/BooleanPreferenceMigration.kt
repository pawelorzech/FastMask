package com.fastmask.data.local

import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.first

/**
 * Moves a single [Boolean] preference [key] out of [oldStore] into the destination store.
 * The old key is removed in [cleanUp], which DataStore runs only after the migrated data
 * has been persisted: a crash in between repeats the migration rather than losing the choice.
 */
internal class BooleanPreferenceMigration(
    private val oldStore: DataStore<Preferences>,
    private val key: Preferences.Key<Boolean>,
) : DataMigration<Preferences> {

    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        key !in currentData && oldValue() != null

    override suspend fun migrate(currentData: Preferences): Preferences {
        val value = oldValue() ?: return currentData
        return currentData.toMutablePreferences().apply { this[key] = value }
    }

    override suspend fun cleanUp() {
        oldStore.edit { preferences: MutablePreferences -> preferences.remove(key) }
    }

    private suspend fun oldValue(): Boolean? =
        oldStore.data.first().asMap()[key] as? Boolean
}
