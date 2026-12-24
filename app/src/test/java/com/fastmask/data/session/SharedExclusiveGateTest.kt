package com.fastmask.data.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SharedExclusiveGateTest {

    @Test
    fun `shared leases run concurrently while exclusive lease waits and prevents writer starvation`() = runTest {
        val gate = SharedExclusiveGate()
        val shared1Entered = CompletableDeferred<Unit>()
        val shared2Entered = CompletableDeferred<Unit>()
        val releaseShared1 = CompletableDeferred<Unit>()
        val releaseShared2 = CompletableDeferred<Unit>()
        val exclusiveEntered = CompletableDeferred<Unit>()
        val releaseExclusive = CompletableDeferred<Unit>()
        val shared3Entered = CompletableDeferred<Unit>()

        val shared1 = launch {
            gate.withSharedLease {
                shared1Entered.complete(Unit)
                releaseShared1.await()
            }
        }
        val shared2 = launch {
            gate.withSharedLease {
                shared2Entered.complete(Unit)
                releaseShared2.await()
            }
        }
        runCurrent()
        assertTrue(shared1Entered.isCompleted)
        assertTrue(shared2Entered.isCompleted)

        val exclusive = launch {
            gate.withExclusiveLease {
                exclusiveEntered.complete(Unit)
                releaseExclusive.await()
            }
        }
        runCurrent()
        assertFalse(exclusiveEntered.isCompleted)

        // A new shared caller arriving behind the queued exclusive waiter must wait
        // so continuous shared leases cannot starve account transitions.
        val shared3 = launch {
            gate.withSharedLease {
                shared3Entered.complete(Unit)
            }
        }
        runCurrent()
        assertFalse(shared3Entered.isCompleted)

        releaseShared1.complete(Unit)
        runCurrent()
        assertFalse(exclusiveEntered.isCompleted)

        releaseShared2.complete(Unit)
        runCurrent()
        assertTrue(exclusiveEntered.isCompleted)
        assertFalse(shared3Entered.isCompleted)

        releaseExclusive.complete(Unit)
        runCurrent()
        assertTrue(shared3Entered.isCompleted)

        shared1.join()
        shared2.join()
        exclusive.join()
        shared3.join()
    }

    @Test
    fun `canceling a waiting or holding shared lease leaves gate usable`() = runTest {
        val gate = SharedExclusiveGate()
        val exclusiveEntered = CompletableDeferred<Unit>()
        val releaseExclusive = CompletableDeferred<Unit>()

        val exclusiveHolder = launch {
            gate.withExclusiveLease {
                exclusiveEntered.complete(Unit)
                releaseExclusive.await()
            }
        }
        runCurrent()
        assertTrue(exclusiveEntered.isCompleted)

        // Queued shared waiter is cancelled before being granted.
        val cancelledSharedWaiter = launch {
            gate.withSharedLease { }
        }
        runCurrent()
        cancelledSharedWaiter.cancel()
        cancelledSharedWaiter.join()

        releaseExclusive.complete(Unit)
        exclusiveHolder.join()

        // Active shared holder is cancelled while holding the lease.
        val activeSharedEntered = CompletableDeferred<Unit>()
        val activeSharedHolder = launch {
            gate.withSharedLease {
                activeSharedEntered.complete(Unit)
                CompletableDeferred<Unit>().await()
            }
        }
        runCurrent()
        assertTrue(activeSharedEntered.isCompleted)

        val nextExclusiveEntered = CompletableDeferred<Unit>()
        val nextExclusive = launch {
            gate.withExclusiveLease {
                nextExclusiveEntered.complete(Unit)
            }
        }
        runCurrent()
        assertFalse(nextExclusiveEntered.isCompleted)

        activeSharedHolder.cancel()
        activeSharedHolder.join()
        runCurrent()

        assertTrue(nextExclusiveEntered.isCompleted)
        nextExclusive.join()

        assertEquals("ok", gate.withSharedLease { "ok" })
    }

    @Test
    fun `canceling a waiting exclusive lease unblocks queued shared waiters behind it`() = runTest {
        val gate = SharedExclusiveGate()
        val shared1Entered = CompletableDeferred<Unit>()
        val releaseShared1 = CompletableDeferred<Unit>()

        val shared1 = launch {
            gate.withSharedLease {
                shared1Entered.complete(Unit)
                releaseShared1.await()
            }
        }
        runCurrent()
        assertTrue(shared1Entered.isCompleted)

        // Exclusive waiter blocks behind shared1.
        val cancelledExclusiveWaiter = launch {
            gate.withExclusiveLease { }
        }
        runCurrent()

        // Shared2 is queued behind the exclusive waiter.
        val shared2Entered = CompletableDeferred<Unit>()
        val shared2 = launch {
            gate.withSharedLease {
                shared2Entered.complete(Unit)
            }
        }
        runCurrent()
        assertFalse(shared2Entered.isCompleted)

        // Canceling the queued exclusive waiter must immediately unblock shared2.
        cancelledExclusiveWaiter.cancel()
        cancelledExclusiveWaiter.join()
        runCurrent()
        assertTrue(shared2Entered.isCompleted)

        releaseShared1.complete(Unit)
        shared1.join()
        shared2.join()

        // Subsequent exclusive lease still works cleanly.
        assertEquals("exclusive-ok", gate.withExclusiveLease { "exclusive-ok" })
    }

    @Test
    fun `canceling an active exclusive holder unblocks subsequent shared and exclusive callers`() = runTest {
        val gate = SharedExclusiveGate()
        val exclusiveEntered = CompletableDeferred<Unit>()

        val exclusiveHolder = launch {
            gate.withExclusiveLease {
                exclusiveEntered.complete(Unit)
                CompletableDeferred<Unit>().await()
            }
        }
        runCurrent()
        assertTrue(exclusiveEntered.isCompleted)

        val sharedEntered = CompletableDeferred<Unit>()
        val sharedWaiter = launch {
            gate.withSharedLease {
                sharedEntered.complete(Unit)
            }
        }
        runCurrent()
        assertFalse(sharedEntered.isCompleted)

        exclusiveHolder.cancel()
        exclusiveHolder.join()
        runCurrent()

        assertTrue(sharedEntered.isCompleted)
        sharedWaiter.join()

        assertEquals("next-exclusive", gate.withExclusiveLease { "next-exclusive" })
    }
}
