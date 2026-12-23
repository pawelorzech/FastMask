package com.fastmask.watch

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persistent, bounded, expiring, one-time token store binding notification
 * "Disable mask" actions to a specific `(maskId, accountOwner)` pair.
 *
 * All tokens are revoked on sign-out, demo switch, and account switch via
 * [revokeAll] so stale notifications from a previous account can never mutate
 * a newly signed-in account.
 */
@Singleton
class WatchDisableTokenStore internal constructor(
    private val prefs: SharedPreferences?,
    private val maxEntries: Int = MAX_ENTRIES,
    private val ttlMs: Long = TOKEN_TTL_MS,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    internal constructor(
        maxEntries: Int = MAX_ENTRIES,
        ttlMs: Long = TOKEN_TTL_MS,
        nowMs: () -> Long = { System.currentTimeMillis() },
    ) : this(
        prefs = null,
        maxEntries = maxEntries,
        ttlMs = ttlMs,
        nowMs = nowMs,
    )

    private data class Entry(
        val issuedAtMs: Long,
        val owner: String,
        val maskId: String,
    )

    private val lock = Any()
    private val tokens = LinkedHashMap<String, Entry>(maxEntries)
    private var loaded = prefs == null

    fun issue(maskId: String, owner: String): String = synchronized(lock) {
        ensureLoadedLocked()
        val now = nowMs()
        val removed = pruneExpiredLocked(now)
        val nonce = UUID.randomUUID().toString()
        val entry = Entry(issuedAtMs = now, owner = owner, maskId = maskId)
        tokens[nonce] = entry
        while (tokens.size > maxEntries) {
            val eldest = tokens.keys.iterator()
            val evicted = eldest.next()
            eldest.remove()
            removed.add(evicted)
        }
        prefs?.edit()?.apply {
            for (key in removed) remove(key)
            putString(nonce, encode(entry))
            apply()
        }
        nonce
    }

    fun consume(nonce: String?, maskId: String, owner: String): Boolean {
        if (nonce.isNullOrBlank() || maskId.isBlank() || owner.isBlank()) return false
        return synchronized(lock) {
            ensureLoadedLocked()
            val removed = pruneExpiredLocked(nowMs())
            val entry = tokens[nonce]
            val matches = entry != null && entry.maskId == maskId && entry.owner == owner
            if (matches) {
                tokens.remove(nonce)
                removed.add(nonce)
            }
            persistRemovalsLocked(removed)
            matches
        }
    }

    fun revokeAll() = synchronized(lock) {
        loaded = true
        tokens.clear()
        prefs?.edit()?.clear()?.apply()
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val stored = prefs?.all ?: return
        val parsed = stored.entries
            .mapNotNull { (key, value) ->
                val raw = value as? String ?: return@mapNotNull null
                val entry = decode(raw) ?: return@mapNotNull null
                key to entry
            }
            .sortedBy { it.second.issuedAtMs }
        for ((key, entry) in parsed) {
            tokens[key] = entry
        }
        val evicted = mutableListOf<String>()
        while (tokens.size > maxEntries) {
            val eldest = tokens.keys.iterator()
            val key = eldest.next()
            eldest.remove()
            evicted.add(key)
        }
        persistRemovalsLocked(evicted)
    }

    private fun pruneExpiredLocked(now: Long): MutableList<String> {
        val expired = mutableListOf<String>()
        val iterator = tokens.entries.iterator()
        while (iterator.hasNext()) {
            val (key, entry) = iterator.next()
            if (now - entry.issuedAtMs > ttlMs || now < entry.issuedAtMs) {
                iterator.remove()
                expired.add(key)
            }
        }
        return expired
    }

    private fun persistRemovalsLocked(removed: List<String>) {
        if (removed.isEmpty()) return
        prefs?.edit()?.apply {
            for (key in removed) remove(key)
            apply()
        }
    }

    private fun encode(entry: Entry): String = "${entry.issuedAtMs}|${entry.owner}|${entry.maskId}"

    private fun decode(raw: String): Entry? {
        val parts = raw.split('|', limit = 3)
        if (parts.size != 3) return null
        val issuedAt = parts[0].toLongOrNull() ?: return null
        val owner = parts[1].takeIf { it.isNotBlank() } ?: return null
        val maskId = parts[2].takeIf { it.isNotBlank() } ?: return null
        return Entry(issuedAtMs = issuedAt, owner = owner, maskId = maskId)
    }

    internal companion object {
        const val PREFS_NAME = "watch_disable_tokens"
        const val MAX_ENTRIES = 64
        const val TOKEN_TTL_MS = 24L * 60L * 60L * 1000L
    }
}
