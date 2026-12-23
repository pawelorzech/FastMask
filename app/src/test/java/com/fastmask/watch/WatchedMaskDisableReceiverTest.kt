package com.fastmask.watch

import android.app.Application
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakeWatchedMaskAlertNotifier
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.mask
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WatchedMaskDisableReceiverTest {

    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    private fun receiver(
        watchedRepo: FakeWatchedMasksRepository,
        emailRepo: MaskedEmailRepository,
        appLockEnabled: Boolean = false,
        notifier: FakeWatchedMaskAlertNotifier = FakeWatchedMaskAlertNotifier(),
        tokenStore: WatchDisableTokenStore = WatchDisableTokenStore(),
        scope: TestScope,
        timeoutMs: Long = WatchedMaskDisableHandler.DEFAULT_DISABLE_TIMEOUT_MS,
    ): WatchedMaskDisableReceiver = WatchedMaskDisableReceiver().apply {
        disableHandler = WatchedMaskDisableHandler(
            watchedMasksRepository = watchedRepo,
            maskedEmailRepository = emailRepo,
            appLockSetting = FakeAppLockSetting(enabled = appLockEnabled),
            alertNotifier = notifier,
            disableTokenStore = tokenStore,
            timeoutMs = timeoutMs,
        )
        appScope = scope
    }

    private fun disableIntent(maskId: String, owner: String, nonce: String): Intent =
        Intent(app, WatchedMaskDisableReceiver::class.java)
            .putExtra(EXTRA_WATCH_MASK_ID, maskId)
            .putExtra(EXTRA_WATCH_OWNER, owner)
            .putExtra(EXTRA_WATCH_DISABLE_NONCE, nonce)

    @Test
    fun `keeps alert pending while executing and cancels only after confirmed server success`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var updateCalls = 0
        val emailRepo = object : MaskedEmailRepository by FakeMaskedEmailRepository() {
            override suspend fun updateMaskedEmail(
                id: String,
                params: UpdateMaskedEmailParams,
            ): Result<MaskedEmail?> {
                updateCalls++
                gate.await()
                return Result.success(mask(id = id, state = EmailState.DISABLED))
            }
        }
        val watchedRepo = FakeWatchedMasksRepository(
            initial = mapOf("m1" to 100L),
            currentOwner = "owner-a",
            currentGeneration = 1L,
        )
        val notifier = FakeWatchedMaskAlertNotifier()
        val tokenStore = WatchDisableTokenStore()
        val nonce = tokenStore.issue(maskId = "m1", owner = "owner-a")
        val sut = receiver(
            watchedRepo = watchedRepo,
            emailRepo = emailRepo,
            notifier = notifier,
            tokenStore = tokenStore,
            scope = this,
        )

        sut.dispatch(disableIntent("m1", "owner-a", nonce))
        runCurrent()

        assertEquals(listOf("m1"), notifier.pendingIds)
        assertTrue("Alert must NOT be cancelled before server confirms disable", notifier.cancelledIds.isEmpty())
        assertEquals(1, updateCalls)

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("m1"), notifier.cancelledIds)
        assertTrue(notifier.failureAlerts.isEmpty())
    }

    @Test
    fun `surfaces explicit failure notification with retry on API rejection without cancelling alert`() = runTest {
        val emailRepo = FakeMaskedEmailRepository(failure = IOException("server error"))
        val watchedRepo = FakeWatchedMasksRepository(
            initial = mapOf("m1" to 100L),
            currentOwner = "owner-a",
            currentGeneration = 1L,
        )
        val notifier = FakeWatchedMaskAlertNotifier()
        val tokenStore = WatchDisableTokenStore()
        val nonce = tokenStore.issue(maskId = "m1", owner = "owner-a")
        val sut = receiver(
            watchedRepo = watchedRepo,
            emailRepo = emailRepo,
            notifier = notifier,
            tokenStore = tokenStore,
            scope = this,
        )

        sut.dispatch(disableIntent("m1", "owner-a", nonce))
        advanceUntilIdle()

        assertEquals(1, emailRepo.updateCalls)
        assertTrue("Alert must NOT be cancelled on API failure", notifier.cancelledIds.isEmpty())
        assertEquals(
            listOf(FakeWatchedMaskAlertNotifier.FailureAlert("m1", "owner-a", unconfirmed = false)),
            notifier.failureAlerts,
        )
    }

    @Test
    fun `surfaces explicit unconfirmed state after timeout without cancelling alert`() = runTest {
        val emailRepo = object : MaskedEmailRepository by FakeMaskedEmailRepository() {
            override suspend fun updateMaskedEmail(
                id: String,
                params: UpdateMaskedEmailParams,
            ): Result<MaskedEmail?> {
                delay(20_000L)
                return Result.success(mask(id = id, state = EmailState.DISABLED))
            }
        }
        val watchedRepo = FakeWatchedMasksRepository(
            initial = mapOf("m1" to 100L),
            currentOwner = "owner-a",
            currentGeneration = 1L,
        )
        val notifier = FakeWatchedMaskAlertNotifier()
        val tokenStore = WatchDisableTokenStore()
        val nonce = tokenStore.issue(maskId = "m1", owner = "owner-a")
        val sut = receiver(
            watchedRepo = watchedRepo,
            emailRepo = emailRepo,
            notifier = notifier,
            tokenStore = tokenStore,
            scope = this,
            timeoutMs = 8_000L,
        )

        sut.dispatch(disableIntent("m1", "owner-a", nonce))
        advanceTimeBy(8_001L)
        advanceUntilIdle()

        assertTrue("Alert must NOT be cancelled on timeout", notifier.cancelledIds.isEmpty())
        assertEquals(
            listOf(FakeWatchedMaskAlertNotifier.FailureAlert("m1", "owner-a", unconfirmed = true)),
            notifier.failureAlerts,
        )
    }

    @Test
    fun `rejects stale account A action after account B sign-in without mutating B`() = runTest {
        val emailRepo = FakeMaskedEmailRepository()
        val watchedRepo = FakeWatchedMasksRepository(
            initial = mapOf("m1" to 100L),
            currentOwner = "owner-b",
            currentGeneration = 2L,
        )
        val notifier = FakeWatchedMaskAlertNotifier()
        val tokenStore = WatchDisableTokenStore()
        val staleNonce = tokenStore.issue(maskId = "m1", owner = "owner-a")
        val sut = receiver(
            watchedRepo = watchedRepo,
            emailRepo = emailRepo,
            notifier = notifier,
            tokenStore = tokenStore,
            scope = this,
        )

        sut.dispatch(disableIntent("m1", "owner-a", staleNonce))
        advanceUntilIdle()

        assertEquals("Stale A action must never mutate account B", 0, emailRepo.updateCalls)
        assertEquals(listOf("m1"), notifier.cancelledIds)
        assertTrue(notifier.failureAlerts.isEmpty())
    }

    @Test
    fun `refuses direct disable when App Lock is enabled at tap time and prompts unlock`() = runTest {
        val emailRepo = FakeMaskedEmailRepository()
        val watchedRepo = FakeWatchedMasksRepository(
            initial = mapOf("m1" to 100L),
            currentOwner = "owner-a",
            currentGeneration = 1L,
        )
        val notifier = FakeWatchedMaskAlertNotifier()
        val tokenStore = WatchDisableTokenStore()
        val nonce = tokenStore.issue(maskId = "m1", owner = "owner-a")
        val sut = receiver(
            watchedRepo = watchedRepo,
            emailRepo = emailRepo,
            appLockEnabled = true,
            notifier = notifier,
            tokenStore = tokenStore,
            scope = this,
        )

        sut.dispatch(disableIntent("m1", "owner-a", nonce))
        advanceUntilIdle()

        assertEquals("Locked session must not mutate mask without AppLockGate", 0, emailRepo.updateCalls)
        assertEquals(listOf("m1"), notifier.unlockRequiredIds)
        assertTrue(notifier.cancelledIds.isEmpty())
    }
}
