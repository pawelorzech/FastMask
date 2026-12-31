package com.fastmask.data.session

import com.fastmask.core.IoDispatcher
import com.fastmask.core.runSuspendCatching
import com.fastmask.core.sha256Hex
import com.fastmask.data.api.JmapApi
import com.fastmask.data.api.MaskedEmailScope
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.local.WatchedMasksStore
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import com.fastmask.domain.model.AccountOnboardingState
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.ACCOUNT_OWNER_PREFIX
import com.fastmask.domain.repository.QuickMaskNotificationCleaner
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SessionSnapshot
import com.fastmask.domain.repository.WatchedMaskAlertNotifier
import com.fastmask.domain.repository.WatchedMaskSyncScheduler
import com.fastmask.domain.repository.WidgetSetting
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SessionRepositoryImpl @Inject constructor(
    private val tokenStorage: TokenStorage,
    private val jmapApi: JmapApi,
    private val store: SessionStore,
    private val demoRepository: DemoMaskedEmailRepositoryImpl,
    private val exportCache: ExportCache,
    private val maskCache: MaskedEmailCache,
    private val pinnedMasksStore: PinnedMasksStore,
    private val watchedMasksStore: WatchedMasksStore,
    private val watchedMaskSyncScheduler: WatchedMaskSyncScheduler,
    private val watchedMaskAlertNotifier: WatchedMaskAlertNotifier,
    private val widgetSetting: WidgetSetting,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val quickMaskNotificationCleaner: QuickMaskNotificationCleaner,
) : SessionRepository {

    internal constructor(
        tokenStorage: TokenStorage,
        jmapApi: JmapApi,
        store: SessionStore,
        demoRepository: DemoMaskedEmailRepositoryImpl,
        exportCache: ExportCache,
        maskCache: MaskedEmailCache,
        pinnedMasksStore: PinnedMasksStore,
        watchedMasksStore: WatchedMasksStore,
        watchedMaskSyncScheduler: WatchedMaskSyncScheduler,
        watchedMaskAlertNotifier: WatchedMaskAlertNotifier,
        widgetSetting: WidgetSetting,
        ioDispatcher: CoroutineDispatcher,
    ) : this(
        tokenStorage = tokenStorage,
        jmapApi = jmapApi,
        store = store,
        demoRepository = demoRepository,
        exportCache = exportCache,
        maskCache = maskCache,
        pinnedMasksStore = pinnedMasksStore,
        watchedMasksStore = watchedMasksStore,
        watchedMaskSyncScheduler = watchedMaskSyncScheduler,
        watchedMaskAlertNotifier = watchedMaskAlertNotifier,
        widgetSetting = widgetSetting,
        ioDispatcher = ioDispatcher,
        quickMaskNotificationCleaner = QuickMaskNotificationCleaner {},
    )

    private val mutex = Mutex()
    private val _accountGeneration = MutableStateFlow(0L)
    override val accountGeneration: Long get() = _accountGeneration.value
    override val accountGenerationFlow: StateFlow<Long> = _accountGeneration.asStateFlow()
    @Volatile
    private var _accountBinding: AccountOwnerBinding? = null
    override val accountOwner: String? get() = _accountBinding?.owner

    override fun accountOwnerFor(token: String): String? {
        val binding = _accountBinding ?: return null
        return binding.owner.takeIf { binding.covers(token.sha256Hex()) }
    }
    private var loaded = false
    private val _session = MutableStateFlow(Session.SIGNED_OUT)
    override val session: StateFlow<Session> = _session.asStateFlow()

    private val _tutorialCompleted = MutableStateFlow(true)
    override val tutorialCompleted: StateFlow<Boolean> = _tutorialCompleted.asStateFlow()

    private val _accountOnboarding = MutableStateFlow(AccountOnboardingState())
    override val accountOnboarding: StateFlow<AccountOnboardingState> = _accountOnboarding.asStateFlow()

    override suspend fun current(): Session = currentSnapshot().session

    override suspend fun currentSnapshot(): SessionSnapshot = mutex.withLock {
        if (!loaded) publish(withContext(ioDispatcher) { read() })
        SessionSnapshot(_session.value, _accountGeneration.value)
    }

    override suspend fun runIfCurrentAccount(
        expectedGeneration: Long,
        action: suspend () -> Unit,
    ): Boolean = withCurrentAccount(expectedGeneration) { action() } != null

    override suspend fun <T> withCurrentAccount(
        expectedGeneration: Long,
        block: suspend () -> T,
    ): T? = mutex.withLock {
        if (!loaded) publish(withContext(ioDispatcher) { read() })
        if (_session.value != Session.ACCOUNT || _accountGeneration.value != expectedGeneration) {
            return@withLock null
        }
        block()
    }

    override suspend fun <T> runIfNotAccount(
        expectedGeneration: Long,
        block: suspend () -> T,
    ): T? = mutex.withLock {
        if (!loaded) publish(withContext(ioDispatcher) { read() })
        if (_session.value == Session.ACCOUNT || _accountGeneration.value != expectedGeneration) {
            return@withLock null
        }
        block()
    }

    private suspend fun read(): Session = when {
        // Demo first: it needs no token, and asking for one opens
        // EncryptedSharedPreferences (Tink + Keystore), the slowest read at
        // startup. An unreadable preferences file falls back to the real
        // account rather than silently into the demo.
        runSuspendCatching { store.isDemo() }.getOrDefault(false) -> {
            _accountBinding = null
            _tutorialCompleted.value = runSuspendCatching { store.tutorialCompleted.first() }
                .getOrDefault(true)
            _accountOnboarding.value = runSuspendCatching {
                store.readAccountOnboarding(DEMO_ONBOARDING_OWNER)
            }.getOrDefault(AccountOnboardingState())
            Session.DEMO
        }
        tokenStorage.hasToken() -> {
            val token = runCatching { tokenStorage.getToken() }.getOrNull()
            _accountBinding = if (token != null) {
                val expectedFingerprint = token.sha256Hex()
                runSuspendCatching { store.accountBinding() }.getOrNull()
                    ?.takeIf { it.covers(expectedFingerprint) }
            } else {
                null
            }
            _accountOnboarding.value = runSuspendCatching {
                store.readAccountOnboarding(currentOnboardingOwner(token))
            }.getOrDefault(AccountOnboardingState())
            Session.ACCOUNT
        }
        else -> {
            _accountBinding = null
            Session.SIGNED_OUT
        }
    }

    override suspend fun signIn(token: String): Result<Unit> = withContext(ioDispatcher) {
        jmapApi.getSession(token).mapCatching { session ->
            val newOwner = MaskedEmailScope.accountId(session)?.let(::accountOwnerKey)
            val newBinding = newOwner?.let { owner ->
                AccountOwnerBinding(
                    owner = owner,
                    tokenFingerprint = token.sha256Hex(),
                )
            }
            mutex.withLock {
                val wasDemo = if (loaded) {
                    _session.value == Session.DEMO
                } else {
                    runSuspendCatching { store.isDemo() }.getOrDefault(false)
                }
                val previousToken = runCatching { tokenStorage.getToken() }.getOrNull()
                val previousBinding = runSuspendCatching { store.accountBinding() }.getOrNull()
                val isSameAccount = !wasDemo &&
                    newOwner != null &&
                    previousToken != null &&
                    previousBinding != null &&
                    previousBinding.covers(previousToken.sha256Hex()) &&
                    previousBinding.owner == newOwner

                // Once the token starts changing, a cancelled caller must not leave it unbound.
                withContext(NonCancellable) {
                    val loadedBinding = _accountBinding
                    if (!isSameAccount) {
                        // Invalidate any previous owner binding before switching the token so a crash
                        // or cache-clear failure can never leave the new token paired with the old owner.
                        _accountBinding = null
                        if (previousBinding != null) {
                            store.setAccountBinding(null)
                        }
                    } else if (previousToken != null && previousBinding != null) {
                        // Same account: accept both tokens until the new one is committed, so a
                        // process death in between keeps pins and watches.
                        val rotating = AccountOwnerBinding(
                            owner = previousBinding.owner,
                            tokenFingerprint = previousToken.sha256Hex(),
                            pendingTokenFingerprint = token.sha256Hex(),
                        )
                        store.setAccountBinding(rotating)
                        _accountBinding = rotating
                    }

                    // Token first (before clearing caches/ending demo): if saveToken() fails, the
                    // previous account's caches and owner binding stay intact; if clearing caches or
                    // the final write fails, the new token is stored without another account's owner.
                    try {
                        tokenStorage.saveToken(token)
                    } catch (failure: Throwable) {
                        if (previousBinding != null) {
                            runSuspendCatching { store.setAccountBinding(previousBinding) }
                        }
                        _accountBinding = loadedBinding
                        throw failure
                    }
                    // Cleared when switching accounts, leaving demo mode, or when no valid prior
                    // token-bound owner is known (fail-closed for legacy installs, missing tokens,
                    // mismatched bindings, or unreadable preferences), while same-account token
                    // rotation preserves pins, Watch alerts, offline cache, and widget visibility.
                    if (!isSameAccount) {
                        clearAccountCaches()
                    }
                    // A real account ends any demo: read() checks the demo first, so a
                    // leftover DEMO mode would boot the next cold start into it. Mode,
                    // binding, and cross-account onboarding reset are one atomic write.
                    if (newBinding != null) {
                        store.completeSignIn(newBinding, resetOnboarding = !isSameAccount)
                    } else {
                        store.endDemo()
                    }
                    _accountBinding = newBinding
                }
                if (isSameAccount) {
                    _accountOnboarding.value = runSuspendCatching {
                        store.readAccountOnboarding(currentOnboardingOwner(token))
                    }.getOrDefault(AccountOnboardingState())
                }
                publish(Session.ACCOUNT)
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    override suspend fun enterDemo() = withContext(ioDispatcher) {
        mutex.withLock {
            _accountBinding = null
            runSuspendCatching { store.setAccountBinding(null) }
            // The demo and a stored token must not coexist: a cold start would
            // otherwise find the demo mode cleared later and resurrect the account.
            runCatching { tokenStorage.clearToken() }
            // The real account's cached masks and exports must not show up in the demo.
            clearAccountData()
            demoRepository.reset()
            store.startDemo()
            _tutorialCompleted.value = false
            publish(Session.DEMO)
        }
    }

    override suspend fun signOut() = withContext(ioDispatcher) {
        mutex.withLock {
            _accountBinding = null
            runSuspendCatching { store.setAccountBinding(null) }
            tokenStorage.clearToken()
            clearAccountData()
            store.endDemo()
            _tutorialCompleted.value = false
            publish(Session.SIGNED_OUT)
        }
    }

    override suspend fun completeTutorial() = mutex.withLock {
        store.completeTutorial()
        _tutorialCompleted.value = true
    }

    override suspend fun markQuickAccessPromptShown(expectedGeneration: Long): Boolean =
        runIfCurrentAccount(expectedGeneration) {
            currentOnboardingOwner()?.let { owner ->
                store.markQuickAccessPromptShown(owner)
            }
            _accountOnboarding.value = _accountOnboarding.value.copy(quickAccessPromptShown = true)
        }

    override suspend fun recordQuickAccessPromptForegroundImpression(expectedGeneration: Long): Boolean =
        runIfCurrentAccount(expectedGeneration) {
            currentOnboardingOwner()?.let { owner ->
                store.recordQuickAccessPromptForegroundImpression(owner)
            }
            val current = _accountOnboarding.value
            val nextImpressions = (current.quickAccessPromptImpressions + 1)
                .coerceAtMost(AccountOnboardingState.MAX_QUICK_ACCESS_FOREGROUND_IMPRESSIONS)
            _accountOnboarding.value = current.copy(
                quickAccessPromptImpressions = nextImpressions,
                quickAccessPromptShown = current.quickAccessPromptShown ||
                    nextImpressions >= AccountOnboardingState.MAX_QUICK_ACCESS_FOREGROUND_IMPRESSIONS,
            )
        }

    override suspend fun setWorkflowTipIndex(index: Int, expectedGeneration: Long): Boolean =
        runIfCurrentAccount(expectedGeneration) {
            val clamped = index.coerceAtLeast(0)
            currentOnboardingOwner()?.let { owner ->
                store.setWorkflowTipIndex(owner, clamped)
            }
            _accountOnboarding.value = _accountOnboarding.value.copy(tipIndex = clamped)
        }

    override suspend fun dismissWorkflowTips(expectedGeneration: Long): Boolean =
        runIfCurrentAccount(expectedGeneration) {
            currentOnboardingOwner()?.let { owner ->
                store.dismissWorkflowTips(owner)
            }
            _accountOnboarding.value = _accountOnboarding.value.copy(tipsDismissed = true)
        }

    override suspend fun dismissHygieneBanner(
        flaggedCount: Int,
        dismissedAtMillis: Long,
        expectedGeneration: Long,
    ): Boolean = mutex.withLock {
        if (!loaded) publish(withContext(ioDispatcher) { read() })
        val currentSession = _session.value
        if (currentSession == Session.SIGNED_OUT || _accountGeneration.value != expectedGeneration) {
            return@withLock false
        }
        val clampedCount = flaggedCount.coerceAtLeast(0)
        val owner = when (currentSession) {
            Session.ACCOUNT -> currentOnboardingOwner()
            Session.DEMO -> DEMO_ONBOARDING_OWNER
            Session.SIGNED_OUT -> null
        }
        owner?.let {
            store.dismissHygieneBanner(
                owner = it,
                flaggedCount = clampedCount,
                dismissedAtMillis = dismissedAtMillis,
            )
        }
        _accountOnboarding.value = _accountOnboarding.value.copy(
            hygieneBannerDismissedCount = clampedCount,
            hygieneBannerDismissedAtMillis = dismissedAtMillis,
        )
        true
    }

    private fun currentOnboardingOwner(
        token: String? = runCatching { tokenStorage.getToken() }.getOrNull(),
    ): String? {
        val activeToken = token ?: return null
        val fingerprint = activeToken.sha256Hex()
        val binding = _accountBinding
        return binding?.owner?.takeIf { binding.covers(fingerprint) } ?: fingerprint
    }

    // The offline snapshot, CSV exports, and pinned IDs belong to the account
    // they came from and must not outlive it. Showing addresses in the widget is a choice
    // made for that account, so the next one starts with it off.
    private suspend fun clearAccountCaches() {
        _accountBinding = null
        _accountGeneration.value = _accountGeneration.value + 1L
        exportCache.clear()
        maskCache.clear()
        runSuspendCatching { pinnedMasksStore.clear() }
        runSuspendCatching { watchedMasksStore.clear() }
        runSuspendCatching { watchedMaskSyncScheduler.cancel() }
        runSuspendCatching { watchedMaskAlertNotifier.cancelAllAlerts() }
        runSuspendCatching { quickMaskNotificationCleaner.cancelAll() }
        runSuspendCatching { widgetSetting.setShowAddresses(false) }
        runSuspendCatching { store.resetAccountOnboarding() }
        _accountOnboarding.value = AccountOnboardingState()
    }

    private suspend fun clearAccountData() {
        jmapApi.clearSession()
        clearAccountCaches()
    }

    private fun publish(session: Session) {
        loaded = true
        _session.value = session
    }

    private companion object {
        const val DEMO_ONBOARDING_OWNER = "demo"
        fun accountOwnerKey(accountId: String): String = "$ACCOUNT_OWNER_PREFIX${accountId.sha256Hex()}"
    }
}
