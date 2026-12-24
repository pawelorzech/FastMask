package com.fastmask.appfunctions

import com.fastmask.core.sha256Hex
import com.fastmask.data.api.JmapApi
import com.fastmask.data.api.MaskedEmailDto
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.local.WatchedMasksStore
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import com.fastmask.data.repository.MaskedEmailRepositoryDispatcher
import com.fastmask.data.repository.MaskedEmailRepositoryImpl
import com.fastmask.data.session.SessionRepositoryImpl
import com.fastmask.data.session.SessionStore
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SessionSnapshot
import com.fastmask.domain.repository.WatchedMaskAlertNotifier
import com.fastmask.domain.repository.WatchedMaskSyncScheduler
import com.fastmask.domain.review.ReviewTrigger
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeWidgetSetting
import com.fastmask.testutil.mask
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MaskedEmailAppFunctionHandlerTest {

    @Test
    fun `creates enabled mask with normalized domain and trimmed description when unlocked and signed in`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
            val appLockSetting = FakeAppLockSetting(enabled = false)
            val maskedEmailRepo = FakeMaskedEmailRepository()
            val handler = MaskedEmailAppFunctionHandler(
                sessionRepository = sessionRepo,
                appLockSetting = appLockSetting,
                maskedEmailRepository = maskedEmailRepo,
                ioDispatcher = dispatcher,
            )

            val result = handler.createMaskedEmail(
                forDomain = "Example.COM/signup?ref=123",
                description = "  Shopping account  ",
            )

            assertEquals(CreatedMaskStatus.CREATED, result.status)
            assertEquals("created@fastmail.com", result.email)
            assertEquals("created", result.id)
            assertEquals("https://example.com", result.forDomain)
            assertEquals("Shopping account", result.description)
            assertEquals(1, maskedEmailRepo.createCalls)
            assertEquals(FakeSessionRepository.DEFAULT_ACCOUNT_OWNER, maskedEmailRepo.lastCreateExpectedOwner)
            assertEquals(0L, maskedEmailRepo.lastCreateExpectedGeneration)
            assertEquals(EmailState.ENABLED, maskedEmailRepo.lastCreateParams?.state)
            assertEquals("https://example.com", maskedEmailRepo.lastCreateParams?.forDomain)
            assertEquals("Shopping account", maskedEmailRepo.lastCreateParams?.description)
        }

    @Test
    fun `creates enabled mask when optional domain and description are omitted or blank`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val maskedEmailRepo = FakeMaskedEmailRepository()
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            appLockSetting = FakeAppLockSetting(enabled = false),
            maskedEmailRepository = maskedEmailRepo,
            ioDispatcher = dispatcher,
        )

        val result = handler.createMaskedEmail(forDomain = "   ", description = "   ")

        assertEquals(CreatedMaskStatus.CREATED, result.status)
        assertEquals("created@fastmail.com", result.email)
        assertNull(result.forDomain)
        assertNull(result.description)
        assertEquals(1, maskedEmailRepo.createCalls)
        assertEquals(EmailState.ENABLED, maskedEmailRepo.lastCreateParams?.state)
        assertNull(maskedEmailRepo.lastCreateParams?.forDomain)
        assertNull(maskedEmailRepo.lastCreateParams?.description)
    }

    @Test
    fun `fails closed with zero JMAP calls when app lock is armed`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val maskedEmailRepo = FakeMaskedEmailRepository(
            emails = listOf(mask(id = "existing", email = "secret@fastmail.com")),
        )
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            appLockSetting = FakeAppLockSetting(enabled = true),
            maskedEmailRepository = maskedEmailRepo,
            ioDispatcher = dispatcher,
        )

        val result = handler.createMaskedEmail(forDomain = "example.com")

        assertEquals(CreatedMaskStatus.LOCKED, result.status)
        assertNull(result.email)
        assertNull(result.id)
        assertNull(result.forDomain)
        assertNull(result.description)
        assertEquals(0, maskedEmailRepo.createCalls)
        assertEquals(0, maskedEmailRepo.getCalls)
    }

    @Test
    fun `fails closed with zero JMAP calls when reading app lock throws a storage error`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val maskedEmailRepo = FakeMaskedEmailRepository()
        val failingLockSetting = object : AppLockSetting {
            override val appLockEnabled: Flow<Boolean> = emptyFlow()
            override suspend fun isAppLockEnabled(): Boolean = throw IOException("storage error")
            override suspend fun setAppLockEnabled(enabled: Boolean) = Unit
            override suspend fun lockAtLaunch(): Boolean = throw IOException("storage error")
        }
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            appLockSetting = failingLockSetting,
            maskedEmailRepository = maskedEmailRepo,
            ioDispatcher = dispatcher,
        )

        val result = handler.createMaskedEmail(forDomain = "example.com")

        assertEquals(CreatedMaskStatus.LOCKED, result.status)
        assertNull(result.email)
        assertEquals(0, maskedEmailRepo.createCalls)
    }

    @Test
    fun `fails closed with zero JMAP calls when user is signed out`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val maskedEmailRepo = FakeMaskedEmailRepository()
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = FakeSessionRepository(initial = Session.SIGNED_OUT),
            appLockSetting = FakeAppLockSetting(enabled = false),
            maskedEmailRepository = maskedEmailRepo,
            ioDispatcher = dispatcher,
        )

        val result = handler.createMaskedEmail(forDomain = "example.com")

        assertEquals(CreatedMaskStatus.SIGNED_OUT, result.status)
        assertNull(result.email)
        assertNull(result.id)
        assertEquals(0, maskedEmailRepo.createCalls)
    }

    @Test
    fun `fails closed with zero JMAP calls when reading session throws a storage error`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val maskedEmailRepo = FakeMaskedEmailRepository()
        val delegate = FakeSessionRepository(initial = Session.ACCOUNT)
        val failingSessionRepo = object : SessionRepository by delegate {
            override suspend fun currentSnapshotWithOwner(): SessionSnapshot =
                throw IOException("keystore error")
        }
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = failingSessionRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            maskedEmailRepository = maskedEmailRepo,
            ioDispatcher = dispatcher,
        )

        val result = handler.createMaskedEmail(forDomain = "example.com")

        assertEquals(CreatedMaskStatus.SIGNED_OUT, result.status)
        assertNull(result.email)
        assertEquals(0, maskedEmailRepo.createCalls)
    }

    @Test
    fun `fails closed with zero JMAP calls when app is in demo mode`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val maskedEmailRepo = FakeMaskedEmailRepository()
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = FakeSessionRepository(initial = Session.DEMO),
            appLockSetting = FakeAppLockSetting(enabled = false),
            maskedEmailRepository = maskedEmailRepo,
            ioDispatcher = dispatcher,
        )

        val result = handler.createMaskedEmail(forDomain = "example.com")

        assertEquals(CreatedMaskStatus.DEMO_MODE, result.status)
        assertNull(result.email)
        assertNull(result.id)
        assertEquals(0, maskedEmailRepo.createCalls)
    }

    @Test
    fun `fails closed with zero JMAP calls when forDomain is not a valid web origin`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val maskedEmailRepo = FakeMaskedEmailRepository()
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            appLockSetting = FakeAppLockSetting(enabled = false),
            maskedEmailRepository = maskedEmailRepo,
            ioDispatcher = dispatcher,
        )

        val result = handler.createMaskedEmail(forDomain = "ftp://example.com")

        assertEquals(CreatedMaskStatus.INVALID_DOMAIN, result.status)
        assertNull(result.email)
        assertEquals(0, maskedEmailRepo.createCalls)
    }

    @Test
    fun `returns failed status without leaking exception details when repository fails`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val maskedEmailRepo = FakeMaskedEmailRepository().apply {
            createFailure = IOException("network down")
        }
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            appLockSetting = FakeAppLockSetting(enabled = false),
            maskedEmailRepository = maskedEmailRepo,
            ioDispatcher = dispatcher,
        )

        val result = handler.createMaskedEmail(forDomain = "example.com")

        assertEquals(CreatedMaskStatus.FAILED, result.status)
        assertNull(result.email)
        assertNull(result.id)
        assertEquals(1, maskedEmailRepo.createCalls)
    }

    @Test
    fun `account switch A to B between gate and dispatch rejects with zero JMAP calls`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val harness = createRealHarness(dispatcher, backgroundScope)
        assertTrue(harness.sessionRepo.signIn("token-account-a").isSuccess)

        val dispatchEntered = CompletableDeferred<Unit>()
        val releaseDispatch = CompletableDeferred<Unit>()
        val gatedRepo = object : MaskedEmailRepository by harness.dispatcherRepo {
            override suspend fun createMaskedEmailForAccount(
                params: CreateMaskedEmailParams,
                expectedOwner: String,
                expectedGeneration: Long,
            ): Result<MaskedEmail> {
                dispatchEntered.complete(Unit)
                releaseDispatch.await()
                return harness.dispatcherRepo.createMaskedEmailForAccount(
                    params = params,
                    expectedOwner = expectedOwner,
                    expectedGeneration = expectedGeneration,
                )
            }
        }
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = harness.sessionRepo,
            appLockSetting = harness.appLockSetting,
            maskedEmailRepository = gatedRepo,
            ioDispatcher = dispatcher,
        )

        val deferred = async { handler.createMaskedEmail(forDomain = "example.com") }
        dispatchEntered.await()

        assertTrue(harness.sessionRepo.signIn("token-account-b").isSuccess)
        releaseDispatch.complete(Unit)

        val result = deferred.await()
        assertEquals(CreatedMaskStatus.FAILED, result.status)
        assertNull(result.email)
        assertNull(result.id)
        assertTrue("No JMAP create call may execute after A->B switch", harness.observedCreateTokens.isEmpty())
    }

    @Test
    fun `switch A to DEMO between gate and dispatch rejects without calling JMAP or demo repo`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val harness = createRealHarness(dispatcher, backgroundScope)
        assertTrue(harness.sessionRepo.signIn("token-account-a").isSuccess)
        val initialDemoCount = harness.demoRepo.getMaskedEmails().getOrThrow().size

        val dispatchEntered = CompletableDeferred<Unit>()
        val releaseDispatch = CompletableDeferred<Unit>()
        val gatedRepo = object : MaskedEmailRepository by harness.dispatcherRepo {
            override suspend fun createMaskedEmailForAccount(
                params: CreateMaskedEmailParams,
                expectedOwner: String,
                expectedGeneration: Long,
            ): Result<MaskedEmail> {
                dispatchEntered.complete(Unit)
                releaseDispatch.await()
                return harness.dispatcherRepo.createMaskedEmailForAccount(
                    params = params,
                    expectedOwner = expectedOwner,
                    expectedGeneration = expectedGeneration,
                )
            }
        }
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = harness.sessionRepo,
            appLockSetting = harness.appLockSetting,
            maskedEmailRepository = gatedRepo,
            ioDispatcher = dispatcher,
        )

        val deferred = async { handler.createMaskedEmail(forDomain = "example.com") }
        dispatchEntered.await()

        harness.sessionRepo.enterDemo()
        releaseDispatch.complete(Unit)

        val result = deferred.await()
        assertEquals(CreatedMaskStatus.DEMO_MODE, result.status)
        assertNull(result.email)
        assertNull(result.id)
        assertTrue("No JMAP create call may execute after A->DEMO", harness.observedCreateTokens.isEmpty())
        assertEquals(
            "Demo repository must remain untouched",
            initialDemoCount,
            harness.demoRepo.getMaskedEmails().getOrThrow().size,
        )
    }

    @Test
    fun `sign out between gate and dispatch rejects with zero JMAP calls`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val harness = createRealHarness(dispatcher, backgroundScope)
        assertTrue(harness.sessionRepo.signIn("token-account-a").isSuccess)

        val dispatchEntered = CompletableDeferred<Unit>()
        val releaseDispatch = CompletableDeferred<Unit>()
        val gatedRepo = object : MaskedEmailRepository by harness.dispatcherRepo {
            override suspend fun createMaskedEmailForAccount(
                params: CreateMaskedEmailParams,
                expectedOwner: String,
                expectedGeneration: Long,
            ): Result<MaskedEmail> {
                dispatchEntered.complete(Unit)
                releaseDispatch.await()
                return harness.dispatcherRepo.createMaskedEmailForAccount(
                    params = params,
                    expectedOwner = expectedOwner,
                    expectedGeneration = expectedGeneration,
                )
            }
        }
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = harness.sessionRepo,
            appLockSetting = harness.appLockSetting,
            maskedEmailRepository = gatedRepo,
            ioDispatcher = dispatcher,
        )

        val deferred = async { handler.createMaskedEmail(forDomain = "example.com") }
        dispatchEntered.await()

        harness.sessionRepo.signOut()
        releaseDispatch.complete(Unit)

        val result = deferred.await()
        assertEquals(CreatedMaskStatus.SIGNED_OUT, result.status)
        assertNull(result.email)
        assertNull(result.id)
        assertTrue("No JMAP create call may execute after sign-out", harness.observedCreateTokens.isEmpty())
    }

    @Test
    fun `account switch A to B while JMAP create is in flight does not block switch or reveal mask`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val jmapEntered = CompletableDeferred<Unit>()
            val releaseJmap = CompletableDeferred<Unit>()
            val harness = createRealHarness(
                dispatcher = dispatcher,
                appScope = backgroundScope,
                onJmapCreate = {
                    jmapEntered.complete(Unit)
                    releaseJmap.await()
                },
            )
            assertTrue(harness.sessionRepo.signIn("token-account-a").isSuccess)

            val observedChanges = mutableListOf<MaskedEmailChange>()
            val changesJob = backgroundScope.launch(dispatcher) {
                harness.dispatcherRepo.changes.collect { observedChanges += it }
            }
            val handler = MaskedEmailAppFunctionHandler(
                sessionRepository = harness.sessionRepo,
                appLockSetting = harness.appLockSetting,
                maskedEmailRepository = harness.dispatcherRepo,
                ioDispatcher = dispatcher,
            )

            val deferred = async { handler.createMaskedEmail(forDomain = "example.com") }
            jmapEntered.await()

            // Must complete without deadlock while JMAP is suspended (no session lock held over network).
            assertTrue(harness.sessionRepo.signIn("token-account-b").isSuccess)
            releaseJmap.complete(Unit)

            val result = deferred.await()
            changesJob.cancel()

            assertEquals(CreatedMaskStatus.FAILED, result.status)
            assertNull(result.email)
            assertNull(result.id)
            assertEquals(listOf("token-account-a"), harness.observedCreateTokens)
            assertTrue("Stale account A mask must not be upserted into cache", harness.upsertedOwners.isEmpty())
            assertTrue("Stale account A mask must not emit changes", observedChanges.isEmpty())
            assertEquals(0, harness.reviewTriggerCalls)
        }

    @Test
    fun `switch A to DEMO while JMAP create is in flight does not block switch or reveal mask`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val jmapEntered = CompletableDeferred<Unit>()
            val releaseJmap = CompletableDeferred<Unit>()
            val harness = createRealHarness(
                dispatcher = dispatcher,
                appScope = backgroundScope,
                onJmapCreate = {
                    jmapEntered.complete(Unit)
                    releaseJmap.await()
                },
            )
            assertTrue(harness.sessionRepo.signIn("token-account-a").isSuccess)

            val handler = MaskedEmailAppFunctionHandler(
                sessionRepository = harness.sessionRepo,
                appLockSetting = harness.appLockSetting,
                maskedEmailRepository = harness.dispatcherRepo,
                ioDispatcher = dispatcher,
            )

            val deferred = async { handler.createMaskedEmail(forDomain = "example.com") }
            jmapEntered.await()

            harness.sessionRepo.enterDemo()
            releaseJmap.complete(Unit)

            val result = deferred.await()
            assertEquals(CreatedMaskStatus.DEMO_MODE, result.status)
            assertNull(result.email)
            assertNull(result.id)
            assertEquals(listOf("token-account-a"), harness.observedCreateTokens)
            assertTrue(harness.upsertedOwners.isEmpty())
            assertEquals(0, harness.reviewTriggerCalls)
        }

    @Test
    fun `sign out while JMAP create is in flight does not block sign out or reveal mask`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val jmapEntered = CompletableDeferred<Unit>()
        val releaseJmap = CompletableDeferred<Unit>()
        val harness = createRealHarness(
            dispatcher = dispatcher,
            appScope = backgroundScope,
            onJmapCreate = {
                jmapEntered.complete(Unit)
                releaseJmap.await()
            },
        )
        assertTrue(harness.sessionRepo.signIn("token-account-a").isSuccess)

        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = harness.sessionRepo,
            appLockSetting = harness.appLockSetting,
            maskedEmailRepository = harness.dispatcherRepo,
            ioDispatcher = dispatcher,
        )

        val deferred = async { handler.createMaskedEmail(forDomain = "example.com") }
        jmapEntered.await()

        harness.sessionRepo.signOut()
        releaseJmap.complete(Unit)

        val result = deferred.await()
        assertEquals(CreatedMaskStatus.SIGNED_OUT, result.status)
        assertNull(result.email)
        assertNull(result.id)
        assertEquals(listOf("token-account-a"), harness.observedCreateTokens)
        assertTrue(harness.upsertedOwners.isEmpty())
        assertEquals(0, harness.reviewTriggerCalls)
    }

    @Test
    fun `app lock enabled between initial gate and credential gate rejects with zero JMAP calls`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val harness = createRealHarness(dispatcher, backgroundScope)
            assertTrue(harness.sessionRepo.signIn("token-account-a").isSuccess)

            val snapshotEntered = CompletableDeferred<Unit>()
            val releaseSnapshot = CompletableDeferred<Unit>()
            val gatedSessionRepo = object : SessionRepository by harness.sessionRepo {
                override suspend fun currentSnapshotWithOwner(): SessionSnapshot {
                    val snapshot = harness.sessionRepo.currentSnapshotWithOwner()
                    snapshotEntered.complete(Unit)
                    releaseSnapshot.await()
                    return snapshot
                }
            }
            val handler = MaskedEmailAppFunctionHandler(
                sessionRepository = gatedSessionRepo,
                appLockSetting = harness.appLockSetting,
                maskedEmailRepository = harness.dispatcherRepo,
                ioDispatcher = dispatcher,
            )

            val deferred = async { handler.createMaskedEmail(forDomain = "example.com") }
            snapshotEntered.await()

            harness.appLockSetting.enabled = true
            releaseSnapshot.complete(Unit)

            val result = deferred.await()
            assertEquals(CreatedMaskStatus.LOCKED, result.status)
            assertNull(result.email)
            assertNull(result.id)
            assertTrue("No JMAP create call may execute after lock armed", harness.observedCreateTokens.isEmpty())
        }

    @Test
    fun `app lock enabled while JMAP create is in flight fails closed without revealing mask`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val jmapEntered = CompletableDeferred<Unit>()
            val releaseJmap = CompletableDeferred<Unit>()
            val harness = createRealHarness(
                dispatcher = dispatcher,
                appScope = backgroundScope,
                onJmapCreate = {
                    jmapEntered.complete(Unit)
                    releaseJmap.await()
                },
            )
            assertTrue(harness.sessionRepo.signIn("token-account-a").isSuccess)

            val handler = MaskedEmailAppFunctionHandler(
                sessionRepository = harness.sessionRepo,
                appLockSetting = harness.appLockSetting,
                maskedEmailRepository = harness.dispatcherRepo,
                ioDispatcher = dispatcher,
            )

            val deferred = async { handler.createMaskedEmail(forDomain = "example.com") }
            jmapEntered.await()

            harness.appLockSetting.enabled = true
            releaseJmap.complete(Unit)

            val result = deferred.await()
            assertEquals(CreatedMaskStatus.LOCKED, result.status)
            assertNull(result.email)
            assertNull(result.id)
            assertNull(result.forDomain)
            assertNull(result.description)
            assertEquals(listOf("token-account-a"), harness.observedCreateTokens)
            assertEquals(listOf("token-account-a".sha256Hex()), harness.upsertedOwners)
        }

    @Test
    fun `CreatedMaskResult exposes only status, email, id, forDomain, and description`() {
        val declaredFields = CreatedMaskResult::class.java.declaredFields
            .filterNot { it.isSynthetic || java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name }
            .sorted()

        assertEquals(
            listOf("description", "email", "forDomain", "id", "status"),
            declaredFields,
        )
        assertTrue(
            "Result must never expose token or list fields",
            declaredFields.none { it.contains("token", ignoreCase = true) },
        )
    }

    private class RealHarness(
        val sessionRepo: SessionRepositoryImpl,
        val demoRepo: DemoMaskedEmailRepositoryImpl,
        val dispatcherRepo: MaskedEmailRepositoryDispatcher,
        val appLockSetting: FakeAppLockSetting,
        val observedCreateTokens: MutableList<String>,
        val upsertedOwners: MutableList<String>,
        val reviewTriggerCallsProvider: () -> Int,
    ) {
        val reviewTriggerCalls: Int get() = reviewTriggerCallsProvider()
    }

    private fun createRealHarness(
        dispatcher: TestDispatcher,
        appScope: CoroutineScope,
        onJmapCreate: (suspend (String) -> Unit)? = null,
    ): RealHarness {
        var storedToken: String? = null
        val tokenStorage = mockk<TokenStorage> {
            every { hasToken() } answers { storedToken != null }
            every { getToken() } answers { storedToken }
            every { saveToken(any()) } answers { storedToken = firstArg() }
            every { clearToken() } answers { storedToken = null }
        }
        val observedCreateTokens = mutableListOf<String>()
        val jmapApi = mockk<JmapApi> {
            justRun { clearSession() }
            coEvery { getSession(any()) } returns Result.success(mockk(relaxed = true))
            coEvery { createMaskedEmail(any(), any()) } coAnswers {
                val token = firstArg<String>()
                val params = secondArg<CreateMaskedEmailParams>()
                observedCreateTokens += token
                onJmapCreate?.invoke(token)
                Result.success(
                    MaskedEmailDto(
                        id = "created-id",
                        email = "created@fastmail.com",
                        state = params.state,
                        forDomain = params.forDomain,
                        description = params.description,
                    ),
                )
            }
        }
        var storedDemo = false
        val sessionStore = mockk<SessionStore> {
            coEvery { isDemo() } answers { storedDemo }
            coEvery { startDemo() } answers { storedDemo = true }
            coEvery { endDemo() } answers { storedDemo = false }
            every { tutorialCompleted } returns flowOf(false)
            coJustRun { completeTutorial() }
        }
        val upsertedOwners = mutableListOf<String>()
        val maskCache = mockk<MaskedEmailCache>(relaxed = true) {
            coEvery { upsert(any(), any()) } coAnswers {
                upsertedOwners += firstArg<String>()
            }
        }
        val demoRepo = DemoMaskedEmailRepositoryImpl()
        val sessionRepo = SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = jmapApi,
            store = sessionStore,
            demoRepository = demoRepo,
            exportCache = mockk<ExportCache>(relaxed = true),
            maskCache = maskCache,
            pinnedMasksStore = mockk<PinnedMasksStore>(relaxed = true),
            watchedMasksStore = mockk<WatchedMasksStore>(relaxed = true),
            watchedMaskSyncScheduler = mockk<WatchedMaskSyncScheduler>(relaxed = true),
            watchedMaskAlertNotifier = mockk<WatchedMaskAlertNotifier>(relaxed = true),
            widgetSetting = FakeWidgetSetting(),
            ioDispatcher = dispatcher,
        )
        var reviewTriggerCalls = 0
        val realEmailRepo = MaskedEmailRepositoryImpl(
            jmapApi = jmapApi,
            tokenStorage = tokenStorage,
            cache = maskCache,
            ioDispatcher = dispatcher,
            appScope = appScope,
            reviewTrigger = object : ReviewTrigger {
                override suspend fun onMaskCreated() {
                    reviewTriggerCalls++
                }
            },
            sessionRepository = sessionRepo,
        )
        val dispatcherRepo = MaskedEmailRepositoryDispatcher(
            realRepo = realEmailRepo,
            demoRepo = demoRepo,
            sessionRepository = sessionRepo,
        )
        return RealHarness(
            sessionRepo = sessionRepo,
            demoRepo = demoRepo,
            dispatcherRepo = dispatcherRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            observedCreateTokens = observedCreateTokens,
            upsertedOwners = upsertedOwners,
            reviewTriggerCallsProvider = { reviewTriggerCalls },
        )
    }
}
