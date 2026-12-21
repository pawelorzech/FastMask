package com.fastmask.ui.widget

import android.content.Context
import androidx.glance.appwidget.updateAll
import com.fastmask.core.ApplicationScope
import com.fastmask.core.IoDispatcher
import com.fastmask.core.runSuspendCatching
import com.fastmask.data.local.AppLockStore
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.SessionRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Keeps all placed [FastMaskWidget] instances synchronized with mask mutations,
 * cache updates, sign-out / session changes, and App Lock state changes.
 */
@Singleton
class FastMaskWidgetUpdater internal constructor(
    private val appScope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val maskedEmailRepository: MaskedEmailRepository,
    private val maskedEmailCache: MaskedEmailCache,
    private val sessionRepository: SessionRepository,
    private val appLockStore: AppLockStore,
    private val updateWidgets: suspend () -> Unit,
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
    ) : this(
        appScope = appScope,
        ioDispatcher = ioDispatcher,
        maskedEmailRepository = maskedEmailRepository,
        maskedEmailCache = maskedEmailCache,
        sessionRepository = sessionRepository,
        appLockStore = appLockStore,
        updateWidgets = { FastMaskWidget().updateAll(context) },
    )

    private val observing = AtomicBoolean(false)

    private val _refreshVersion = MutableStateFlow(0L)
    internal val refreshVersion: StateFlow<Long> = _refreshVersion.asStateFlow()

    fun startObserving() {
        if (!observing.compareAndSet(false, true)) return
        appScope.launch(ioDispatcher) {
            merge(
                maskedEmailRepository.changes,
                maskedEmailCache.snapshotUpdates,
                sessionRepository.session.drop(1),
                appLockStore.appLockEnabled.drop(1),
            ).collect {
                refreshAll()
            }
        }
    }

    suspend fun refreshAll() {
        _refreshVersion.update { it + 1L }
        runSuspendCatching { updateWidgets() }
    }
}
