package com.fastmask.search

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSystemSearchSetting
import com.fastmask.testutil.mask
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SystemSearchIndexUpdaterTest {

    private class RecordingAppSearchStore : MaskAppSearchStore {
        val indexedSnapshots = mutableListOf<List<MaskedEmail>>()
        var clearCalls = 0
            private set

        override suspend fun replaceAll(masks: List<MaskedEmail>) {
            indexedSnapshots += masks
        }

        override suspend fun clear() {
            clearCalls++
        }
    }

    private class RecordingShortcutPublisher : MaskDynamicShortcutPublisher {
        val publishedSnapshots = mutableListOf<List<MaskedEmail>>()
        var clearCalls = 0
            private set

        override suspend fun publish(masks: List<MaskedEmail>) {
            publishedSnapshots += masks
        }

        override suspend fun clear() {
            clearCalls++
        }
    }

    @Test
    fun `indexes only active masks on cache updates and excludes disabled and deleted masks`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val enabledMask = mask(id = "m1", email = "shop@fastmail.com", state = EmailState.ENABLED, forDomain = "https://shop.example")
        val pendingMask = mask(id = "m2", email = "news@fastmail.com", state = EmailState.PENDING, description = "Newsletter")
        val disabledMask = mask(id = "m3", email = "old@fastmail.com", state = EmailState.DISABLED)
        val deletedMask = mask(id = "m4", email = "gone@fastmail.com", state = EmailState.DELETED)

        val repo = FakeMaskedEmailRepository().apply {
            cached = CachedMasks(
                masks = listOf(enabledMask, pendingMask, disabledMask, deletedMask),
                cachedAt = Instant.parse("2026-12-27T10:00:00Z"),
            )
        }
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting(enabled = false)
        val systemSearchSetting = FakeSystemSearchSetting(initial = true)
        val appSearchStore = RecordingAppSearchStore()
        val shortcutPublisher = RecordingShortcutPublisher()
        val fixedNow = Instant.parse("2026-12-27T12:00:00Z")

        val updater = SystemSearchIndexUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            systemSearchSetting = systemSearchSetting,
            appSearchStore = appSearchStore,
            shortcutPublisher = shortcutPublisher,
            now = { fixedNow },
        )

        updater.startObserving()
        advanceTimeBy(SystemSearchIndexUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()

        assertEquals(1, appSearchStore.indexedSnapshots.size)
        assertEquals(listOf("m1", "m2"), appSearchStore.indexedSnapshots.last().map { it.id })
        assertEquals(listOf("m1", "m2"), shortcutPublisher.publishedSnapshots.last().map { it.id })
        assertEquals(2, updater.status.value.indexedCount)
        assertFalse(updater.status.value.isIndexing)
        assertEquals(fixedNow, updater.status.value.lastIndexedAt)

        // Updating cache with another active mask triggers incremental resync.
        val addedMask = mask(id = "m5", email = "bank@fastmail.com", state = EmailState.ENABLED)
        repo.cached = CachedMasks(
            masks = listOf(enabledMask, addedMask, disabledMask),
            cachedAt = Instant.parse("2026-12-27T12:01:00Z"),
        )
        repo.emitCachedSnapshotUpdate()
        advanceTimeBy(SystemSearchIndexUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()

        assertEquals(listOf("m1", "m5"), appSearchStore.indexedSnapshots.last().map { it.id })
        assertEquals(listOf("m1", "m5"), shortcutPublisher.publishedSnapshots.last().map { it.id })
        assertEquals(2, updater.status.value.indexedCount)

        // Repository mutation also triggers resync.
        repo.emitChange(MaskedEmailChange.Upserted(addedMask))
        advanceTimeBy(SystemSearchIndexUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(3, appSearchStore.indexedSnapshots.size)
    }

    @Test
    fun `purges AppSearch and shortcuts immediately on toggle off, App Lock on, demo mode, or sign out`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val activeMask = mask(id = "m1", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository().apply {
            cached = CachedMasks(masks = listOf(activeMask), cachedAt = Instant.now())
        }
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting(enabled = false)
        val systemSearchSetting = FakeSystemSearchSetting(initial = true)
        val appSearchStore = RecordingAppSearchStore()
        val shortcutPublisher = RecordingShortcutPublisher()

        val updater = SystemSearchIndexUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            systemSearchSetting = systemSearchSetting,
            appSearchStore = appSearchStore,
            shortcutPublisher = shortcutPublisher,
        )

        updater.startObserving()
        advanceTimeBy(SystemSearchIndexUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(1, updater.status.value.indexedCount)

        // 1. Toggle off -> immediate purge
        systemSearchSetting.setEnabled(false)
        runCurrent()
        assertEquals(1, appSearchStore.clearCalls)
        assertEquals(1, shortcutPublisher.clearCalls)
        assertEquals(0, updater.status.value.indexedCount)
        assertNull(updater.status.value.lastIndexedAt)

        // Re-enable -> re-indexes
        systemSearchSetting.setEnabled(true)
        advanceTimeBy(SystemSearchIndexUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(1, updater.status.value.indexedCount)

        // 2. App Lock enabled -> immediate purge
        appLockSetting.setAppLockEnabled(true)
        runCurrent()
        assertEquals(2, appSearchStore.clearCalls)
        assertEquals(2, shortcutPublisher.clearCalls)
        assertEquals(0, updater.status.value.indexedCount)

        // Unlock -> re-indexes
        appLockSetting.setAppLockEnabled(false)
        advanceTimeBy(SystemSearchIndexUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(1, updater.status.value.indexedCount)

        // 3. Demo mode -> immediate purge
        sessionRepo.enterDemo()
        runCurrent()
        assertEquals(3, appSearchStore.clearCalls)
        assertEquals(3, shortcutPublisher.clearCalls)
        assertEquals(0, updater.status.value.indexedCount)

        // Back to account -> re-indexes
        sessionRepo.signIn("fmu1-test")
        advanceTimeBy(SystemSearchIndexUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(1, updater.status.value.indexedCount)

        // 4. Sign out -> immediate purge
        sessionRepo.signOut()
        runCurrent()
        assertEquals(4, appSearchStore.clearCalls)
        assertEquals(4, shortcutPublisher.clearCalls)
        assertEquals(0, updater.status.value.indexedCount)
    }

    @Test
    fun `api 26 to 30 falls back cleanly without PlatformStorage AppSearch while publishing dynamic shortcuts`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val context = ApplicationProvider.getApplicationContext<Application>()
        val activeMask = mask(id = "m1", email = "alpha@fastmail.com", state = EmailState.ENABLED, forDomain = "https://alpha.test")
        val repo = FakeMaskedEmailRepository().apply {
            cached = CachedMasks(masks = listOf(activeMask), cachedAt = Instant.now())
        }
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting(enabled = false)
        val systemSearchSetting = FakeSystemSearchSetting(initial = true)
        val shortcutPublisher = RecordingShortcutPublisher()
        // Explicitly simulate API 30 (below Android 12 / API 31).
        val platformStoreApi30 = PlatformMaskAppSearchStore(context = context, sdkInt = 30)

        val updater = SystemSearchIndexUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            systemSearchSetting = systemSearchSetting,
            appSearchStore = platformStoreApi30,
            shortcutPublisher = shortcutPublisher,
        )

        updater.reindexNow()

        assertEquals(1, shortcutPublisher.publishedSnapshots.size)
        assertEquals(listOf("m1"), shortcutPublisher.publishedSnapshots.single().map { it.id })
        assertEquals(1, updater.status.value.indexedCount)
        assertNotNull(updater.status.value.lastIndexedAt)

        // Purge also succeeds on API 30 without throwing.
        updater.purge()
        assertEquals(1, shortcutPublisher.clearCalls)
        assertEquals(0, updater.status.value.indexedCount)
    }

    @Test
    fun `reindexNow falls back to repository fetch when offline cache is empty`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val activeMask = mask(id = "m9", email = "fresh@fastmail.com", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(activeMask)).apply {
            cached = null
        }
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting(enabled = false)
        val systemSearchSetting = FakeSystemSearchSetting(initial = true)
        val appSearchStore = RecordingAppSearchStore()
        val shortcutPublisher = RecordingShortcutPublisher()

        val updater = SystemSearchIndexUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            systemSearchSetting = systemSearchSetting,
            appSearchStore = appSearchStore,
            shortcutPublisher = shortcutPublisher,
        )

        updater.reindexNow()

        assertEquals(listOf("m9"), appSearchStore.indexedSnapshots.single().map { it.id })
        assertEquals(listOf("m9"), shortcutPublisher.publishedSnapshots.single().map { it.id })
        assertEquals(1, updater.status.value.indexedCount)
        assertTrue(repo.getCalls >= 1)
    }
}
