package com.fastmask.core

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PersistedTokenStoreTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private data class Payload(
        val issuedAtMs: Long,
        val tag: String,
    )

    private object PayloadCodec : PersistedTokenStore.Codec<Payload> {
        override fun write(editor: SharedPreferences.Editor, key: String, value: Payload) {
            editor.putString(key, "${value.issuedAtMs}|${value.tag}")
        }

        override fun read(raw: Any?): Payload? {
            val encoded = raw as? String ?: return null
            val parts = encoded.split('|', limit = 2)
            if (parts.size != 2) return null
            val issuedAt = parts[0].toLongOrNull() ?: return null
            val tag = parts[1].takeIf { it.isNotBlank() } ?: return null
            return Payload(issuedAtMs = issuedAt, tag = tag)
        }
    }

    private object LongCodec : PersistedTokenStore.Codec<Long> {
        override fun write(editor: SharedPreferences.Editor, key: String, value: Long) {
            editor.putLong(key, value)
        }

        override fun read(raw: Any?): Long? = raw as? Long
    }

    private fun freshPrefs(name: String): SharedPreferences =
        context.getSharedPreferences(name, Context.MODE_PRIVATE).also {
            it.edit().clear().commit()
        }

    // --- in-memory mode -----------------------------------------------------

    @Test
    fun `in-memory store issues, checks, conditionally consumes once, and rejects blanks`() {
        var now = 1_000L
        val store = PersistedTokenStore(
            prefs = null,
            maxEntries = 4,
            nowMs = { now },
            codec = PayloadCodec,
            issuedAtMs = Payload::issuedAtMs,
            isExpired = { issuedAt, current -> current - issuedAt > 500L || current < issuedAt },
        )

        val token = store.issue { ts -> Payload(issuedAtMs = ts, tag = "alpha") }
        assertTrue(store.contains(token))
        assertFalse(store.contains(null))
        assertFalse(store.contains(""))
        assertFalse(store.contains("   "))

        // Mismatching predicate must not consume the token.
        assertFalse(store.consumeIf(token) { it.tag == "beta" })
        assertTrue("Mismatching consumeIf must leave token intact", store.contains(token))

        // Blank/null tokens are rejected without side effects.
        assertFalse(store.consumeIf(null))
        assertFalse(store.consumeIf(""))
        assertFalse(store.consumeIf("   "))

        // Matching predicate consumes once; replay fails.
        assertTrue(store.consumeIf(token) { it.tag == "alpha" })
        assertFalse(store.contains(token))
        assertFalse(store.consumeIf(token) { it.tag == "alpha" })
    }

    @Test
    fun `in-memory store evicts eldest entries when capacity is exceeded on issue`() {
        var now = 100L
        val store = PersistedTokenStore(
            prefs = null,
            maxEntries = 2,
            nowMs = { now },
            codec = LongCodec,
            issuedAtMs = { it },
            isExpired = { issuedAt, current -> current - issuedAt >= 10_000L },
        )

        val first = store.issue { it }
        now += 10L
        val second = store.issue { it }
        now += 10L
        val third = store.issue { it }

        assertFalse(store.contains(first))
        assertTrue(store.contains(second))
        assertTrue(store.contains(third))
    }

    @Test
    fun `in-memory store clears all tokens`() {
        val store = PersistedTokenStore(
            prefs = null,
            maxEntries = 4,
            nowMs = { 500L },
            codec = LongCodec,
            issuedAtMs = { it },
            isExpired = { issuedAt, current -> current - issuedAt >= 1_000L },
        )

        val first = store.issue { it }
        val second = store.issue { it }
        store.clear()

        assertFalse(store.contains(first))
        assertFalse(store.contains(second))
        assertFalse(store.consumeIf(first))
    }

    // --- SharedPreferences-backed mode --------------------------------------

    @Test
    fun `persisted store lazily loads valid entries, ignores malformed ones, and evicts excess on reload`() {
        val prefs = freshPrefs("test_persisted_token_store_reload_evict")
        prefs.edit()
            .putString("oldest", "100|tag-1")
            .putString("middle", "200|tag-2")
            .putString("newest", "300|tag-3")
            .putString("corrupt-format", "not-a-valid-entry")
            .putLong("wrong-type", 999L)
            .commit()

        val store = PersistedTokenStore(
            prefs = prefs,
            maxEntries = 2,
            nowMs = { 350L },
            codec = PayloadCodec,
            issuedAtMs = Payload::issuedAtMs,
            isExpired = { issuedAt, current -> current - issuedAt > 1_000L || current < issuedAt },
        )

        // Lazy load happens on first access, evicting only the eldest valid entry ("oldest").
        assertFalse(store.contains("oldest"))
        assertTrue(store.contains("middle"))
        assertTrue(store.contains("newest"))
        assertFalse(store.contains("corrupt-format"))
        assertFalse(store.contains("wrong-type"))

        assertFalse("Evicted eldest key must be removed from SharedPreferences", prefs.contains("oldest"))
        assertTrue(prefs.contains("middle"))
        assertTrue(prefs.contains("newest"))
    }

    @Test
    fun `persisted store evicts eldest on issue and removes it from SharedPreferences`() {
        val prefs = freshPrefs("test_persisted_token_store_issue_evict")
        var now = 1_000L
        val store = PersistedTokenStore(
            prefs = prefs,
            maxEntries = 2,
            nowMs = { now },
            codec = LongCodec,
            issuedAtMs = { it },
            isExpired = { issuedAt, current -> current - issuedAt >= 10_000L },
        )

        val first = store.issue { it }
        now += 5L
        val second = store.issue { it }
        now += 5L
        val third = store.issue { it }

        assertFalse(prefs.contains(first))
        assertTrue(prefs.contains(second))
        assertTrue(prefs.contains(third))

        val reloaded = PersistedTokenStore(
            prefs = prefs,
            maxEntries = 2,
            nowMs = { now },
            codec = LongCodec,
            issuedAtMs = { it },
            isExpired = { issuedAt, current -> current - issuedAt >= 10_000L },
        )
        assertFalse(reloaded.contains(first))
        assertTrue(reloaded.contains(second))
        assertTrue(reloaded.contains(third))
    }

    @Test
    fun `persisted store honors parameterized expiration predicates and prunes expired keys`() {
        val prefsInclusive = freshPrefs("test_persisted_token_store_inclusive_expiry")
        var nowInclusive = 1_000L
        val inclusiveStore = PersistedTokenStore(
            prefs = prefsInclusive,
            maxEntries = 4,
            nowMs = { nowInclusive },
            codec = LongCodec,
            issuedAtMs = { it },
            isExpired = { issuedAt, current -> current - issuedAt >= 500L },
        )

        val tokenA = inclusiveStore.issue { it }
        nowInclusive = 1_499L
        assertTrue(inclusiveStore.contains(tokenA))
        nowInclusive = 1_500L
        assertFalse("Inclusive predicate expires at exact TTL boundary", inclusiveStore.contains(tokenA))
        assertFalse("Expired token must be pruned from SharedPreferences", prefsInclusive.contains(tokenA))

        val prefsBackwardsGuard = freshPrefs("test_persisted_token_store_backwards_clock")
        var nowBackwards = 2_000L
        val exclusiveWithBackwardsGuard = PersistedTokenStore(
            prefs = prefsBackwardsGuard,
            maxEntries = 4,
            nowMs = { nowBackwards },
            codec = PayloadCodec,
            issuedAtMs = Payload::issuedAtMs,
            isExpired = { issuedAt, current -> current - issuedAt > 500L || current < issuedAt },
        )

        val tokenB = exclusiveWithBackwardsGuard.issue { Payload(issuedAtMs = it, tag = "ok") }
        nowBackwards = 2_500L
        assertTrue("Exclusive predicate still valid at exact TTL boundary", exclusiveWithBackwardsGuard.contains(tokenB))

        // Backwards clock jump expires the token and prunes it from persistence.
        nowBackwards = 1_999L
        assertFalse(exclusiveWithBackwardsGuard.consumeIf(tokenB) { it.tag == "ok" })
        assertFalse(prefsBackwardsGuard.contains(tokenB))
    }

    @Test
    fun `persisted consumeIf leaves mismatching entry persisted and removes matching entry`() {
        val prefs = freshPrefs("test_persisted_token_store_conditional_consume")
        val now = 5_000L
        val issuer = PersistedTokenStore(
            prefs = prefs,
            maxEntries = 4,
            nowMs = { now },
            codec = PayloadCodec,
            issuedAtMs = Payload::issuedAtMs,
            isExpired = { issuedAt, current -> current - issuedAt > 1_000L || current < issuedAt },
        )
        val token = issuer.issue { Payload(issuedAtMs = it, tag = "owner-a") }

        val consumer = PersistedTokenStore(
            prefs = prefs,
            maxEntries = 4,
            nowMs = { now },
            codec = PayloadCodec,
            issuedAtMs = Payload::issuedAtMs,
            isExpired = { issuedAt, current -> current - issuedAt > 1_000L || current < issuedAt },
        )

        assertFalse(consumer.consumeIf(token) { it.tag == "owner-b" })
        assertTrue("Mismatching consumeIf must keep entry in SharedPreferences", prefs.contains(token))
        assertTrue(consumer.consumeIf(token) { it.tag == "owner-a" })
        assertFalse("Matching consumeIf must remove entry from SharedPreferences", prefs.contains(token))

        val afterConsume = PersistedTokenStore(
            prefs = prefs,
            maxEntries = 4,
            nowMs = { now },
            codec = PayloadCodec,
            issuedAtMs = Payload::issuedAtMs,
            isExpired = { issuedAt, current -> current - issuedAt > 1_000L || current < issuedAt },
        )
        assertFalse(afterConsume.contains(token))
    }

    @Test
    fun `persisted clear wipes both in-memory and SharedPreferences entries even before lazy load`() {
        val prefs = freshPrefs("test_persisted_token_store_clear")
        val writer = PersistedTokenStore(
            prefs = prefs,
            maxEntries = 4,
            nowMs = { 1_000L },
            codec = LongCodec,
            issuedAtMs = { it },
            isExpired = { issuedAt, current -> current - issuedAt >= 10_000L },
        )
        val token = writer.issue { it }
        assertTrue(prefs.contains(token))

        // Fresh instance has not loaded from prefs yet; clear() must still wipe prefs.
        val fresh = PersistedTokenStore(
            prefs = prefs,
            maxEntries = 4,
            nowMs = { 1_000L },
            codec = LongCodec,
            issuedAtMs = { it },
            isExpired = { issuedAt, current -> current - issuedAt >= 10_000L },
        )
        fresh.clear()

        assertFalse(prefs.contains(token))
        assertFalse(fresh.contains(token))
    }
}
