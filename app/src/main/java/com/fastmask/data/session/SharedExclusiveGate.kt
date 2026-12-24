package com.fastmask.data.session

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Coroutine-friendly fair FIFO shared-exclusive gate.
 *
 * Multiple shared lease holders may run concurrently, while an exclusive lease waits for all
 * active shared holders to drain and blocks subsequent shared or exclusive callers until it
 * finishes (preventing writer starvation).
 *
 * Cancellation is handled cleanly for both queued waiters and active lease holders so neither
 * leaks a lease count nor deadlocks future callers.
 */
internal class SharedExclusiveGate {

    private enum class Mode {
        SHARED,
        EXCLUSIVE,
    }

    private class Waiter(
        val mode: Mode,
        val continuation: CancellableContinuation<Unit>,
        var granted: Boolean = false,
        var cancelled: Boolean = false,
    )

    private val lock = Any()
    private var activeShared = 0
    private var activeExclusive = false
    private val waiters = ArrayDeque<Waiter>()

    suspend fun <T> withSharedLease(block: suspend () -> T): T {
        acquireShared()
        return try {
            block()
        } finally {
            releaseShared()
        }
    }

    suspend fun <T> withExclusiveLease(block: suspend () -> T): T {
        acquireExclusive()
        return try {
            block()
        } finally {
            releaseExclusive()
        }
    }

    private suspend fun acquireShared() {
        val acquiredFast = synchronized(lock) {
            if (!activeExclusive && waiters.isEmpty()) {
                activeShared++
                true
            } else {
                false
            }
        }
        if (acquiredFast) return

        suspendCancellableCoroutine<Unit> { cont ->
            var waiter: Waiter? = null
            val acquired = synchronized(lock) {
                if (!activeExclusive && waiters.isEmpty()) {
                    activeShared++
                    true
                } else {
                    Waiter(Mode.SHARED, cont).also {
                        waiters.addLast(it)
                        waiter = it
                    }
                    false
                }
            }
            if (acquired) {
                cont.resume(Unit) { _, _, _ -> releaseShared() }
            } else {
                val queued = requireNotNull(waiter)
                cont.invokeOnCancellation { onWaiterCancelled(queued) }
            }
        }
    }

    private suspend fun acquireExclusive() {
        val acquiredFast = synchronized(lock) {
            if (!activeExclusive && activeShared == 0 && waiters.isEmpty()) {
                activeExclusive = true
                true
            } else {
                false
            }
        }
        if (acquiredFast) return

        suspendCancellableCoroutine<Unit> { cont ->
            var waiter: Waiter? = null
            val acquired = synchronized(lock) {
                if (!activeExclusive && activeShared == 0 && waiters.isEmpty()) {
                    activeExclusive = true
                    true
                } else {
                    Waiter(Mode.EXCLUSIVE, cont).also {
                        waiters.addLast(it)
                        waiter = it
                    }
                    false
                }
            }
            if (acquired) {
                cont.resume(Unit) { _, _, _ -> releaseExclusive() }
            } else {
                val queued = requireNotNull(waiter)
                cont.invokeOnCancellation { onWaiterCancelled(queued) }
            }
        }
    }

    private fun releaseShared() {
        val toResume = synchronized(lock) {
            check(activeShared > 0) { "Shared lease released without an active shared holder" }
            activeShared--
            drainWaitersLocked()
        }
        resumeGranted(toResume)
    }

    private fun releaseExclusive() {
        val toResume = synchronized(lock) {
            check(activeExclusive) { "Exclusive lease released without an active exclusive holder" }
            activeExclusive = false
            drainWaitersLocked()
        }
        resumeGranted(toResume)
    }

    private fun onWaiterCancelled(waiter: Waiter) {
        val toResume = synchronized(lock) {
            if (waiter.granted || waiter.cancelled) {
                emptyList()
            } else {
                waiter.cancelled = true
                waiters.remove(waiter)
                drainWaitersLocked()
            }
        }
        resumeGranted(toResume)
    }

    private fun drainWaitersLocked(): List<Waiter> {
        val granted = mutableListOf<Waiter>()
        while (waiters.isNotEmpty()) {
            val head = waiters.first()
            if (head.cancelled) {
                waiters.removeFirst()
                continue
            }
            when (head.mode) {
                Mode.SHARED -> {
                    if (activeExclusive) break
                    waiters.removeFirst()
                    head.granted = true
                    activeShared++
                    granted.add(head)
                }
                Mode.EXCLUSIVE -> {
                    if (activeExclusive || activeShared > 0) break
                    waiters.removeFirst()
                    head.granted = true
                    activeExclusive = true
                    granted.add(head)
                    break
                }
            }
        }
        return granted
    }

    private fun resumeGranted(granted: List<Waiter>) {
        for (waiter in granted) {
            when (waiter.mode) {
                Mode.SHARED -> waiter.continuation.resume(Unit) { _, _, _ -> releaseShared() }
                Mode.EXCLUSIVE -> waiter.continuation.resume(Unit) { _, _, _ -> releaseExclusive() }
            }
        }
    }
}
