package com.fastmask.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Dedicated account-scoped store for watched mask IDs and their last-seen
 * `lastMessageAt` epoch-millisecond watermarks.
 *
 * A corrupt file resets to empty rather than blocking startup.
 */
val Context.watchedMasksDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "watched_masks",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

@Singleton
class WatchedMasksStore internal constructor(
    private val dataStore: DataStore<Preferences>,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.watchedMasksDataStore)

    private val ownerKey = stringPreferencesKey("owner")
    private val watermarksJsonKey = stringPreferencesKey("watched_watermarks_json")

    fun watchedMasks(ownerProvider: () -> String?): Flow<Map<String, Long>> =
        dataStore.data
            .catch { error ->
                if (error is IOException) emit(emptyPreferences()) else throw error
            }
            .map { prefs ->
                val owner = ownerProvider()
                if (owner != null && prefs[ownerKey] == owner) {
                    decodeWatermarks(prefs[watermarksJsonKey])
                } else {
                    emptyMap()
                }
            }
            .distinctUntilChanged()

    suspend fun readWatchedMasks(owner: String): Map<String, Long> {
        val prefs = dataStore.data
            .catch { error ->
                if (error is IOException) emit(emptyPreferences()) else throw error
            }
            .first()
        return if (prefs[ownerKey] == owner) {
            decodeWatermarks(prefs[watermarksJsonKey])
        } else {
            emptyMap()
        }
    }

    suspend fun setWatched(
        owner: String,
        id: String,
        watched: Boolean,
        watermarkEpochMs: Long = NO_MESSAGE_WATERMARK,
    ): Map<String, Long> {
        var result: Map<String, Long> = emptyMap()
        dataStore.edit { prefs ->
            if (!watched) {
                if (prefs[ownerKey] != owner) {
                    result = emptyMap()
                    return@edit
                }
                val existing = decodeWatermarks(prefs[watermarksJsonKey])
                if (existing.isEmpty() || id !in existing) {
                    result = existing
                    return@edit
                }
                val updated = LinkedHashMap(existing)
                updated.remove(id)
                writeOwnerMap(prefs, owner, updated)
                result = updated.toMap()
                return@edit
            }
            val existing = existingForOwner(prefs, owner)
            val updated = LinkedHashMap(existing)
            updated[id] = existing[id]?.let { maxOf(it, watermarkEpochMs) } ?: watermarkEpochMs
            writeOwnerMap(prefs, owner, updated)
            result = updated.toMap()
        }
        return result
    }

    suspend fun removeWatched(
        owner: String,
        ids: Set<String>,
    ): WatchStoreRemoveResult {
        if (ids.isEmpty()) {
            return WatchStoreRemoveResult(
                remaining = readWatchedMasks(owner),
                removed = emptyMap(),
            )
        }
        var result = WatchStoreRemoveResult(remaining = emptyMap(), removed = emptyMap())
        dataStore.edit { prefs ->
            val existing = existingForOwner(prefs, owner)
            if (existing.isEmpty()) {
                result = WatchStoreRemoveResult(remaining = emptyMap(), removed = emptyMap())
                return@edit
            }
            val updated = LinkedHashMap(existing)
            val removed = LinkedHashMap<String, Long>()
            for (id in ids) {
                val previous = updated.remove(id)
                if (previous != null) {
                    removed[id] = previous
                }
            }
            if (removed.isNotEmpty()) {
                writeOwnerMap(prefs, owner, updated)
            }
            result = WatchStoreRemoveResult(
                remaining = updated.toMap(),
                removed = removed.toMap(),
            )
        }
        return result
    }

    suspend fun restoreWatched(
        owner: String,
        watermarks: Map<String, Long>,
    ): Map<String, Long> {
        if (watermarks.isEmpty()) return readWatchedMasks(owner)
        var result: Map<String, Long> = emptyMap()
        dataStore.edit { prefs ->
            val existing = existingForOwner(prefs, owner)
            val updated = LinkedHashMap(existing)
            var changed = false
            for ((id, watermark) in watermarks) {
                val next = existing[id]?.let { maxOf(it, watermark) } ?: watermark
                if (updated[id] != next) {
                    updated[id] = next
                    changed = true
                }
            }
            if (changed) {
                writeOwnerMap(prefs, owner, updated)
            }
            result = updated.toMap()
        }
        return result
    }

    suspend fun toggleWatched(
        owner: String,
        id: String,
        watermarkEpochMs: Long = NO_MESSAGE_WATERMARK,
    ): Pair<Boolean, Map<String, Long>> {
        var nowWatched = false
        var result: Map<String, Long> = emptyMap()
        dataStore.edit { prefs ->
            val existing = existingForOwner(prefs, owner)
            val updated = LinkedHashMap(existing)
            nowWatched = id !in updated
            if (nowWatched) {
                updated[id] = watermarkEpochMs
            } else {
                updated.remove(id)
            }
            writeOwnerMap(prefs, owner, updated)
            result = updated.toMap()
        }
        return nowWatched to result
    }

    suspend fun updateWatermarksAndPrune(
        owner: String,
        updatedWatermarks: Map<String, Long>,
        validNonArchivedIds: Set<String>,
    ): Map<String, Long> = updateWatermarksAndPruneWithClaim(
        owner = owner,
        updatedWatermarks = updatedWatermarks,
        validNonArchivedIds = validNonArchivedIds,
    ).remaining

    suspend fun updateWatermarksAndPruneWithClaim(
        owner: String,
        updatedWatermarks: Map<String, Long>,
        validNonArchivedIds: Set<String>,
        onClaim: (String) -> Boolean = { true },
    ): WatchStoreUpdateResult {
        var result = WatchStoreUpdateResult(
            applied = false,
            remaining = emptyMap(),
            claimedIds = emptySet(),
        )
        dataStore.edit { prefs ->
            if (prefs[ownerKey] != owner) {
                result = WatchStoreUpdateResult(
                    applied = false,
                    remaining = emptyMap(),
                    claimedIds = emptySet(),
                )
                return@edit
            }
            val existing = decodeWatermarks(prefs[watermarksJsonKey])
            if (existing.isEmpty()) {
                result = WatchStoreUpdateResult(
                    applied = true,
                    remaining = emptyMap(),
                    claimedIds = emptySet(),
                )
                return@edit
            }
            val next = LinkedHashMap<String, Long>(existing.size)
            val claimed = LinkedHashSet<String>()
            for ((id, currentWatermark) in existing) {
                if (id !in validNonArchivedIds) continue
                val proposed = updatedWatermarks[id]
                if (proposed != null && proposed > currentWatermark && onClaim(id)) {
                    next[id] = proposed
                    claimed.add(id)
                } else {
                    next[id] = currentWatermark
                }
            }
            if (next != existing) {
                writeOwnerMap(prefs, owner, next)
            }
            result = WatchStoreUpdateResult(
                applied = true,
                remaining = next.toMap(),
                claimedIds = claimed.toSet(),
            )
        }
        return result
    }

    suspend fun prune(owner: String, validNonArchivedIds: Set<String>): Map<String, Long> =
        updateWatermarksAndPrune(
            owner = owner,
            updatedWatermarks = emptyMap(),
            validNonArchivedIds = validNonArchivedIds,
        )

    suspend fun mergeWatched(owner: String, watermarks: Map<String, Long>): Map<String, Long> {
        var result: Map<String, Long> = emptyMap()
        dataStore.edit { prefs ->
            val existing = existingForOwner(prefs, owner)
            val updated = LinkedHashMap(existing)
            for ((id, watermark) in watermarks) {
                updated[id] = existing[id]?.let { maxOf(it, watermark) } ?: watermark
            }
            writeOwnerMap(prefs, owner, updated)
            result = updated.toMap()
        }
        return result
    }

    suspend fun replaceWatched(owner: String, watermarks: Map<String, Long>): Map<String, Long> {
        var result: Map<String, Long> = emptyMap()
        dataStore.edit { prefs ->
            val updated = LinkedHashMap(watermarks)
            writeOwnerMap(prefs, owner, updated)
            result = updated.toMap()
        }
        return result
    }

    suspend fun clear() {
        dataStore.edit { it.clear() }
    }

    private fun existingForOwner(prefs: Preferences, owner: String): Map<String, Long> =
        if (prefs[ownerKey] == owner) decodeWatermarks(prefs[watermarksJsonKey]) else emptyMap()

    private fun writeOwnerMap(
        prefs: androidx.datastore.preferences.core.MutablePreferences,
        owner: String,
        map: Map<String, Long>,
    ) {
        prefs[ownerKey] = owner
        if (map.isEmpty()) {
            prefs.remove(watermarksJsonKey)
        } else {
            prefs[watermarksJsonKey] = json.encodeToString(map)
        }
    }

    private fun decodeWatermarks(raw: String?): Map<String, Long> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching { json.decodeFromString<Map<String, Long>>(raw) }
            .getOrDefault(emptyMap())
    }

    companion object {
        const val NO_MESSAGE_WATERMARK: Long = -1L
        private val json = Json { ignoreUnknownKeys = true }
    }
}

data class WatchStoreUpdateResult(
    val applied: Boolean,
    val remaining: Map<String, Long>,
    val claimedIds: Set<String>,
)

data class WatchStoreRemoveResult(
    val remaining: Map<String, Long>,
    val removed: Map<String, Long>,
)
