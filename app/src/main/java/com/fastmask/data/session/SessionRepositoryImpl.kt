package com.fastmask.data.session

import com.fastmask.core.IoDispatcher
import com.fastmask.core.runSuspendCatching
import com.fastmask.data.api.JmapApi
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.SessionRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

@Singleton
class SessionRepositoryImpl
    @Inject
    constructor(
        private val tokenStorage: TokenStorage,
        private val jmapApi: JmapApi,
        private val store: SessionStore,
        private val demoRepository: DemoMaskedEmailRepositoryImpl,
        private val exportCache: ExportCache,
        private val maskCache: MaskedEmailCache,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : SessionRepository {
        private val mutex = Mutex()
        private var loaded = false
        private val _session = MutableStateFlow(Session.SIGNED_OUT)
        override val session: StateFlow<Session> = _session.asStateFlow()

        private val _tutorialCompleted = MutableStateFlow(true)
        override val tutorialCompleted: StateFlow<Boolean> = _tutorialCompleted.asStateFlow()

        override suspend fun current(): Session =
            mutex.withLock {
                if (!loaded) publish(withContext(ioDispatcher) { read() })
                _session.value
            }

        private suspend fun read(): Session =
            when {
                // Demo first: it needs no token, and asking for one opens
                // EncryptedSharedPreferences (Tink + Keystore), the slowest read at
                // startup. An unreadable preferences file falls back to the real
                // account rather than silently into the demo.
                runSuspendCatching { store.isDemo() }.getOrDefault(false) -> {
                    _tutorialCompleted.value =
                        runSuspendCatching { store.tutorialCompleted.first() }
                            .getOrDefault(true)
                    Session.DEMO
                }
                tokenStorage.hasToken() -> Session.ACCOUNT
                else -> Session.SIGNED_OUT
            }

        override suspend fun signIn(token: String): Result<Unit> =
            withContext(ioDispatcher) {
                // Cleared before the new account starts, not only on sign-out: a
                // sign-out that never ran (an unreadable token store drops the user on
                // Welcome without one) must not hand the previous account's data on.
                mutex.withLock { clearAccountData() }
                jmapApi
                    .getSession(token)
                    .mapCatching {
                        mutex.withLock {
                            // Token first: if endDemo() then fails, the account is already stored and
                            // the failure is reported, instead of a demo ended with no token behind it.
                            tokenStorage.saveToken(token)
                            // A real account ends any demo: read() checks the demo first, so a
                            // leftover DEMO mode would boot the next cold start into it.
                            store.endDemo()
                            publish(Session.ACCOUNT)
                        }
                    }.onFailure { if (it is CancellationException) throw it }
            }

        override suspend fun enterDemo() =
            withContext(ioDispatcher) {
                mutex.withLock {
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

        override suspend fun signOut() =
            withContext(ioDispatcher) {
                mutex.withLock {
                    tokenStorage.clearToken()
                    clearAccountData()
                    store.endDemo()
                    _tutorialCompleted.value = false
                    publish(Session.SIGNED_OUT)
                }
            }

        override suspend fun completeTutorial() =
            mutex.withLock {
                store.completeTutorial()
                _tutorialCompleted.value = true
            }

        // The offline snapshot and CSV exports hold every mask and must not outlive
        // the account they came from.
        private fun clearAccountData() {
            jmapApi.clearSession()
            exportCache.clear()
            maskCache.clear()
        }

        private fun publish(session: Session) {
            loaded = true
            _session.value = session
        }
    }
