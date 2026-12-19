package com.fastmask.data.local

import java.util.concurrent.atomic.AtomicLong

/**
 * Sign-out guard: a fetch that outlives a sign-out must not write the account's
 * data back to disk (`docs/privacy.md` promises sign-out removes it).
 *
 *  1. before the slow work, take [current];
 *  2. after it, inside the store's own lock, write only if [isCurrent];
 *  3. the store's `clear()` calls [advance], inside the same lock.
 */
internal class GenerationGuard {
    private val generation = AtomicLong(0)

    fun current(): Long = generation.get()

    fun isCurrent(snapshot: Long): Boolean = snapshot == generation.get()

    fun advance() {
        generation.incrementAndGet()
        newestWritten = 0L
        newestFullWrite = 0L
        newestRecordWrites.clear()
    }

    private val tickets = AtomicLong(0)
    private var newestWritten = 0L
    private var newestFullWrite = 0L
    private val newestRecordWrites = HashMap<String, Long>()

    /** Taken when a request STARTS; a later start means newer data. */
    fun nextTicket(): Long = tickets.incrementAndGet()

    /**
     * Call inside the store's lock for a full-snapshot write. False when a
     * request (refresh or patch) that started later has already written: a
     * slow, older response must not replace a newer snapshot.
     */
    fun claimWrite(ticket: Long): Boolean {
        if (ticket < newestWritten) return false
        newestWritten = ticket
        newestFullWrite = ticket
        newestRecordWrites.entries.removeAll { it.value < ticket }
        return true
    }

    /**
     * Call inside the store's lock for a single-record patch on [recordKey].
     * False when a full snapshot or another patch for the same [recordKey]
     * that started later has already written. Patches affecting different
     * records do not block each other even when they finish out of start order.
     */
    fun claimRecordWrite(recordKey: String, ticket: Long): Boolean {
        if (ticket < newestFullWrite) return false
        val lastForRecord = newestRecordWrites[recordKey] ?: 0L
        if (ticket < lastForRecord) return false
        newestRecordWrites[recordKey] = ticket
        if (ticket > newestWritten) {
            newestWritten = ticket
        }
        return true
    }
}
