package com.fastmask.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleFlightTest {
    @Test
    fun `a start that throws does not wedge later requests`() =
        runTest {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val ran = mutableListOf<Int>()
            var failNext = true
            val flight =
                SingleFlight<Int>(
                    scope = scope,
                    merge = { _, new -> new },
                    start = { arg ->
                        if (failNext) {
                            failNext = false
                            error("start failed")
                        }
                        suspend { ran += arg }
                    },
                )

            runCatching { flight.request(1) }
            flight.request(2)

            assertEquals(listOf(2), ran)
        }

    @Test
    fun `a body that throws still runs the queued request`() =
        runTest {
            val scope =
                CoroutineScope(
                    SupervisorJob() + UnconfinedTestDispatcher(testScheduler) + CoroutineExceptionHandler { _, _ -> },
                )
            val gate = CompletableDeferred<Unit>()
            val ran = mutableListOf<Int>()
            val flight =
                SingleFlight<Int>(
                    scope = scope,
                    merge = { _, new -> new },
                    start = { arg ->
                        suspend {
                            if (arg == 1) gate.await()
                            ran += arg
                        }
                    },
                )

            flight.request(1)
            flight.request(2)
            gate.completeExceptionally(IllegalStateException("boom"))

            assertEquals(listOf(2), ran)
            assertTrue(scope.coroutineContext[kotlinx.coroutines.Job]!!.isActive)
        }

    @Test
    fun `requests during a flight are merged into one follow-up`() =
        runTest {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val gate = CompletableDeferred<Unit>()
            val ran = mutableListOf<Int>()
            val flight =
                SingleFlight<Int>(
                    scope = scope,
                    merge = { queued, new -> queued + new },
                    start = { arg ->
                        suspend {
                            if (arg == 1) gate.await()
                            ran += arg
                        }
                    },
                )

            flight.request(1)
            flight.request(10)
            flight.request(20)
            gate.complete(Unit)

            assertEquals(listOf(1, 30), ran)
        }
}
