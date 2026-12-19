package com.fastmask.data.repository

import android.app.Activity
import com.fastmask.core.ApplicationScope
import com.fastmask.core.platform.ProPurchaseLauncher
import com.fastmask.core.runSuspendCatching
import com.fastmask.data.billing.BillingDataSource
import com.fastmask.data.billing.BillingErrorCode
import com.fastmask.data.billing.BillingPurchase
import com.fastmask.data.billing.BillingResponse
import com.fastmask.data.local.ProEntitlementStore
import com.fastmask.domain.analytics.MonetizationAnalytics
import com.fastmask.domain.analytics.MonetizationEvent
import com.fastmask.domain.model.ProStatus
import com.fastmask.domain.repository.ProProduct
import com.fastmask.domain.repository.ProPurchaseEvent
import com.fastmask.domain.repository.ProRepository
import com.fastmask.domain.repository.PurchaseLaunch
import com.fastmask.domain.repository.RefreshResult
import com.fastmask.domain.repository.RestoreResult
import com.fastmask.domain.review.ReviewTrigger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ProRepositoryImpl
    @Inject
    constructor(
        private val billing: BillingDataSource,
        private val store: ProEntitlementStore,
        private val analytics: MonetizationAnalytics,
        @ApplicationScope private val scope: CoroutineScope,
        private val reviewTrigger: ReviewTrigger,
    ) : ProRepository,
        ProPurchaseLauncher {
        private val _proStatus = MutableStateFlow(ProStatus.FREE)
        override val proStatus: StateFlow<ProStatus> = _proStatus.asStateFlow()

        private val _events = Channel<ProPurchaseEvent>(Channel.BUFFERED)
        override val events: Flow<ProPurchaseEvent> = _events.receiveAsFlow()

        override fun drainPendingEvents() {
            while (_events.tryReceive().isSuccess) { /* discard stale */ }
        }

        private val reconcileMutex = Mutex()

        // What is known to be on disk. Recorded only after a successful write (or read),
        // never when the in-memory status changes, so a failed write is retried by the
        // next reconciliation instead of being masked by the already-updated memory state.
        private var lastPersistedToken: String? = null
        private var lastPersistedStatus: ProStatus? = null

        private val seedJob =
            scope.launch {
                val read = runSuspendCatching { store.read() }
                val cached = read.getOrDefault(ProStatus.FREE)
                reconcileMutex.withLock {
                    if (read.isSuccess) lastPersistedStatus = cached
                    if (_proStatus.value == ProStatus.FREE) {
                        _proStatus.value = cached
                    }
                }
            }

        override suspend fun awaitCached() = seedJob.join()

        init {
            scope.launch {
                seedJob.join()
                billing.purchaseUpdates.collect { update ->
                    runSuspendCatching { handleUpdate(update) }
                }
            }
        }

        private suspend fun handleUpdate(update: BillingResponse<List<BillingPurchase>>) {
            when (update) {
                is BillingResponse.Ok -> handlePurchases(update.value, fromBuyFlow = true)
                is BillingResponse.Error ->
                    when (update.code) {
                        BillingErrorCode.USER_CANCELED -> {
                            analytics.track(MonetizationEvent.PURCHASE_CANCELLED)
                            _events.send(ProPurchaseEvent.Cancelled)
                        }
                        BillingErrorCode.ITEM_ALREADY_OWNED -> {
                            // Already owned on this Play account (e.g. bought on another device).
                            if (ownershipConfirmedByRefresh()) {
                                _events.send(ProPurchaseEvent.Completed)
                            } else {
                                _events.send(ProPurchaseEvent.Failed)
                            }
                        }
                        else -> {
                            analytics.track(
                                MonetizationEvent.PURCHASE_FAILED,
                                detail = update.code.name,
                            )
                            _events.send(ProPurchaseEvent.Failed)
                        }
                    }
            }
        }

        override suspend fun refresh(): RefreshResult {
            seedJob.join()
            return when (val response = billing.queryPurchases()) {
                is BillingResponse.Ok -> {
                    handlePurchases(response.value, fromBuyFlow = false)
                    RefreshResult.OK
                }
                is BillingResponse.Error -> {
                    if (response.code == BillingErrorCode.UNAVAILABLE) {
                        RefreshResult.UNAVAILABLE
                    } else {
                        RefreshResult.ERROR
                    }
                }
            }
        }

        private suspend fun ownershipConfirmedByRefresh(): Boolean {
            refresh()
            return _proStatus.value == ProStatus.PRO
        }

        override suspend fun getProduct(): ProProduct? =
            when (val response = billing.queryProduct(PRO_LIFETIME)) {
                is BillingResponse.Ok -> response.value
                is BillingResponse.Error -> null
            }

        override suspend fun purchase(activity: Activity): PurchaseLaunch {
            // An early tap must see the cached entitlement, not the FREE placeholder.
            seedJob.join()
            if (_proStatus.value == ProStatus.PRO) return PurchaseLaunch.ALREADY_OWNED
            analytics.track(MonetizationEvent.PURCHASE_STARTED)
            return when (val response = billing.launchBillingFlow(activity, PRO_LIFETIME)) {
                is BillingResponse.Ok -> PurchaseLaunch.LAUNCHED
                is BillingResponse.Error ->
                    when (response.code) {
                        BillingErrorCode.ITEM_ALREADY_OWNED -> {
                            if (ownershipConfirmedByRefresh()) {
                                PurchaseLaunch.ALREADY_OWNED
                            } else {
                                PurchaseLaunch.ERROR
                            }
                        }
                        BillingErrorCode.UNAVAILABLE -> PurchaseLaunch.UNAVAILABLE
                        else -> PurchaseLaunch.ERROR
                    }
            }
        }

        override suspend fun restore(): RestoreResult {
            val result = refresh()
            return when {
                result == RefreshResult.UNAVAILABLE -> RestoreResult.UNAVAILABLE
                result == RefreshResult.ERROR -> RestoreResult.ERROR
                _proStatus.value == ProStatus.PRO -> {
                    analytics.track(MonetizationEvent.PURCHASE_RESTORED)
                    RestoreResult.RESTORED
                }
                else -> RestoreResult.NOTHING_TO_RESTORE
            }
        }

        /**
         * Only `queryPurchases` ([fromBuyFlow] = false) is authoritative about
         * ABSENCE: the buy-flow listener reports the purchases of that update, not the
         * account's full holdings, so an OK update without our product must never
         * downgrade.
         */
        private suspend fun handlePurchases(
            purchases: List<BillingPurchase>,
            fromBuyFlow: Boolean,
        ) = reconcileMutex.withLock {
            val proPurchase = purchases.firstOrNull { PRO_LIFETIME in it.productIds }
            if (fromBuyFlow && proPurchase == null) {
                _events.send(ProPurchaseEvent.Failed)
                return@withLock
            }
            val previous = _proStatus.value
            var acknowledgeFailed = false

            val newStatus =
                when {
                    proPurchase == null -> ProStatus.FREE
                    proPurchase.isPurchased -> {
                        if (proPurchase.isAcknowledged) {
                            ProStatus.PRO
                        } else {
                            // Unlock only after Play confirms the acknowledgement; an
                            // unacknowledged purchase is refunded by Play in ~3 days.
                            // One attempt inside the lock; a failure schedules bounded retries
                            // OUTSIDE it, so a slow Play call never blocks refresh/restore/listener.
                            when (val ack = billing.acknowledge(proPurchase.purchaseToken)) {
                                is BillingResponse.Ok -> ProStatus.PRO
                                is BillingResponse.Error -> {
                                    // Charged but not yet acknowledged: stays locked, but this is
                                    // not a "payment pending" case and must not read as one.
                                    acknowledgeFailed = true
                                    analytics.track(
                                        MonetizationEvent.PURCHASE_FAILED,
                                        detail = "ACKNOWLEDGE_${ack.code.name}",
                                    )
                                    scheduleAcknowledgeRetries(proPurchase, fromBuyFlow)
                                    ProStatus.PENDING
                                }
                            }
                        }
                    }
                    proPurchase.isPending -> ProStatus.PENDING
                    else -> ProStatus.FREE
                }

            val token = proPurchase?.purchaseToken
            if (newStatus != previous || newStatus != lastPersistedStatus || token != lastPersistedToken) {
                _proStatus.value = newStatus
                runSuspendCatching {
                    store.write(newStatus, token)
                    lastPersistedStatus = newStatus
                    lastPersistedToken = token
                }.onFailure {
                    // Not recorded as persisted: retried on the next reconciliation.
                }
            }
            if (newStatus != previous) {
                when {
                    newStatus == ProStatus.PRO -> {
                        analytics.track(MonetizationEvent.ENTITLEMENT_ACTIVATED)
                        if (fromBuyFlow) {
                            analytics.track(MonetizationEvent.PURCHASE_COMPLETED)
                        }
                    }
                    previous == ProStatus.PRO -> analytics.track(MonetizationEvent.ENTITLEMENT_EXPIRED)
                }
            }

            if (fromBuyFlow) {
                when (newStatus) {
                    ProStatus.PRO -> {
                        _events.send(ProPurchaseEvent.Completed)
                        reviewTrigger.onProPurchased()
                    }
                    ProStatus.PENDING ->
                        if (acknowledgeFailed) {
                            _events.send(ProPurchaseEvent.AckFailed)
                        } else {
                            analytics.track(MonetizationEvent.PURCHASE_PENDING)
                            _events.send(ProPurchaseEvent.Pending)
                        }
                    ProStatus.FREE -> _events.send(ProPurchaseEvent.Failed)
                }
            }
        }

        private var ackRetryJob: Job? = null

        /**
         * Acknowledging can fail transiently right after a purchase (network, Play
         * service hiccup). The first attempt ran under [reconcileMutex]; the remaining
         * bounded attempts wait here, outside it. Pro stays locked until Play confirms:
         * only a successful acknowledge re-enters the reconcile path, with the purchase
         * marked acknowledged. Called with [reconcileMutex] held. If every attempt fails
         * the next reconciliation retries again anyway.
         */
        private fun scheduleAcknowledgeRetries(
            purchase: BillingPurchase,
            fromBuyFlow: Boolean,
        ) {
            if (ackRetryJob?.isActive == true) return
            ackRetryJob =
                scope.launch {
                    runSuspendCatching {
                        for (backoffMs in ACK_RETRY_BACKOFF_MS) {
                            delay(backoffMs)
                            // A refresh in the meantime may already have settled it.
                            if (_proStatus.value == ProStatus.PRO) return@runSuspendCatching
                            if (billing.acknowledge(purchase.purchaseToken) is BillingResponse.Ok) {
                                handlePurchases(listOf(purchase.copy(isAcknowledged = true)), fromBuyFlow)
                                return@runSuspendCatching
                            }
                        }
                    }
                }
        }

        companion object {
            /** Waits before attempts 2 and 3 (3 attempts in total). */
            internal val ACK_RETRY_BACKOFF_MS = longArrayOf(500L, 1_500L)
            const val PRO_LIFETIME = "pro_lifetime"
        }
    }
