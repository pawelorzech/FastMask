package com.fastmask.search

import com.fastmask.core.ApplicationScope
import com.fastmask.core.IoDispatcher
import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.SystemSearchIndexStatus
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SystemSearchIndexer
import com.fastmask.domain.repository.SystemSearchSetting
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Keeps the on-device AppSearch index (API 31+) and dynamic shortcuts (API 26+) synchronized
 * with active masks, and purges both immediately whenever System search is turned off,
 * App Lock turns on, demo mode activates, or the user signs out.
 */
@Singleton
class SystemSearchIndexUpdater internal constructor(
    private val appScope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val maskedEmailRepository: MaskedEmailRepository,
    private val sessionRepository: SessionRepository,
    private val appLockSetting: AppLockSetting,
    private val systemSearchSetting: SystemSearchSetting,
    private val appSearchStore: MaskAppSearchStore,
    private val shortcutPublisher: MaskDynamicShortcutPublisher,
    private val now: () -> Instant = Instant::now,
    private val debounceWindowMs: Long = DEFAULT_DEBOUNCE_WINDOW_MS,
) : SystemSearchIndexer {

    @Inject
    constructor(
        @ApplicationScope appScope: CoroutineScope,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        maskedEmailRepository: MaskedEmailRepository,
        sessionRepository: SessionRepository,
        appLockSetting: AppLockSetting,
        systemSearchSetting: SystemSearchSetting,
        appSearchStore: MaskAppSearchStore,
        shortcutPublisher: MaskDynamicShortcutPublisher,
    ) : this(
        appScope = appScope,
        ioDispatcher = ioDispatcher,
        maskedEmailRepository = maskedEmailRepository,
        sessionRepository = sessionRepository,
        appLockSetting = appLockSetting,
        systemSearchSetting = systemSearchSetting,
        appSearchStore = appSearchStore,
        shortcutPublisher = shortcutPublisher,
        now = Instant::now,
        debounceWindowMs = DEFAULT_DEBOUNCE_WINDOW_MS,
    )

    private val observing = AtomicBoolean(false)
    private val pendingObserverSync = AtomicReference<Job?>(null)
    private val syncMutex = Mutex()

    private val _status = MutableStateFlow(SystemSearchIndexStatus())
    override val status: StateFlow<SystemSearchIndexStatus> = _status.asStateFlow()

    fun startObserving() {
        if (!observing.compareAndSet(false, true)) return
        val eligibility = combine(
            sessionRepository.session,
            sessionRepository.accountGenerationFlow,
            appLockSetting.appLockEnabled,
            systemSearchSetting.enabled,
        ) { session, generation, appLockEnabled, searchEnabled ->
            if (session == Session.ACCOUNT && !appLockEnabled && searchEnabled) {
                EligibilityState.Eligible(generation)
            } else {
                EligibilityState.Ineligible
            }
        }.distinctUntilChanged()

        appScope.launch(ioDispatcher) {
            merge(
                eligibility.map { state -> SyncTrigger.PolicyChanged(state is EligibilityState.Eligible) },
                maskedEmailRepository.changes.map { SyncTrigger.MasksChanged },
                maskedEmailRepository.cachedSnapshotUpdates.map { SyncTrigger.MasksChanged },
            ).conflate().collect { trigger ->
                when (trigger) {
                    is SyncTrigger.PolicyChanged -> {
                        if (!trigger.eligible) {
                            purge()
                        } else {
                            scheduleObserverSync()
                        }
                    }
                    SyncTrigger.MasksChanged -> scheduleObserverSync()
                }
            }
        }
    }

    private fun scheduleObserverSync() {
        lateinit var nextJob: Job
        nextJob = appScope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
            if (debounceWindowMs > 0L) {
                delay(debounceWindowMs)
            }
            if (!pendingObserverSync.compareAndSet(nextJob, null)) return@launch
            executeSync(allowNetworkFallback = false)
        }
        pendingObserverSync.getAndSet(nextJob)?.cancel()
        nextJob.start()
    }

    override suspend fun reindexNow() = withContext(ioDispatcher) {
        pendingObserverSync.getAndSet(null)?.cancel()
        executeSync(allowNetworkFallback = true)
    }

    override suspend fun purge() = withContext(ioDispatcher) {
        pendingObserverSync.getAndSet(null)?.cancel()
        syncMutex.withLock {
            clearAllLocked()
        }
    }

    private suspend fun executeSync(allowNetworkFallback: Boolean) {
        syncMutex.withLock {
            val beforeSnapshot = sessionRepository.currentSnapshot()
            val beforeLocked = runSuspendCatching { appLockSetting.appLockEnabled.first() }.getOrDefault(true)
            val beforeEnabled = runSuspendCatching { systemSearchSetting.enabled.first() }.getOrDefault(false)
            if (beforeSnapshot.session != Session.ACCOUNT || beforeLocked || !beforeEnabled) {
                clearAllLocked()
                return
            }

            _status.update { it.copy(isIndexing = true) }
            try {
                val cached = runSuspendCatching { maskedEmailRepository.cachedMaskedEmails()?.masks }.getOrNull()
                val allMasks = cached ?: if (allowNetworkFallback) {
                    runSuspendCatching { maskedEmailRepository.getMaskedEmails().getOrNull() }.getOrNull().orEmpty()
                } else {
                    emptyList()
                }

                // Re-verify eligibility and account generation before writing to system surfaces.
                val afterSnapshot = sessionRepository.currentSnapshot()
                val afterLocked = runSuspendCatching { appLockSetting.appLockEnabled.first() }.getOrDefault(true)
                val afterEnabled = runSuspendCatching { systemSearchSetting.enabled.first() }.getOrDefault(false)
                if (afterSnapshot.session != Session.ACCOUNT ||
                    afterSnapshot.accountGeneration != beforeSnapshot.accountGeneration ||
                    afterLocked ||
                    !afterEnabled
                ) {
                    clearAllLocked()
                    return
                }

                val activeMasks = allMasks.filter { it.isActive }
                runSuspendCatching { appSearchStore.replaceAll(activeMasks) }
                runSuspendCatching { shortcutPublisher.publish(activeMasks) }
                _status.value = SystemSearchIndexStatus(
                    indexedCount = activeMasks.size,
                    isIndexing = false,
                    lastIndexedAt = now(),
                )
            } finally {
                _status.update { if (it.isIndexing) it.copy(isIndexing = false) else it }
            }
        }
    }

    private suspend fun clearAllLocked() {
        runSuspendCatching { appSearchStore.clear() }
        runSuspendCatching { shortcutPublisher.clear() }
        _status.value = SystemSearchIndexStatus(
            indexedCount = 0,
            isIndexing = false,
            lastIndexedAt = null,
        )
    }

    private sealed interface SyncTrigger {
        data class PolicyChanged(val eligible: Boolean) : SyncTrigger
        data object MasksChanged : SyncTrigger
    }

    private sealed interface EligibilityState {
        data object Ineligible : EligibilityState
        data class Eligible(val accountGeneration: Long) : EligibilityState
    }

    internal companion object {
        internal const val DEFAULT_DEBOUNCE_WINDOW_MS: Long = 50L
    }
}
