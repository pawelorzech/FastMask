package com.fastmask.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Dedicated account-scoped store for locally pinned mask IDs.
 *
 * A corrupt file resets to empty rather than blocking startup: losing local pin
 * shortcuts is recoverable, whereas a crash loop is not.
 */
val Context.pinnedMasksDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "pinned_masks",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

@Singleton
class PinnedMasksStore internal constructor(
    private val dataStore: DataStore<Preferences>,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.pinnedMasksDataStore)

    private val ownerKey = stringPreferencesKey("owner")
    private val pinnedIdsKey = stringSetPreferencesKey("pinned_ids")

    fun pinnedIds(ownerProvider: () -> String?): Flow<Set<String>> =
        dataStore.data
            .catch { error ->
                if (error is IOException) emit(emptyPreferences()) else throw error
            }
            .map { prefs ->
                val owner = ownerProvider()
                if (owner != null && prefs[ownerKey] == owner) {
                    prefs[pinnedIdsKey].orEmpty()
                } else {
                    emptySet()
                }
            }
            .distinctUntilChanged()

    suspend fun setPinned(owner: String, id: String, pinned: Boolean) {
        setPinned(owner, setOf(id), pinned)
    }

    suspend fun setPinned(owner: String, ids: Set<String>, pinned: Boolean) {
        if (ids.isEmpty()) return
        dataStore.edit { prefs ->
            val currentOwner = prefs[ownerKey]
            if (!pinned && currentOwner != owner) return@edit
            val existing = if (currentOwner == owner) prefs[pinnedIdsKey].orEmpty() else emptySet()
            val updated = if (pinned) existing + ids else existing - ids
            if (currentOwner == owner && updated == existing) return@edit
            prefs[ownerKey] = owner
            if (updated.isEmpty()) {
                prefs.remove(pinnedIdsKey)
            } else {
                prefs[pinnedIdsKey] = updated
            }
        }
    }

    suspend fun togglePinned(owner: String, id: String): Boolean {
        var nowPinned = false
        dataStore.edit { prefs ->
            val existing = if (prefs[ownerKey] == owner) prefs[pinnedIdsKey].orEmpty() else emptySet()
            nowPinned = id !in existing
            val updated = if (nowPinned) existing + id else existing - id
            prefs[ownerKey] = owner
            if (updated.isEmpty()) {
                prefs.remove(pinnedIdsKey)
            } else {
                prefs[pinnedIdsKey] = updated
            }
        }
        return nowPinned
    }

    suspend fun prune(owner: String, validIds: Set<String>) {
        dataStore.edit { prefs ->
            if (prefs[ownerKey] != owner) return@edit
            val existing = prefs[pinnedIdsKey].orEmpty()
            if (existing.isEmpty()) return@edit
            val kept = existing.filterTo(LinkedHashSet()) { it in validIds }
            if (kept.size == existing.size) return@edit
            if (kept.isEmpty()) {
                prefs.remove(pinnedIdsKey)
            } else {
                prefs[pinnedIdsKey] = kept
            }
        }
    }

    suspend fun readPinnedIds(owner: String): Set<String> {
        val prefs = dataStore.data
            .catch { error ->
                if (error is IOException) emit(emptyPreferences()) else throw error
            }
            .first()
        return if (prefs[ownerKey] == owner) prefs[pinnedIdsKey].orEmpty() else emptySet()
    }

    suspend fun replacePinned(owner: String, ids: Set<String>) {
        dataStore.edit { prefs ->
            prefs[ownerKey] = owner
            if (ids.isEmpty()) {
                prefs.remove(pinnedIdsKey)
            } else {
                prefs[pinnedIdsKey] = ids
            }
        }
    }

    suspend fun clear() {
        dataStore.edit { it.clear() }
    }
}
