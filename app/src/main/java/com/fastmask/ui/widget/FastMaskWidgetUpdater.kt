package com.fastmask.ui.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import androidx.core.os.BundleCompat
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidgetManager
import com.fastmask.R
import com.fastmask.core.ApplicationScope
import com.fastmask.core.IoDispatcher
import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.CachedSnapshotUpdate
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.PinnedMasksRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.WidgetSetting
import com.fastmask.ui.util.RelativeTime
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class WidgetSizeClass {
    COMPACT,
    EXPANDED,
}

internal data class PlacedWidget(
    val glanceId: GlanceId,
    val sizeClass: WidgetSizeClass,
)

internal data class PublishedWidgetState(
    val version: Long,
    val state: FastMaskWidgetState,
)

internal enum class CompactWidgetProjection {
    LOCKED,
    SIGNED_OUT,
    DEMO,
    READY,
}

internal sealed interface ExpandedWidgetProjection {
    data object Locked : ExpandedWidgetProjection
    data object SignedOut : ExpandedWidgetProjection
    data object Demo : ExpandedWidgetProjection
    data object CreateOnly : ExpandedWidgetProjection
    data class Empty(
        val updatedLabel: String?,
        val refreshStatus: WidgetRefreshStatus,
    ) : ExpandedWidgetProjection

    data class Populated(
        val masks: List<FastMaskWidgetMaskItem>,
        val updatedLabel: String?,
        val refreshStatus: WidgetRefreshStatus,
    ) : ExpandedWidgetProjection
}

internal fun FastMaskWidgetState.toCompactProjection(): CompactWidgetProjection = when (this) {
    FastMaskWidgetState.Locked -> CompactWidgetProjection.LOCKED
    FastMaskWidgetState.SignedOut -> CompactWidgetProjection.SIGNED_OUT
    FastMaskWidgetState.Demo -> CompactWidgetProjection.DEMO
    FastMaskWidgetState.CreateOnly,
    is FastMaskWidgetState.Empty,
    is FastMaskWidgetState.Populated,
    -> CompactWidgetProjection.READY
}

internal fun FastMaskWidgetState.toExpandedProjection(
    formatUpdatedLabel: (Instant) -> String,
): ExpandedWidgetProjection = when (this) {
    FastMaskWidgetState.Locked -> ExpandedWidgetProjection.Locked
    FastMaskWidgetState.SignedOut -> ExpandedWidgetProjection.SignedOut
    FastMaskWidgetState.Demo -> ExpandedWidgetProjection.Demo
    FastMaskWidgetState.CreateOnly -> ExpandedWidgetProjection.CreateOnly
    is FastMaskWidgetState.Empty -> ExpandedWidgetProjection.Empty(
        updatedLabel = cachedAt?.let(formatUpdatedLabel),
        refreshStatus = refreshStatus,
    )
    is FastMaskWidgetState.Populated -> ExpandedWidgetProjection.Populated(
        masks = masks,
        updatedLabel = cachedAt?.let(formatUpdatedLabel),
        refreshStatus = refreshStatus,
    )
}

internal fun FastMaskWidgetState.displaysFreshnessTimestamp(): Boolean =
    this is FastMaskWidgetState.Empty || this is FastMaskWidgetState.Populated

internal fun classifyWidgetSize(options: Bundle?): WidgetSizeClass {
    if (options == null) return WidgetSizeClass.EXPANDED
    val minExpandedWidth = FastMaskWidget.EXPANDED_SIZE.width.value
    val minExpandedHeight = FastMaskWidget.EXPANDED_SIZE.height.value

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val sizes = BundleCompat.getParcelableArrayList(
            options,
            AppWidgetManager.OPTION_APPWIDGET_SIZES,
            SizeF::class.java,
        )
        if (!sizes.isNullOrEmpty()) {
            for (size in sizes) {
                if (size.width <= 0f || size.height <= 0f) {
                    return WidgetSizeClass.EXPANDED
                }
                if (size.width >= minExpandedWidth && size.height >= minExpandedHeight) {
                    return WidgetSizeClass.EXPANDED
                }
            }
            return WidgetSizeClass.COMPACT
        }
    }

    val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
    val maxWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
    val minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
    val maxHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
    if ((minWidth <= 0 && maxWidth <= 0) || (minHeight <= 0 && maxHeight <= 0)) {
        return WidgetSizeClass.EXPANDED
    }

    val portraitWidth = if (minWidth > 0) minWidth else maxWidth
    val portraitHeight = if (maxHeight > 0) maxHeight else minHeight
    val landscapeWidth = if (maxWidth > 0) maxWidth else minWidth
    val landscapeHeight = if (minHeight > 0) minHeight else maxHeight

    val isExpanded = (portraitWidth >= minExpandedWidth && portraitHeight >= minExpandedHeight) ||
        (landscapeWidth >= minExpandedWidth && landscapeHeight >= minExpandedHeight)
    return if (isExpanded) WidgetSizeClass.EXPANDED else WidgetSizeClass.COMPACT
}

