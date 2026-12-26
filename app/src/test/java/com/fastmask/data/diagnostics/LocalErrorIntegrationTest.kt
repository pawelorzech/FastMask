package com.fastmask.data.diagnostics

import com.fastmask.data.api.FastmailEndpoints
import com.fastmask.data.api.JmapApi
import com.fastmask.data.api.JmapRequest
import com.fastmask.data.api.JmapResponse
import com.fastmask.data.api.JmapService
import com.fastmask.data.api.JmapSession
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.local.WatchedMasksStore
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import com.fastmask.data.repository.MaskedEmailRepositoryImpl
import com.fastmask.data.session.SessionRepositoryImpl
import com.fastmask.data.session.SessionStore
import com.fastmask.domain.diagnostics.LocalErrorFormatter
import com.fastmask.domain.diagnostics.LocalErrorSubsystem
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.review.ReviewTrigger
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeLocalErrorLogRepository
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePreferencesDataStore
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeWatchedMaskAlertNotifier
import com.fastmask.testutil.FakeWatchedMaskSyncScheduler
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.FakeWidgetSetting
import com.fastmask.watch.WatchedMaskSyncEngine
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.justRun
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalErrorIntegrationTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `end-to-end JMAP set error with unlabeled private text never leaks to disk or exports`() = runTest {
        val secretPhrase = "my private recovery phrase"
        val fakeService = object : JmapService {
            override suspend fun getSession(url: String, authHeader: String): JmapSession =
                JmapSession(
                    apiUrl = "https://api.fastmail.com/jmap/api/",
                    primaryAccounts = mapOf(FastmailEndpoints.MASKED_EMAIL_CAPABILITY to "u12345678"),
                    accounts = emptyMap(),
                )

            override suspend fun executeMethod(
                url: String,
                authHeader: String,
                request: JmapRequest,
            ): JmapResponse = JmapResponse(
                methodResponses = listOf(
                    buildJsonArray {
                        add(JsonPrimitive("MaskedEmail/set"))
                        add(
                            buildJsonObject {
                                putJsonObject("notUpdated") {
                                    putJsonObject("mask-1") {
                                        put("type", "invalidProperties")
                                        put(
                                            "description",
                                            "Notes must not contain $secretPhrase",
                                        )
                                    }
                                }
                            },
                        )
                        add(JsonPrimitive("0"))
                    },
                ),
            )
        }

        val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }
        val jmapApi = JmapApi(fakeService, json)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val logFile = File(temp.root, "local_error_logs.json")
        val store = LocalErrorLogStore(
            dataStore = FakePreferencesDataStore(),
            logFile = logFile,
            ioDispatcher = dispatcher,
            appScope = this,
            nowEpochMs = { 1_700_000_000_000L },
        )
        store.setEnabled(true)

        val tokenStorage = mockk<TokenStorage>()
        coEvery { tokenStorage.getToken() } returns "test-token"
        val maskCache = mockk<MaskedEmailCache>(relaxed = true)
        val reviewTrigger = mockk<ReviewTrigger>(relaxed = true)
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)

        val maskedEmailRepo = MaskedEmailRepositoryImpl(
            jmapApi = jmapApi,
            tokenStorage = tokenStorage,
            cache = maskCache,
            ioDispatcher = dispatcher,
            appScope = this,
            reviewTrigger = reviewTrigger,
            sessionRepository = sessionRepo,
            localErrorLogger = store,
        )

        val result = maskedEmailRepo.updateMaskedEmail(
            id = "mask-1",
            params = UpdateMaskedEmailParams(description = secretPhrase),
        )
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains(secretPhrase))

        // 1. Disk JSON must never contain the unlabeled private text.
        assertTrue(logFile.exists())
        val diskJson = logFile.readText()
        assertFalse(diskJson.contains(secretPhrase))

        // 2. Stored entries, clipboard export, and support email body must never contain it.
        val entries = store.entries.first()
        assertEquals(1, entries.size)
        assertEquals(LocalErrorSubsystem.SYNC, entries.first().subsystem)
        assertEquals("Request rejected", entries.first().category)
        assertEquals("JmapException", entries.first().exceptionClass)
        assertEquals("Fastmail rejected the JMAP request (invalidProperties)", entries.first().message)

        val formattedExport = LocalErrorFormatter.formatForSupport(entries, appVersion = "1.2.3")
        assertTrue(formattedExport.contains("Fastmail rejected the JMAP request (invalidProperties)"))
        assertFalse(formattedExport.contains(secretPhrase))
    }

    @Test
    fun `watched mask sync engine records WATCH error when fetch fails`() = runTest {
        val localErrorRepo = FakeLocalErrorLogRepository(initialEnabled = true)
        val failingRepo = FakeMaskedEmailRepository(
            failure = RateLimitedException("Rate limited"),
        )
        val engine = WatchedMaskSyncEngine(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            watchedMasksRepository = FakeWatchedMasksRepository(mapOf("m1" to 1_700_000_000_000L)),
            maskedEmailRepository = failingRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            syncScheduler = FakeWatchedMaskSyncScheduler(),
            alertNotifier = FakeWatchedMaskAlertNotifier(),
            localErrorLogger = localErrorRepo,
        )

        engine.run()

        val entries = localErrorRepo.currentEntries()
        assertEquals(1, entries.size)
        assertEquals(LocalErrorSubsystem.WATCH, entries.first().subsystem)
        assertEquals("RateLimitedException", entries.first().exceptionClass)
    }

    @Test
    fun `session signOut clears local error logs`() = runTest {
        val localErrorRepo = FakeLocalErrorLogRepository(initialEnabled = true)
        localErrorRepo.record(
            subsystem = LocalErrorSubsystem.SYNC,
            source = "JMAP Sync",
            throwable = RuntimeException("sync failed"),
        )
        assertEquals(1, localErrorRepo.currentEntries().size)

        val tokenStorage = mockk<TokenStorage>(relaxed = true)
        val jmapApi = mockk<JmapApi>(relaxed = true)
        val sessionStore = mockk<SessionStore>(relaxed = true)
        val demoRepo = mockk<DemoMaskedEmailRepositoryImpl>(relaxed = true)
        val exportCache = mockk<ExportCache>(relaxed = true)
        val maskCache = mockk<MaskedEmailCache>(relaxed = true)
        val pinnedStore = mockk<PinnedMasksStore>(relaxed = true)
        val watchedStore = mockk<WatchedMasksStore>(relaxed = true)
        val watchScheduler = FakeWatchedMaskSyncScheduler()
        val watchNotifier = FakeWatchedMaskAlertNotifier()
        val widgetSetting = FakeWidgetSetting()

        coJustRun { tokenStorage.clearToken() }
        coJustRun { maskCache.clear() }
        coJustRun { pinnedStore.clear() }
        coJustRun { watchedStore.clear() }
        justRun { exportCache.clear() }

        val sessionRepo = SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = jmapApi,
            store = sessionStore,
            demoRepository = demoRepo,
            exportCache = exportCache,
            maskCache = maskCache,
            pinnedMasksStore = pinnedStore,
            watchedMasksStore = watchedStore,
            watchedMaskSyncScheduler = watchScheduler,
            watchedMaskAlertNotifier = watchNotifier,
            widgetSetting = widgetSetting,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            localErrorLogRepository = localErrorRepo,
        )

        sessionRepo.signOut()

        assertTrue(localErrorRepo.clearCalls >= 1)
        assertTrue(localErrorRepo.currentEntries().isEmpty())
    }
}
