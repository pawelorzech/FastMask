package com.fastmask.watch

import android.content.Context
import android.content.SharedPreferences
import com.fastmask.core.PersistedTokenStore
import dagger.hilt.android.qualifiers.ApplicationContext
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
    prefs: SharedPreferences?,
    maxEntries: Int = MAX_ENTRIES,
    ttlMs: Long = TOKEN_TTL_MS,
    nowMs: () -> Long = { System.currentTimeMillis() },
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

    private val store = PersistedTokenStore(
        prefs = prefs,
        maxEntries = maxEntries,
        nowMs = nowMs,
        codec = EntryCodec,
        issuedAtMs = Entry::issuedAtMs,
        isExpired = { issuedAt, now -> now - issuedAt > ttlMs || now < issuedAt },
    )

    fun issue(maskId: String, owner: String): String =
        store.issue { now -> Entry(issuedAtMs = now, owner = owner, maskId = maskId) }

    fun consume(nonce: String?, maskId: String, owner: String): Boolean {
        if (nonce.isNullOrBlank() || maskId.isBlank() || owner.isBlank()) return false
        return store.consumeIf(nonce) { entry ->
            entry.maskId == maskId && entry.owner == owner
        }
    }

    fun revokeAll() = store.clear()

    private object EntryCodec : PersistedTokenStore.Codec<Entry> {
        override fun write(editor: SharedPreferences.Editor, key: String, value: Entry) {
            editor.putString(key, "${value.issuedAtMs}|${value.owner}|${value.maskId}")
        }

        override fun read(raw: Any?): Entry? {
            val encoded = raw as? String ?: return null
            val parts = encoded.split('|', limit = 3)
            if (parts.size != 3) return null
            val issuedAt = parts[0].toLongOrNull() ?: return null
            val owner = parts[1].takeIf { it.isNotBlank() } ?: return null
            val maskId = parts[2].takeIf { it.isNotBlank() } ?: return null
            return Entry(issuedAtMs = issuedAt, owner = owner, maskId = maskId)
        }
    }

    internal companion object {
        const val PREFS_NAME = "watch_disable_tokens"
        const val MAX_ENTRIES = 64
        const val TOKEN_TTL_MS = 24L * 60L * 60L * 1000L
    }
}