private suspend fun loadPlacedWidgets(context: Context): List<PlacedWidget> {
    val appWidgetManager = AppWidgetManager.getInstance(context) ?: return emptyList()
    val receiver = ComponentName(context, FastMaskWidgetReceiver::class.java)
    val placedIds = appWidgetManager.getAppWidgetIds(receiver)
    if (placedIds == null || placedIds.isEmpty()) return emptyList()

    val glanceManager = GlanceAppWidgetManager(context)
    val glanceIds = glanceManager.getGlanceIds(FastMaskWidget::class.java)
    return glanceIds.map { glanceId ->
        val sizeClass = runCatching {
            val appWidgetId = glanceManager.getAppWidgetId(glanceId)
            classifyWidgetSize(appWidgetManager.getAppWidgetOptions(appWidgetId))
        }.getOrDefault(WidgetSizeClass.EXPANDED)
        PlacedWidget(glanceId = glanceId, sizeClass = sizeClass)
    }
}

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
    private val sessionRepository: SessionRepository,
    private val appLockSetting: AppLockSetting,
    private val widgetSetting: WidgetSetting,
    private val pinnedMasksRepository: PinnedMasksRepository,
    private val loadState: suspend () -> FastMaskWidgetState,
    private val placedWidgets: suspend () -> List<PlacedWidget>,
    private val updateWidget: suspend (GlanceId) -> Unit,
    private val formatUpdatedLabel: (Instant) -> String,
    private val debounceWindowMs: Long = DEFAULT_DEBOUNCE_WINDOW_MS,
) {
    internal constructor(
        appScope: CoroutineScope,
        ioDispatcher: CoroutineDispatcher,
        maskedEmailRepository: MaskedEmailRepository,
        sessionRepository: SessionRepository,
        appLockSetting: AppLockSetting,
        widgetSetting: WidgetSetting,
        pinnedMasksRepository: PinnedMasksRepository,
        updateWidgets: suspend () -> Unit,
        debounceWindowMs: Long = DEFAULT_DEBOUNCE_WINDOW_MS,
    ) : this(
        appScope = appScope,
        ioDispatcher = ioDispatcher,
        maskedEmailRepository = maskedEmailRepository,
        sessionRepository = sessionRepository,
        appLockSetting = appLockSetting,
        widgetSetting = widgetSetting,
        pinnedMasksRepository = pinnedMasksRepository,
        loadState = legacyStateLoader(),
        placedWidgets = { listOf(PlacedWidget(LegacyGlanceId, WidgetSizeClass.EXPANDED)) },
        updateWidget = { updateWidgets() },
        formatUpdatedLabel = Instant::toString,
        debounceWindowMs = debounceWindowMs,
    )

    @Inject
    constructor(
        @ApplicationContext context: Context,
        @ApplicationScope appScope: CoroutineScope,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        maskedEmailRepository: MaskedEmailRepository,
        sessionRepository: SessionRepository,
        appLockSetting: AppLockSetting,
        widgetSetting: WidgetSetting,
        pinnedMasksRepository: PinnedMasksRepository,
        widgetStateLoader: FastMaskWidgetStateLoader,
    ) : this(
        appScope = appScope,
        ioDispatcher = ioDispatcher,
        maskedEmailRepository = maskedEmailRepository,
        sessionRepository = sessionRepository,
        appLockSetting = appLockSetting,
        widgetSetting = widgetSetting,
        pinnedMasksRepository = pinnedMasksRepository,
        loadState = widgetStateLoader::loadState,
        placedWidgets = { loadPlacedWidgets(context) },
        updateWidget = { glanceId -> FastMaskWidget().update(context, glanceId) },
        formatUpdatedLabel = { cachedAt ->
            context.getString(R.string.widget_updated_label, RelativeTime.format(context, cachedAt))
        },
    )

    private val observing = AtomicBoolean(false)
    private val pendingObserverRefresh = AtomicReference<Job?>(null)
    private val pendingObserverReason = AtomicReference<RefreshReason?>(null)
    private val topologyInvalidated = AtomicBoolean(false)
    private val refreshMutex = Mutex()
    private val lastDispatchedProjections = LinkedHashMap<GlanceId, RenderedWidgetProjection>()

    private val _refreshVersion = MutableStateFlow(0L)
    internal val refreshVersion: StateFlow<Long> = _refreshVersion.asStateFlow()

    private val _publishedState = MutableStateFlow<PublishedWidgetState?>(null)
    internal val publishedState: StateFlow<PublishedWidgetState?> = _publishedState.asStateFlow()

    private val _refreshStatus = MutableStateFlow(WidgetRefreshStatus())
    internal val refreshStatus: StateFlow<WidgetRefreshStatus> = _refreshStatus.asStateFlow()

    internal fun currentRefreshStatus(): WidgetRefreshStatus = _refreshStatus.value

    /**
     * Called when a widget is added, resized, or deleted so the next Glance composition and
     * refresh pass reload fresh state and reset cached per-widget diff projections.
     *
     * When [scheduleRefresh] is true (e.g. widget add or resize), also schedules a forced refresh
     * pass so an active Glance session whose options were updated in place receives a fresh
     * snapshot and version without waiting for an unrelated event.
     */
    internal fun onWidgetTopologyChanged(scheduleRefresh: Boolean = true) {
        topologyInvalidated.set(true)
        _publishedState.value = null
        if (scheduleRefresh) {
            scheduleObserverRefresh(RefreshReason.FORCE)
        }
    }

    internal suspend fun tryBeginRefresh(): Boolean {
        if (!tryAcquireRefresh()) return false
        try {
            refreshNow(RefreshReason.FULL)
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
        refreshNow(RefreshReason.FULL)
    }

    internal suspend fun finishRefreshFailure(error: WidgetRefreshError) {
        _refreshStatus.value = WidgetRefreshStatus(isRefreshing = false, error = error)
        refreshNow(RefreshReason.FULL)
    }

    internal suspend fun finishRefreshCancelled() {
        if (releaseRefreshOnCancel()) {
            refreshNow(RefreshReason.FULL)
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
            appLockSetting.appLockEnabled,
            widgetSetting.showAddresses,
            pinnedMasksRepository.pinnedIds,
        ) { session, locked, showAddresses, pinnedIds ->
            WidgetVisibilitySnapshot(session, locked, showAddresses, pinnedIds)
        }.distinctUntilChanged().map { RefreshReason.FULL }
        val cacheEvents = maskedEmailRepository.cachedSnapshotUpdateEvents.map { update ->
            when (update) {
                CachedSnapshotUpdate.CONTENT -> RefreshReason.FULL
                CachedSnapshotUpdate.FRESHNESS -> RefreshReason.FRESHNESS_ONLY
            }
        }
        appScope.launch(ioDispatcher) {
            merge(
                maskedEmailRepository.changes.map { RefreshReason.FULL },
                cacheEvents,
                visibility,
            ).collect { reason ->
                clearError()
                scheduleObserverRefresh(reason)
            }
        }
    }

    private fun mergePendingReason(reason: RefreshReason) {
        while (true) {
            val current = pendingObserverReason.get()
            val next = if (current == null || reason.ordinal > current.ordinal) reason else current
            if (pendingObserverReason.compareAndSet(current, next)) return
        }
    }

    private fun scheduleObserverRefresh(reason: RefreshReason) {
        mergePendingReason(reason)
        lateinit var nextJob: Job
        nextJob = appScope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
            if (debounceWindowMs > 0L) {
                delay(debounceWindowMs)
            }
            if (!pendingObserverRefresh.compareAndSet(nextJob, null)) return@launch
            val effectiveReason = pendingObserverReason.getAndSet(null) ?: RefreshReason.FULL
            executeRefresh(effectiveReason)
        }
        pendingObserverRefresh.getAndSet(nextJob)?.cancel()
        nextJob.start()
    }

    suspend fun refreshAll() {
        refreshNow(RefreshReason.FORCE)
    }

    private suspend fun refreshNow(reason: RefreshReason) {
        pendingObserverRefresh.getAndSet(null)?.cancel()
        pendingObserverReason.set(null)
        executeRefresh(reason)
    }

    private suspend fun executeRefresh(reason: RefreshReason) {
        refreshMutex.withLock {
            val placed = runSuspendCatching { placedWidgets() }.getOrElse { emptyList() }
            if (placed.isEmpty()) {
                lastDispatchedProjections.clear()
                return
            }

            val topologyReset = topologyInvalidated.getAndSet(false)
            val forceUpdate = reason == RefreshReason.FORCE || topologyReset
            if (forceUpdate) {
                lastDispatchedProjections.clear()
            }

            val placedIds = placed.mapTo(HashSet(placed.size)) { it.glanceId }
            lastDispatchedProjections.keys.retainAll(placedIds)

            if (reason == RefreshReason.FRESHNESS_ONLY && !forceUpdate) {
                val hasExpanded = placed.any { it.sizeClass == WidgetSizeClass.EXPANDED }
                if (!hasExpanded) {
                    return
                }
                val lastState = _publishedState.value?.state
                val allWidgetsTracked = placed.all { it.glanceId in lastDispatchedProjections }
                if (allWidgetsTracked && lastState != null && !lastState.displaysFreshnessTimestamp()) {
                    return
                }
            }

            val state = loadState()
            val compactProjection = RenderedWidgetProjection.Compact(state.toCompactProjection())
            val expandedProjection = RenderedWidgetProjection.Expanded(
                state.toExpandedProjection(formatUpdatedLabel),
            )

            val widgetsToUpdate = ArrayList<Pair<PlacedWidget, RenderedWidgetProjection>>(placed.size)
            for (widget in placed) {
                val nextProjection = when (widget.sizeClass) {
                    WidgetSizeClass.COMPACT -> compactProjection
                    WidgetSizeClass.EXPANDED -> expandedProjection
                }
                if (forceUpdate || lastDispatchedProjections[widget.glanceId] != nextProjection) {
                    widgetsToUpdate.add(widget to nextProjection)
                }
            }

            if (widgetsToUpdate.isEmpty()) {
                _publishedState.value = PublishedWidgetState(
                    version = _refreshVersion.value,
                    state = state,
                )
                return
            }

            val nextVersion = _refreshVersion.value + 1L
            _publishedState.value = PublishedWidgetState(version = nextVersion, state = state)
            _refreshVersion.value = nextVersion

            for ((widget, projection) in widgetsToUpdate) {
                val updated = runSuspendCatching { updateWidget(widget.glanceId) }.isSuccess
                if (updated) {
                    lastDispatchedProjections[widget.glanceId] = projection
                }
            }
        }
    }

    internal companion object {
        internal const val DEFAULT_DEBOUNCE_WINDOW_MS: Long = 50L

        private object LegacyGlanceId : GlanceId

        private fun legacyStateLoader(): suspend () -> FastMaskWidgetState {
            val sequence = AtomicLong(0L)
            return {
                val id = "legacy-${sequence.incrementAndGet()}"
                FastMaskWidgetState.Populated(
                    masks = listOf(FastMaskWidgetMaskItem(id = id, label = id, email = id)),
                )
            }
        }
    }

    private enum class RefreshReason {
        FRESHNESS_ONLY,
        FULL,
        FORCE,
    }

    private sealed interface RenderedWidgetProjection {
        data class Compact(val projection: CompactWidgetProjection) : RenderedWidgetProjection
        data class Expanded(val projection: ExpandedWidgetProjection) : RenderedWidgetProjection
    }

    private data class WidgetVisibilitySnapshot(
        val session: Session,
        val appLockEnabled: Boolean,
        val showAddresses: Boolean,
        val pinnedIds: Set<String>,
    )
}
