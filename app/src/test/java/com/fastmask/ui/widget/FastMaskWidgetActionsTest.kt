package com.fastmask.ui.widget

import com.fastmask.R
import com.fastmask.domain.error.AuthRejectedException
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.error.ServerErrorException
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FastMaskWidgetActionsTest {

    @Test
    fun `copy action copies shown mask and shows copied toast`() = runTest {
        val state = FastMaskWidgetState.Populated(
            masks = listOf(FastMaskWidgetMaskItem(id = "m1", label = "figma.com", email = "design@fastmail.com")),
        )
        var copiedEmail: String? = null
        var refreshCount = 0
        val toasts = mutableListOf<Int>()

        performCopyMaskAction(
            maskId = "m1",
            loadShownMask = { id -> state.masks.firstOrNull { it.id == id } },
            refreshAll = { refreshCount++ },
            copyAddress = { email ->
                copiedEmail = email
                true
            },
            showToast = { toasts += it },
        )

        assertEquals("design@fastmail.com", copiedEmail)
        assertEquals(0, refreshCount)
        assertEquals(listOf(R.string.widget_copied_toast), toasts)
    }

    @Test
    fun `copy action refreshes widgets and shows unavailable toast for stale or locked row`() = runTest {
        var copyCalled = false
        var refreshCount = 0
        val toasts = mutableListOf<Int>()

        performCopyMaskAction(
            maskId = "stale-id",
            loadShownMask = { null },
            refreshAll = { refreshCount++ },
            copyAddress = {
                copyCalled = true
                true
            },
            showToast = { toasts += it },
        )

        assertFalse(copyCalled)
        assertEquals(1, refreshCount)
        assertEquals(listOf(R.string.widget_mask_unavailable_toast), toasts)
    }

    @Test
    fun `copy action shows failure toast when clipboard write fails`() = runTest {
        val state = FastMaskWidgetState.Populated(
            masks = listOf(FastMaskWidgetMaskItem(id = "m1", label = "figma.com", email = "design@fastmail.com")),
        )
        var refreshCount = 0
        val toasts = mutableListOf<Int>()

        performCopyMaskAction(
            maskId = "m1",
            loadShownMask = { id -> state.masks.firstOrNull { it.id == id } },
            refreshAll = { refreshCount++ },
            copyAddress = { false },
            showToast = { toasts += it },
        )

        assertEquals(0, refreshCount)
        assertEquals(listOf(R.string.widget_copy_failed_toast), toasts)
    }

    @Test
    fun `refresh action ignores duplicate taps while a refresh is in progress`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var inFlight = false
        var fetchCalls = 0
        var successCalls = 0

        val first = async {
            performRefreshWidgetAction(
                mayRefresh = { true },
                tryBeginRefresh = {
                    if (inFlight) false else {
                        inFlight = true
                        true
                    }
                },
                fetchMasks = {
                    fetchCalls++
                    gate.await()
                    Result.success(Unit)
                },
                finishSuccess = {
                    inFlight = false
                    successCalls++
                },
                finishFailure = { error("Unexpected failure: $it") },
                finishCancelled = { inFlight = false },
                clearErrorAndRefresh = { error("Unexpected clear") },
            )
        }

        testScheduler.runCurrent()
        assertTrue(inFlight)
        assertEquals(1, fetchCalls)

        // Second overlapping tap should be ignored without calling fetchMasks again.
        performRefreshWidgetAction(
            mayRefresh = { true },
            tryBeginRefresh = {
                if (inFlight) false else {
                    inFlight = true
                    true
                }
            },
            fetchMasks = {
                fetchCalls++
                Result.success(Unit)
            },
            finishSuccess = { successCalls++ },
            finishFailure = { error("Unexpected failure: $it") },
            finishCancelled = { inFlight = false },
            clearErrorAndRefresh = { error("Unexpected clear") },
        )

        assertEquals(1, fetchCalls)

        gate.complete(Unit)
        first.await()
        assertFalse(inFlight)
        assertEquals(1, successCalls)
    }

    @Test
    fun `refresh action classifies offline, rate-limit, server, and auth errors`() = runTest {
        val cases = listOf(
            IOException("no network") to WidgetRefreshError(R.string.error_network, WidgetRefreshErrorAction.RETRY),
            RateLimitedException() to WidgetRefreshError(R.string.error_rate_limit, WidgetRefreshErrorAction.RETRY),
            ServerErrorException() to WidgetRefreshError(R.string.error_server, WidgetRefreshErrorAction.RETRY),
            AuthRejectedException() to WidgetRefreshError(R.string.error_auth, WidgetRefreshErrorAction.SIGN_IN),
        )

        for ((throwable, expected) in cases) {
            var recorded: WidgetRefreshError? = null
            performRefreshWidgetAction(
                mayRefresh = { true },
                tryBeginRefresh = { true },
                fetchMasks = { Result.failure<Unit>(throwable) },
                finishSuccess = { error("Unexpected success") },
                finishFailure = { recorded = it },
                finishCancelled = { error("Unexpected cancel") },
                clearErrorAndRefresh = { error("Unexpected clear") },
            )
            assertEquals(expected, recorded)
        }
    }

    @Test
    fun `refresh action fails closed when locked or signed out before or during fetch`() = runTest {
        var fetchCalls = 0
        var clearCalls = 0

        performRefreshWidgetAction(
            mayRefresh = { false },
            tryBeginRefresh = { true },
            fetchMasks = {
                fetchCalls++
                Result.success(Unit)
            },
            finishSuccess = { error("Unexpected success") },
            finishFailure = { error("Unexpected failure") },
            finishCancelled = { error("Unexpected cancel") },
            clearErrorAndRefresh = { clearCalls++ },
        )

        assertEquals(0, fetchCalls)
        assertEquals(1, clearCalls)

        // Becomes locked mid-flight: error is NOT recorded even if fetch failed.
        var allowed = true
        var recordedError: WidgetRefreshError? = null
        var finishedSuccess = false
        performRefreshWidgetAction(
            mayRefresh = { allowed },
            tryBeginRefresh = { true },
            fetchMasks = {
                allowed = false
                Result.failure<Unit>(IOException("offline"))
            },
            finishSuccess = { finishedSuccess = true },
            finishFailure = { recordedError = it },
            finishCancelled = { error("Unexpected cancel") },
            clearErrorAndRefresh = { error("Unexpected clear") },
        )

        assertNull(recordedError)
        assertTrue(finishedSuccess)
    }

    @Test
    fun `refresh action clears busy state when cancelled mid-flight`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var cancelledCalls = 0

        val job = async {
            performRefreshWidgetAction(
                mayRefresh = { true },
                tryBeginRefresh = { true },
                fetchMasks = {
                    gate.await()
                    Result.success(Unit)
                },
                finishSuccess = { error("Unexpected success") },
                finishFailure = { error("Unexpected failure") },
                finishCancelled = { cancelledCalls++ },
                clearErrorAndRefresh = { error("Unexpected clear") },
            )
        }

        testScheduler.runCurrent()
        job.cancelAndJoin()
        assertEquals(1, cancelledCalls)
    }

    @Test
    fun `refresh action cancels cleanly when cancelled inside tryBeginRefresh`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var fetchCalls = 0
        var cancelledCalls = 0

        val job = async {
            performRefreshWidgetAction(
                mayRefresh = { true },
                tryBeginRefresh = {
                    gate.await()
                    true
                },
                fetchMasks = {
                    fetchCalls++
                    Result.success(Unit)
                },
                finishSuccess = { error("Unexpected success") },
                finishFailure = { error("Unexpected failure") },
                finishCancelled = { cancelledCalls++ },
                clearErrorAndRefresh = { error("Unexpected clear") },
            )
        }

        testScheduler.runCurrent()
        job.cancelAndJoin()
        assertEquals(0, fetchCalls)
        assertEquals(0, cancelledCalls)
    }

    @Test
    fun `refresh action releases busy state when post-acquisition check throws`() = runTest {
        var checks = 0
        var cancelledCalls = 0

        val thrown = runCatching {
            performRefreshWidgetAction(
                mayRefresh = {
                    checks++
                    if (checks == 1) true else error("unexpected state")
                },
                tryBeginRefresh = { true },
                fetchMasks = { Result.success(Unit) },
                finishSuccess = { error("Unexpected success") },
                finishFailure = { error("Unexpected failure") },
                finishCancelled = { cancelledCalls++ },
                clearErrorAndRefresh = { error("Unexpected clear") },
            )
        }.exceptionOrNull()

        assertTrue(thrown is IllegalStateException)
        assertEquals(1, cancelledCalls)
    }
}
