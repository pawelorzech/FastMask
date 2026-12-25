package com.fastmask.core

import android.content.SharedPreferences
import androidx.core.content.edit
import java.util.UUID

/**
 * Synchronized, bounded, expiring, one-time UUID token store optionally backed by
 * app-private [SharedPreferences].
 *
 * Serialization and expiration policies are parameterized so feature stores keep their
 * exact on-disk formats and TTL boundary semantics while sharing locking, lazy loading,
 * eldest-entry eviction, expiration pruning, and batched persistence removals.
 */
internal class PersistedTokenStore<T>(
    private val prefs: SharedPreferences?,
    private val maxEntries: Int,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val codec: Codec<T>,
    private val issuedAtMs: (T) -> Long,
    private val isExpired: (issuedAtMs: Long, nowMs: Long) -> Boolean,
) {
    interface Codec<T> {
        fun write(editor: SharedPreferences.Editor, key: String, value: T)
        fun read(raw: Any?): T?
    }

    private val lock = Any()
    private val entries = LinkedHashMap<String, T>(maxEntries.coerceAtLeast(0))
    private var loaded = prefs == null

    fun issue(createEntry: (nowMs: Long) -> T): String = synchronized(lock) {
        ensureLoadedLocked()
        val now = nowMs()
        val removed = pruneExpiredLocked(now)
        val token = UUID.randomUUID().toString()
        val entry = createEntry(now)
        entries[token] = entry
        evictExcessLocked(removed)
        prefs?.edit {
            for (key in removed) remove(key)
            codec.write(this, token, entry)
        }
        token
    }

    fun contains(token: String?): Boolean {
        if (token.isNullOrBlank()) return false
        return synchronized(lock) {
            ensureLoadedLocked()
            val removed = pruneExpiredLocked(nowMs())
            persistRemovalsLocked(removed)
            entries.containsKey(token)
        }
    }

    fun consumeIf(token: String?, predicate: (T) -> Boolean = { true }): Boolean {
        if (token.isNullOrBlank()) return false
        return synchronized(lock) {
            ensureLoadedLocked()
            val removed = pruneExpiredLocked(nowMs())
            val entry = entries[token]
            val matches = entry != null && predicate(entry)
            if (matches) {
                entries.remove(token)
                removed.add(token)
            }
            persistRemovalsLocked(removed)
            matches
        }
    }

    fun clear() = synchronized(lock) {
        loaded = true
        entries.clear()
        prefs?.edit { clear() }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val stored = prefs?.all ?: return
        val parsed = stored.entries
            .mapNotNull { (key, value) ->
                val entry = codec.read(value) ?: return@mapNotNull null
                key to entry
            }
            .sortedBy { issuedAtMs(it.second) }
        for ((key, entry) in parsed) {
            entries[key] = entry
        }
        val evicted = mutableListOf<String>()
        evictExcessLocked(evicted)
        persistRemovalsLocked(evicted)
    }

    private fun evictExcessLocked(removed: MutableList<String>) {
        while (entries.size > maxEntries) {
            val eldest = entries.keys.iterator()
            val evicted = eldest.next()
            eldest.remove()
            removed.add(evicted)
        }
    }

    private fun pruneExpiredLocked(now: Long): MutableList<String> {
        val expired = mutableListOf<String>()
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val (key, entry) = iterator.next()
            if (isExpired(issuedAtMs(entry), now)) {
                iterator.remove()
                expired.add(key)
            }
        }
        return expired
    }

    private fun persistRemovalsLocked(removed: List<String>) {
        if (removed.isEmpty()) return
        prefs?.edit {
            for (key in removed) remove(key)
        }
    }
}
