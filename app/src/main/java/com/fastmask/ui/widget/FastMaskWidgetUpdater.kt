package com.fastmask.ui.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.glance.appwidget.updateAll
import com.fastmask.core.ApplicationScope
import com.fastmask.core.IoDispatcher
import com.fastmask.core.runSuspendCatching
import com.fastmask.data.local.AppLockStore
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.PinnedMasksRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.WidgetSetting
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Keeps all placed [FastMaskWidget] instances synchronized with mask mutations,
 * cache updates, pinned mask changes, sign-out / session changes, App Lock and
 * the address list switch.
 */
@Singleton
class FastMaskWidgetUpdater internal constructor(
    private val appScope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val maskedEmailRepository: MaskedEmailRepository,
    private val maskedEmailCache: MaskedEmailCache,
    private val sessionRepository: SessionRepository,
    private val appLockStore: AppLockStore,
    private val widgetSetting: WidgetSetting,
    private val pinnedMasksRepository: PinnedMasksRepository,
    private val updateWidgets: suspend () -> Unit,
    private val debounceWindowMs: Long = DEFAULT_DEBOUNCE_WINDOW_MS,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @ApplicationScope appScope: CoroutineScope,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        maskedEmailRepository: MaskedEmailRepository,
        maskedEmailCache: MaskedEmailCache,
        sessionRepository: SessionRepository,
        appLockStore: AppLockStore,
        widgetSetting: WidgetSetting,
        pinnedMasksRepository: PinnedMasksRepository,
    ) : this(
        appScope = appScope,
        ioDispatcher = ioDispatcher,
        maskedEmailRepository = maskedEmailRepository,
        maskedEmailCache = maskedEmailCache,
        sessionRepository = sessionRepository,
        appLockStore = appLockStore,
        widgetSetting = widgetSetting,
        pinnedMasksRepository = pinnedMasksRepository,
        updateWidgets = {
            // Nothing placed (the common case): leave Glance and WorkManager alone.
            val receiver = ComponentName(context, FastMaskWidgetReceiver::class.java)
            val placed = AppWidgetManager.getInstance(context)?.getAppWidgetIds(receiver)
            if (placed != null && placed.isNotEmpty()) FastMaskWidget().updateAll(context)
        },
    )

    private val observing = AtomicBoolean(false)
    private val pendingObserverRefresh = AtomicReference<Job?>(null)
    private val refreshMutex = Mutex()

    private val _refreshVersion = MutableStateFlow(0L)
    internal val refreshVersion: StateFlow<Long> = _refreshVersion.asStateFlow()

    private val _refreshStatus = MutableStateFlow(WidgetRefreshStatus())
    internal val refreshStatus: StateFlow<WidgetRefreshStatus> = _refreshStatus.asStateFlow()

    internal fun currentRefreshStatus(): WidgetRefreshStatus = _refreshStatus.value

    internal suspend fun tryBeginRefresh(): Boolean {
        if (!tryAcquireRefresh()) return false
        try {
            refreshAll()
            return true
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                finishRefreshCancelled()
            }
            throw t
        }
    }

    internal suspend fun finishRefreshSuccess() {
        _refreshStatus.value = WidgetRefreshStatus(isRefreshing = false, error = null)
        refreshAll()
    }

    internal suspend fun finishRefreshFailure(error: WidgetRefreshError) {
        _refreshStatus.value = WidgetRefreshStatus(isRefreshing = false, error = error)
        refreshAll()
    }

    internal suspend fun finishRefreshCancelled() {
        if (releaseRefreshOnCancel()) {
            refreshAll()
        }
    }

    internal fun clearError() {
        _refreshStatus.update { status ->
            if (status.error == null) status else status.copy(error = null)
        }
    }

    private fun tryAcquireRefresh(): Boolean {
        while (true) {
            val current = _refreshStatus.value
            if (current.isRefreshing) return false
            if (_refreshStatus.compareAndSet(current, current.copy(isRefreshing = true))) {
                return true
            }
        }
    }

    private fun releaseRefreshOnCancel(): Boolean {
        while (true) {
            val current = _refreshStatus.value
            if (!current.isRefreshing) return false
            if (_refreshStatus.compareAndSet(current, current.copy(isRefreshing = false))) {
                return true
            }
        }
    }

    fun startObserving() {
        if (!observing.compareAndSet(false, true)) return
        // Everything that decides whether an address may be on screen. The first value
        // refreshes too, so a widget drawn before the process died cannot stay stale.
        val visibility = combine(
            sessionRepository.session,
            appLockStore.appLockEnabled,
            widgetSetting.showAddresses,
            pinnedMasksRepository.pinnedIds,
        ) { session, locked, showAddresses, pinnedIds ->
            WidgetVisibilitySnapshot(session, locked, showAddresses, pinnedIds)
        }.distinctUntilChanged().map { }
        appScope.launch(ioDispatcher) {
            merge(
                maskedEmailRepository.changes.map { },
                maskedEmailCache.snapshotUpdates,
                visibility,
            ).conflate().collect {
                clearError()
                scheduleObserverRefresh()
            }
        }
    }

    private fun scheduleObserverRefresh() {
        lateinit var nextJob: Job
        nextJob = appScope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
            if (debounceWindowMs > 0L) {
                delay(debounceWindowMs)
            }
            if (!pendingObserverRefresh.compareAndSet(nextJob, null)) return@launch
            executeRefresh()
        }
        pendingObserverRefresh.getAndSet(nextJob)?.cancel()
        nextJob.start()
    }

    suspend fun refreshAll() {
        pendingObserverRefresh.getAndSet(null)?.cancel()
        executeRefresh()
    }

    private suspend fun executeRefresh() {
        refreshMutex.withLock {
            _refreshVersion.update { it + 1L }
            runSuspendCatching { updateWidgets() }
        }
    }

    internal companion object {
        internal const val DEFAULT_DEBOUNCE_WINDOW_MS: Long = 50L
    }

    private data class WidgetVisibilitySnapshot(
        val session: Session,
        val appLockEnabled: Boolean,
        val showAddresses: Boolean,
        val pinnedIds: Set<String>,
    )
}
