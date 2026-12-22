package com.fastmask.ui.widget

import com.fastmask.core.runSuspendCatching
import com.fastmask.data.local.AppLockStore
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.PinnedMasksRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.WidgetSetting
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/**
 * Loads the current [FastMaskWidgetState] directly from [AppLockStore],
 * [SessionRepository], and the encrypted offline [com.fastmask.data.local.MaskedEmailCache].
 *
 * Fails closed: any error reading the lock store or session yields [FastMaskWidgetState.Locked]
 * or [FastMaskWidgetState.SignedOut] so plaintext addresses are never leaked.
 */
@Singleton
class FastMaskWidgetStateLoader internal constructor(
    private val appLockStore: AppLockStore,
    private val sessionRepository: SessionRepository,
    private val maskedEmailRepository: MaskedEmailRepository,
    private val widgetSetting: WidgetSetting,
    private val pinnedMasksRepository: PinnedMasksRepository,
    private val refreshStatusProvider: () -> WidgetRefreshStatus = { WidgetRefreshStatus() },
) {
    @Inject
    constructor(
        appLockStore: AppLockStore,
        sessionRepository: SessionRepository,
        maskedEmailRepository: MaskedEmailRepository,
        widgetSetting: WidgetSetting,
        pinnedMasksRepository: PinnedMasksRepository,
        widgetUpdater: FastMaskWidgetUpdater,
    ) : this(
        appLockStore = appLockStore,
        sessionRepository = sessionRepository,
        maskedEmailRepository = maskedEmailRepository,
        widgetSetting = widgetSetting,
        pinnedMasksRepository = pinnedMasksRepository,
        refreshStatusProvider = widgetUpdater::currentRefreshStatus,
    )

    internal suspend fun loadState(): FastMaskWidgetState {
        val locked = runSuspendCatching { appLockStore.lockAtLaunch() }.getOrElse { true }
        if (locked) return FastMaskWidgetState.Locked

        val session = runSuspendCatching { sessionRepository.current() }
            .getOrElse { Session.SIGNED_OUT }
        val optedIn = runSuspendCatching { widgetSetting.showAddresses.first() }.getOrDefault(false)
        // The cache is not even read unless the addresses may be drawn.
        if (!widgetMayShowAddresses(locked = false, session = session, optedIn = optedIn)) {
            return mapToWidgetState(locked = false, session = session, optedIn = optedIn, cachedMasks = null)
        }

        val cached = runSuspendCatching { maskedEmailRepository.cachedMaskedEmails() }
            .getOrNull()
        val pinnedIds = runSuspendCatching { pinnedMasksRepository.pinnedIds.first() }
            .getOrDefault(emptySet())
        return mapToWidgetState(
            locked = false,
            session = session,
            optedIn = true,
            cachedMasks = cached?.masks,
            pinnedIds = pinnedIds,
            cachedAt = cached?.cachedAt,
            refreshStatus = refreshStatusProvider(),
        )
    }

    internal suspend fun loadShownMask(maskId: String): FastMaskWidgetMaskItem? {
        if (maskId.isBlank()) return null
        val locked = runSuspendCatching { appLockStore.lockAtLaunch() }.getOrElse { true }
        if (locked) return null

        val session = runSuspendCatching { sessionRepository.current() }
            .getOrElse { Session.SIGNED_OUT }
        val optedIn = runSuspendCatching { widgetSetting.showAddresses.first() }.getOrDefault(false)
        // The cache is not even read unless the addresses may be drawn.
        if (!widgetMayShowAddresses(locked = false, session = session, optedIn = optedIn)) {
            return null
        }

        val cached = runSuspendCatching { maskedEmailRepository.cachedMaskedEmails()?.masks }
            .getOrNull()
        val pinnedIds = runSuspendCatching { pinnedMasksRepository.pinnedIds.first() }
            .getOrDefault(emptySet())
        return findShownWidgetMask(
            locked = false,
            session = session,
            optedIn = true,
            cachedMasks = cached,
            maskId = maskId,
            pinnedIds = pinnedIds,
        )
    }
}
