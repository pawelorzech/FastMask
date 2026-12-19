package com.fastmask.ui.pro

import android.app.Activity
import androidx.lifecycle.SavedStateHandle
import com.fastmask.domain.analytics.MonetizationEvent
import com.fastmask.domain.model.ProStatus
import com.fastmask.domain.repository.ProPurchaseEvent
import com.fastmask.domain.repository.PurchaseLaunch
import com.fastmask.domain.repository.RestoreResult
import com.fastmask.testutil.FakeMonetizationAnalytics
import com.fastmask.testutil.FakeProRepository
import com.fastmask.testutil.MainDispatcherRule
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = FakeProRepository()
    private val analytics = FakeMonetizationAnalytics()
    private val activity = mockk<Activity>(relaxed = true)

    private fun viewModel(source: String = "settings") =
        ProViewModel(
            proRepository = repository,
            purchaseLauncher = repository,
            analytics = analytics,
            savedStateHandle = SavedStateHandle(mapOf("source" to source)),
        )

    @Test
    fun `stale events buffered before the paywall opened are drained not replayed`() =
        runTest {
            // A purchase resolution from a long-closed session must not fire a
            // snackbar days later — entitlement state travels via proStatus.
            repository.eventsChannel.trySend(ProPurchaseEvent.Cancelled)
            val vm = viewModel()
            advanceUntilIdle()

            assertEquals(1, repository.drainCalls)
            val events = mutableListOf<ProUiEvent>()
            val job = launch { vm.events.collect { events.add(it) } }
            advanceUntilIdle()
            assertEquals(emptyList<ProUiEvent>(), events)
            job.cancel()
        }

    @Test
    fun `paywall view is tracked with its source`() =
        runTest {
            viewModel(source = "accent")
            assertEquals(
                listOf(FakeMonetizationAnalytics.Tracked(MonetizationEvent.PAYWALL_VIEWED, "accent", null)),
                analytics.tracked,
            )
        }

    @Test
    fun `product loads into READY state with formatted price`() =
        runTest {
            val vm = viewModel()
            advanceUntilIdle()

            assertEquals(ProductState.READY, vm.uiState.value.productState)
            assertEquals(
                "€4.99",
                vm.uiState.value.product
                    ?.formattedPrice,
            )
            assertEquals(1, repository.refreshCalls)
        }

    @Test
    fun `missing product yields UNAVAILABLE state`() =
        runTest {
            repository.product = null
            val vm = viewModel()
            advanceUntilIdle()

            assertEquals(ProductState.UNAVAILABLE, vm.uiState.value.productState)
        }

    @Test
    fun `rapid double tap launches exactly one purchase flow`() =
        runTest {
            val vm = viewModel()
            advanceUntilIdle()

            // Both taps land before the coroutine dispatches — the synchronous
            // in-flight guard must absorb the second one.
            vm.buy(activity)
            vm.buy(activity)
            advanceUntilIdle()

            assertEquals(1, repository.purchaseCalls)
        }

    @Test
    fun `unavailable billing surfaces BillingUnavailable and clears in-flight`() =
        runTest {
            repository.purchaseLaunch = PurchaseLaunch.UNAVAILABLE
            val vm = viewModel()
            advanceUntilIdle()

            vm.buy(activity)
            advanceUntilIdle()

            assertEquals(ProUiEvent.BillingUnavailable, vm.events.first())
            assertFalse(vm.uiState.value.purchaseInFlight)
        }

    @Test
    fun `repository Completed event becomes PurchaseCompleted and clears in-flight`() =
        runTest {
            val vm = viewModel()
            advanceUntilIdle()

            vm.buy(activity)
            advanceUntilIdle()
            repository.eventsChannel.send(ProPurchaseEvent.Completed)
            advanceUntilIdle()

            assertEquals(ProUiEvent.PurchaseCompleted, vm.events.first())
            assertFalse(vm.uiState.value.purchaseInFlight)
        }

    @Test
    fun `AckFailed event gets its own activation message, not the pending one`() =
        runTest {
            val vm = viewModel()
            advanceUntilIdle()

            vm.buy(activity)
            advanceUntilIdle()
            repository.eventsChannel.send(ProPurchaseEvent.AckFailed)
            advanceUntilIdle()

            val event = vm.events.first()
            assertEquals(ProUiEvent.PurchaseActivating, event)
            assertFalse(event == ProUiEvent.PurchasePending)
            assertFalse(vm.uiState.value.purchaseInFlight)
        }

    @Test
    fun `pro status flows into ui state`() =
        runTest {
            val vm = viewModel()
            advanceUntilIdle()

            repository.statusFlow.value = ProStatus.PRO
            advanceUntilIdle()

            assertEquals(ProStatus.PRO, vm.uiState.value.status)
        }

    // --- the "you are Pro" celebration ---------------------------------------

    @Test
    fun `an owner whose entitlement loads after the screen opened does not celebrate`() =
        runTest {
            val vm = viewModel()
            advanceUntilIdle()

            // The cached entitlement is seeded asynchronously: FREE first, then PRO.
            repository.statusFlow.value = ProStatus.PRO
            advanceUntilIdle()

            assertEquals(ProStatus.PRO, vm.uiState.value.status)
            assertFalse(vm.uiState.value.celebrate)
        }

    @Test
    fun `a purchase completed during this screen session celebrates`() =
        runTest {
            val vm = viewModel()
            advanceUntilIdle()

            vm.buy(activity)
            advanceUntilIdle()
            repository.statusFlow.value = ProStatus.PRO
            repository.eventsChannel.send(ProPurchaseEvent.Completed)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.celebrate)
        }

    @Test
    fun `restoring an existing purchase does not celebrate`() =
        runTest {
            repository.restoreResult = RestoreResult.RESTORED
            val vm = viewModel()
            advanceUntilIdle()

            vm.restore()
            repository.statusFlow.value = ProStatus.PRO
            advanceUntilIdle()

            assertFalse(vm.uiState.value.celebrate)
        }

    @Test
    fun `restore outcomes map to ui events`() =
        runTest {
            repository.restoreResult = RestoreResult.NOTHING_TO_RESTORE
            val vm = viewModel()
            advanceUntilIdle()

            vm.restore()
            advanceUntilIdle()

            assertEquals(ProUiEvent.NothingToRestore, vm.events.first())
        }

    @Test
    fun `paywall close is tracked from onCleared so gesture back counts too`() =
        runTest {
            val vm = viewModel()
            advanceUntilIdle()

            // onCleared is framework-invoked; clearing the owning store is the
            // public path that triggers it (same as any paywall dismissal).
            androidx.lifecycle.ViewModelStore().apply {
                put("vm", vm)
                clear()
            }

            assertEquals(
                MonetizationEvent.PAYWALL_CLOSED,
                analytics.tracked.last().event,
            )
        }

    // --- purchase / restore exclusion, stuck spinner, celebration ---

    @Test
    fun `restore is ignored while a purchase is in flight`() =
        runTest {
            repository.restoreResult = RestoreResult.NOTHING_TO_RESTORE
            val vm = viewModel()
            advanceUntilIdle()
            val events = mutableListOf<ProUiEvent>()
            val job = launch { vm.events.collect { events.add(it) } }

            vm.buy(activity)
            advanceUntilIdle()
            vm.restore()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.restoreInFlight)
            assertEquals(emptyList<ProUiEvent>(), events)
            job.cancel()
        }

    @Test
    fun `purchase is ignored while a restore is in flight`() =
        runTest {
            val vm = viewModel()
            advanceUntilIdle()

            vm.restore()
            vm.buy(activity)
            advanceUntilIdle()

            assertEquals(0, repository.purchaseCalls)
            assertFalse(vm.uiState.value.purchaseInFlight)
        }

    @Test
    fun `buy spinner is released when the screen resumes without an outcome`() =
        runTest {
            val vm = viewModel()
            advanceUntilIdle()
            vm.buy(activity)
            advanceUntilIdle()
            assertTrue(vm.uiState.value.purchaseInFlight)

            vm.onScreenResumed()
            advanceTimeBy(PLAY_RESULT_GRACE_MS - 1)
            assertTrue(vm.uiState.value.purchaseInFlight)
            advanceUntilIdle()

            assertFalse(vm.uiState.value.purchaseInFlight)
        }

    @Test
    fun `resuming before any purchase was launched changes nothing`() =
        runTest {
            val vm = viewModel()
            advanceUntilIdle()

            vm.onScreenResumed()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.purchaseInFlight)
            assertFalse(vm.uiState.value.celebrate)
        }

    @Test
    fun `already owned answer to a buy tap celebrates`() =
        runTest {
            repository.purchaseLaunch = PurchaseLaunch.ALREADY_OWNED
            val vm = viewModel()
            advanceUntilIdle()

            vm.buy(activity)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.celebrate)
            assertFalse(vm.uiState.value.purchaseInFlight)
        }

    @Test
    fun `already owned answer from an existing owner does not celebrate`() =
        runTest {
            repository.statusFlow.value = ProStatus.PRO
            repository.purchaseLaunch = PurchaseLaunch.ALREADY_OWNED
            val vm = viewModel()
            advanceUntilIdle()

            vm.buy(activity)
            advanceUntilIdle()

            assertFalse(vm.uiState.value.celebrate)
            assertFalse(vm.uiState.value.purchaseInFlight)
        }

    @Test
    fun `a stale resume timer cannot clear the spinner of a second purchase sheet`() =
        runTest {
            val vm = viewModel()
            advanceUntilIdle()
            vm.buy(activity)
            advanceUntilIdle()
            vm.onScreenResumed()
            advanceTimeBy(PLAY_RESULT_GRACE_MS - 100)
            // The first sheet ends in a cancel, then the user taps buy again right before the timer.
            repository.eventsChannel.send(ProPurchaseEvent.Cancelled)
            advanceTimeBy(10)
            vm.buy(activity)
            advanceTimeBy(10)
            assertTrue(vm.uiState.value.purchaseInFlight)

            advanceTimeBy(200)

            assertTrue(vm.uiState.value.purchaseInFlight)
        }
}
