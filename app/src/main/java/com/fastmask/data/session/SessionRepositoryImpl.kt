package com.fastmask.data.session

import com.fastmask.core.IoDispatcher
import com.fastmask.core.runSuspendCatching
import com.fastmask.data.api.JmapApi
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.local.WatchedMasksStore
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SessionSnapshot
import com.fastmask.domain.repository.WatchedMaskAlertNotifier
import com.fastmask.domain.repository.WatchedMaskSyncScheduler
import com.fastmask.domain.repository.WidgetSetting
import kotlinx.coroutines.CoroutineDispatcher
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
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
) : SessionRepository {

    private val sessionGate = SharedExclusiveGate()
    private val initMutex = Mutex()
    private val _accountGeneration = AtomicLong(0L)
    override val accountGeneration: Long get() = _accountGeneration.get()
    private val loadedSnapshot = AtomicReference<SessionSnapshot?>(null)
    private val _session = MutableStateFlow(Session.SIGNED_OUT)
    override val session: StateFlow<Session> = _session.asStateFlow()

    private val _tutorialCompleted = MutableStateFlow(true)
    override val tutorialCompleted: StateFlow<Boolean> = _tutorialCompleted.asStateFlow()

    override suspend fun current(): Session = currentSnapshot().session

    override suspend fun currentSnapshot(): SessionSnapshot =
        loadedSnapshot.get() ?: ensureLoaded()

    override suspend fun runIfCurrentAccount(
        expectedGeneration: Long,
        action: suspend () -> Unit,
    ): Boolean = withCurrentAccount(expectedGeneration) { action() } != null

    override suspend fun <T> withCurrentAccount(
        expectedGeneration: Long,
        block: suspend () -> T,
    ): T? = sessionGate.withSharedLease {
        val snapshot = ensureLoadedUnderLease()
        if (snapshot.session != Session.ACCOUNT || snapshot.accountGeneration != expectedGeneration) {
            return@withSharedLease null
        }
        block()
    }

    override suspend fun <T> runIfNotAccount(
        expectedGeneration: Long,
        block: suspend () -> T,
    ): T? = sessionGate.withSharedLease {
        val snapshot = ensureLoadedUnderLease()
        if (snapshot.session == Session.ACCOUNT || snapshot.accountGeneration != expectedGeneration) {
            return@withSharedLease null
        }
        block()
    }

    private suspend fun ensureLoaded(): SessionSnapshot {
        loadedSnapshot.get()?.let { return it }
        return sessionGate.withSharedLease {
            ensureLoadedUnderLease()
        }
    }

    private suspend fun ensureLoadedUnderLease(): SessionSnapshot {
        loadedSnapshot.get()?.let { return it }
        return initMutex.withLock {
            loadedSnapshot.get() ?: publish(withContext(ioDispatcher) { read() })
        }
    }

    private suspend fun read(): Session = when {
        // Demo first: it needs no token, and asking for one opens
        // EncryptedSharedPreferences (Tink + Keystore), the slowest read at
        // startup. An unreadable preferences file falls back to the real
        // account rather than silently into the demo.
        runSuspendCatching { store.isDemo() }.getOrDefault(false) -> {
            _tutorialCompleted.value = runSuspendCatching { store.tutorialCompleted.first() }
                .getOrDefault(true)
            Session.DEMO
        }
        tokenStorage.hasToken() -> Session.ACCOUNT
        else -> Session.SIGNED_OUT
    }

    override suspend fun signIn(token: String): Result<Unit> = withContext(ioDispatcher) {
        jmapApi.getSession(token).mapCatching {
            sessionGate.withExclusiveLease {
                // Token first: if clearing caches or endDemo() fails, the account is already
                // stored; if saveToken() fails, the previous account's caches stay intact.
                tokenStorage.saveToken(token)
                // Cleared after the new token is validated and stored, not only on sign-out:
                // a sign-out that never ran (an unreadable token store drops the user on
                // Welcome without one) must not hand the previous account's data on, while a
                // failed re-authentication must leave the active account's caches intact.
                clearAccountCaches()
                // A real account ends any demo: read() checks the demo first, so a
                // leftover DEMO mode would boot the next cold start into it.
                store.endDemo()
                publish(Session.ACCOUNT)
                Unit
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    override suspend fun enterDemo() {
        withContext(ioDispatcher) {
            sessionGate.withExclusiveLease {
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
    }

    override suspend fun signOut() {
        withContext(ioDispatcher) {
            sessionGate.withExclusiveLease {
                tokenStorage.clearToken()
                clearAccountData()
                store.endDemo()
                _tutorialCompleted.value = false
                publish(Session.SIGNED_OUT)
            }
        }
    }

    override suspend fun completeTutorial() = sessionGate.withExclusiveLease {
        store.completeTutorial()
        _tutorialCompleted.value = true
    }

    // The offline snapshot, CSV exports, and pinned IDs belong to the account
    // they came from and must not outlive it. Showing addresses in the widget is a choice
    // made for that account, so the next one starts with it off.
    private suspend fun clearAccountCaches() {
        val nextGeneration = _accountGeneration.incrementAndGet()
        loadedSnapshot.updateAndGet { existing ->
            existing?.copy(accountGeneration = nextGeneration)
        }
        exportCache.clear()
        maskCache.clear()
        runSuspendCatching { pinnedMasksStore.clear() }
        runSuspendCatching { watchedMasksStore.clear() }
        runSuspendCatching { watchedMaskSyncScheduler.cancel() }
        runSuspendCatching { watchedMaskAlertNotifier.cancelAllAlerts() }
        runSuspendCatching { widgetSetting.setShowAddresses(false) }
    }

    private suspend fun clearAccountData() {
        jmapApi.clearSession()
        clearAccountCaches()
    }

    private fun publish(session: Session): SessionSnapshot {
        val snapshot = SessionSnapshot(session, _accountGeneration.get())
        loadedSnapshot.set(snapshot)
        _session.value = session
        return snapshot
    }
}
