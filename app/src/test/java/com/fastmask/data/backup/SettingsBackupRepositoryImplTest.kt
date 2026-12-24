package com.fastmask.data.backup

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import com.fastmask.core.sha256Hex
import com.fastmask.data.local.AesGcmCrypto
import com.fastmask.data.local.LegacyTokenStore
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.local.WatchedMasksStore
import com.fastmask.domain.model.Accent
import com.fastmask.domain.model.BackupDecryptResult
import com.fastmask.domain.model.BackupRestoreResult
import com.fastmask.domain.model.Language
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.MaskSortField
import com.fastmask.domain.model.RestoreMode
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.SortDirection
import com.fastmask.domain.model.SwipeAction
import com.fastmask.domain.model.WatchInterval
import com.fastmask.testutil.FakeAccentSetting
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeLanguageSetting
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeWatchSettings
import com.fastmask.testutil.FakeWatchedMaskSyncScheduler
import com.fastmask.testutil.FakeWidgetSetting
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SettingsBackupRepositoryImplTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class PassThroughCrypto : AesGcmCrypto {
        override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray = plaintext.copyOf()
        override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray = envelope.copyOf()
        override fun hasEnvelopeHeader(bytes: ByteArray): Boolean = true
    }

    private class EmptyLegacyTokenStore : LegacyTokenStore {
        override fun hasLegacyStore(): Boolean = false
        override fun readToken(): String? = null
        override fun deleteLegacyStore() = Unit
    }

    private data class Harness(
        val accentSetting: FakeAccentSetting,
        val sortSetting: FakeMaskSortSetting,
        val swipeSetting: FakeSwipeActionSetting,
        val widgetSetting: FakeWidgetSetting,
        val watchSettings: FakeWatchSettings,
        val languageSetting: FakeLanguageSetting,
        val appLockSetting: FakeAppLockSetting,
        val pinnedStore: PinnedMasksStore,
        val watchedStore: WatchedMasksStore,
        val tokenStorage: TokenStorage,
        val sessionRepository: FakeSessionRepository,
        val scheduler: FakeWatchedMaskSyncScheduler,
        val repo: SettingsBackupRepositoryImpl,
    )

    private fun createHarness(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        token: String = "fmu1-secret-api-token-account-a",
        appLockEnabled: Boolean = false,
        fixedTimeMs: Long = 1_798_099_200_000L,
    ): Harness {
        val dir = temp.newFolder()
        val pinnedStore = PinnedMasksStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                produceFile = { File(dir, "pinned.preferences_pb") },
            ),
        )
        val watchedStore = WatchedMasksStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                produceFile = { File(dir, "watched.preferences_pb") },
            ),
        )
        val tokenStorage = TokenStorage(
            filesDir = File(dir, "tokens").apply { mkdirs() },
            crypto = PassThroughCrypto(),
            legacyStore = EmptyLegacyTokenStore(),
        ).apply { saveToken(token) }

        val accentSetting = FakeAccentSetting(Accent.DYNAMIC)
        val sortSetting = FakeMaskSortSetting(MaskSort.DEFAULT)
        val swipeSetting = FakeSwipeActionSetting()
        val widgetSetting = FakeWidgetSetting(false)
        val watchSettings = FakeWatchSettings(WatchInterval.DEFAULT)
        val languageSetting = FakeLanguageSetting(null)
        val appLockSetting = FakeAppLockSetting(enabled = appLockEnabled)
        val sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT)
        val scheduler = FakeWatchedMaskSyncScheduler()

        val repo = SettingsBackupRepositoryImpl(
            accentSetting = accentSetting,
            maskSortSetting = sortSetting,
            swipeActionSetting = swipeSetting,
            widgetSetting = widgetSetting,
            watchSettings = watchSettings,
            languageSetting = languageSetting,
            appLockSetting = appLockSetting,
            pinnedMasksStore = pinnedStore,
            watchedMasksStore = watchedStore,
            tokenStorage = tokenStorage,
            sessionRepository = sessionRepository,
            watchedMaskSyncScheduler = scheduler,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            crypto = SettingsBackupCrypto(),
            nowEpochMs = { fixedTimeMs },
        )
        return Harness(
            accentSetting = accentSetting,
            sortSetting = sortSetting,
            swipeSetting = swipeSetting,
            widgetSetting = widgetSetting,
            watchSettings = watchSettings,
            languageSetting = languageSetting,
            appLockSetting = appLockSetting,
            pinnedStore = pinnedStore,
            watchedStore = watchedStore,
            tokenStorage = tokenStorage,
            sessionRepository = sessionRepository,
            scheduler = scheduler,
            repo = repo,
        )
    }

    @Test
    fun `round trip backup and restore preserves all portable preferences pins and watches without leaking token`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val token = "fmu1-super-secret-token-12345"
            val ownerHash = token.sha256Hex()
            val source = createHarness(dispatcher, token = token, appLockEnabled = true)

            source.accentSetting.setAccent(Accent.PLUM)
            source.sortSetting.setSort(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.DESCENDING))
            source.swipeSetting.setSwipeStartToEnd(SwipeAction.PIN_UNPIN)
            source.swipeSetting.setSwipeEndToStart(SwipeAction.NONE)
            source.widgetSetting.setShowAddresses(true)
            source.watchSettings.setCheckInterval(WatchInterval.ONE_HOUR)
            source.languageSetting.set(Language.POLISH)
            source.pinnedStore.setPinned(ownerHash, setOf("mask-1", "mask-2"), pinned = true)
            source.watchedStore.replaceWatched(ownerHash, mapOf("mask-2" to 1000L, "mask-3" to 2000L))

            val encrypted = source.repo.createEncryptedBackup("my-backup-pass".toCharArray()).getOrThrow()

            // Verify raw encrypted bytes do not contain plaintext secrets or settings.
            val rawText = encrypted.decodeToString()
            assertFalse(rawText.contains(token))
            assertFalse(rawText.contains("PLUM"))
            assertFalse(rawText.contains("mask-1"))

            // Decrypt on a fresh device signed into the same account (with app lock off).
            val target = createHarness(dispatcher, token = token, appLockEnabled = false)
            val decryptResult = target.repo.decryptBackup(encrypted, "my-backup-pass".toCharArray())
            assertTrue(decryptResult is BackupDecryptResult.Success)
            val backup = (decryptResult as BackupDecryptResult.Success).backup

            assertEquals(2, backup.summary.pinnedCount)
            assertEquals(2, backup.summary.watchedCount)
            assertEquals(SettingsBackupPayload.PORTABLE_PREFERENCES_COUNT, backup.summary.preferencesCount)
            assertFalse(backup.summary.isDifferentAccount)

            val restoreResult = target.repo.applyRestore(backup, RestoreMode.REPLACE)
            assertEquals(BackupRestoreResult.Restored, restoreResult)

            assertEquals(Accent.PLUM, target.accentSetting.accent.first())
            assertEquals(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.DESCENDING), target.sortSetting.sort.first())
            assertEquals(SwipeAction.PIN_UNPIN, target.swipeSetting.swipeStartToEnd.first())
            assertEquals(SwipeAction.NONE, target.swipeSetting.swipeEndToStart.first())
            assertEquals(true, target.widgetSetting.showAddresses.first())
            assertEquals(WatchInterval.ONE_HOUR, target.watchSettings.currentCheckInterval())
            assertEquals(Language.POLISH, target.languageSetting.language.first())
            assertEquals(setOf("mask-1", "mask-2"), target.pinnedStore.readPinnedIds(ownerHash))
            assertEquals(mapOf("mask-2" to 1000L, "mask-3" to 2000L), target.watchedStore.readWatchedMasks(ownerHash))
            // App lock was NEVER exported or enabled on target.
            assertFalse(target.appLockSetting.isAppLockEnabled())
            // Background watch sync is rescheduled at the restored interval.
            assertEquals(listOf(WatchInterval.ONE_HOUR), target.scheduler.scheduledIntervals)
        }

    @Test
    fun `merge mode unions pins and merges watch watermarks while replace mode overwrites them`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val token = "fmu1-account-merge-replace"
        val ownerHash = token.sha256Hex()
        val source = createHarness(dispatcher, token = token)

        source.pinnedStore.setPinned(ownerHash, setOf("backup-pin", "shared-pin"), pinned = true)
        source.watchedStore.replaceWatched(ownerHash, mapOf("backup-watch" to 500L, "shared-watch" to 900L))
        source.watchSettings.setCheckInterval(WatchInterval.THREE_HOURS)

        val encrypted = source.repo.createEncryptedBackup("merge-passphrase".toCharArray()).getOrThrow()

        // Target has existing pins and watches.
        val target = createHarness(dispatcher, token = token)
        target.pinnedStore.setPinned(ownerHash, setOf("local-pin", "shared-pin"), pinned = true)
        target.watchedStore.replaceWatched(ownerHash, mapOf("local-watch" to 300L, "shared-watch" to 1200L))

        val decrypted = (target.repo.decryptBackup(encrypted, "merge-passphrase".toCharArray())
            as BackupDecryptResult.Success).backup

        // Merge mode: union pins, keep max watermark on shared watch, add backup watch.
        assertEquals(BackupRestoreResult.Restored, target.repo.applyRestore(decrypted, RestoreMode.MERGE))
        assertEquals(setOf("local-pin", "shared-pin", "backup-pin"), target.pinnedStore.readPinnedIds(ownerHash))
        assertEquals(
            mapOf("local-watch" to 300L, "shared-watch" to 1200L, "backup-watch" to 500L),
            target.watchedStore.readWatchedMasks(ownerHash),
        )
        assertEquals(listOf(WatchInterval.THREE_HOURS), target.scheduler.scheduledIntervals)

        // Replace mode: overwrite local pins and watches with backup contents.
        assertEquals(BackupRestoreResult.Restored, target.repo.applyRestore(decrypted, RestoreMode.REPLACE))
        assertEquals(setOf("backup-pin", "shared-pin"), target.pinnedStore.readPinnedIds(ownerHash))
        assertEquals(
            mapOf("backup-watch" to 500L, "shared-watch" to 900L),
            target.watchedStore.readWatchedMasks(ownerHash),
        )
    }

    @Test
    fun `different account backup flags mismatch and restores only general preferences`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sourceToken = "fmu1-account-alpha"
        val targetToken = "fmu1-account-beta"
        val sourceOwner = sourceToken.sha256Hex()
        val targetOwner = targetToken.sha256Hex()

        val source = createHarness(dispatcher, token = sourceToken)
        source.accentSetting.setAccent(Accent.COBALT)
        source.pinnedStore.setPinned(sourceOwner, setOf("alpha-pin"), pinned = true)
        source.watchedStore.replaceWatched(sourceOwner, mapOf("alpha-watch" to 123L))

        val encrypted = source.repo.createEncryptedBackup("account-passphrase".toCharArray()).getOrThrow()

        val target = createHarness(dispatcher, token = targetToken)
        target.pinnedStore.setPinned(targetOwner, setOf("beta-pin"), pinned = true)
        target.watchedStore.replaceWatched(targetOwner, mapOf("beta-watch" to 456L))

        val decrypted = (target.repo.decryptBackup(encrypted, "account-passphrase".toCharArray())
            as BackupDecryptResult.Success).backup

        assertTrue(decrypted.summary.isDifferentAccount)

        // Even if caller passes REPLACE, repository enforces PREFERENCES_ONLY for different account.
        assertEquals(BackupRestoreResult.Restored, target.repo.applyRestore(decrypted, RestoreMode.REPLACE))
        assertEquals(Accent.COBALT, target.accentSetting.accent.first())
        assertEquals(setOf("beta-pin"), target.pinnedStore.readPinnedIds(targetOwner))
        assertEquals(mapOf("beta-watch" to 456L), target.watchedStore.readWatchedMasks(targetOwner))
    }

    @Test
    fun `armed app lock enforces widget privacy false on restore`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val token = "fmu1-lock-widget-test"

        val source = createHarness(dispatcher, token = token, appLockEnabled = false)
        source.widgetSetting.setShowAddresses(true)
        val encrypted = source.repo.createEncryptedBackup("widget-passphrase".toCharArray()).getOrThrow()

        val target = createHarness(dispatcher, token = token, appLockEnabled = true)
        val decrypted = (target.repo.decryptBackup(encrypted, "widget-passphrase".toCharArray())
            as BackupDecryptResult.Success).backup

        assertEquals(BackupRestoreResult.Restored, target.repo.applyRestore(decrypted, RestoreMode.MERGE))
        assertFalse(target.widgetSetting.showAddresses.first())
    }

    @Test
    fun `wrong passphrase and corrupted archive fail cleanly without altering local state`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val token = "fmu1-fail-cleanly"
        val ownerHash = token.sha256Hex()

        val source = createHarness(dispatcher, token = token)
        source.accentSetting.setAccent(Accent.SAGE)
        val encrypted = source.repo.createEncryptedBackup("correct-passphrase".toCharArray()).getOrThrow()

        val target = createHarness(dispatcher, token = token)
        target.accentSetting.setAccent(Accent.AMBER)
        target.pinnedStore.setPinned(ownerHash, setOf("keep-me"), pinned = true)

        assertEquals(
            BackupDecryptResult.WrongPassphrase,
            target.repo.decryptBackup(encrypted, "wrong-passphrase".toCharArray()),
        )
        assertEquals(
            BackupDecryptResult.InvalidFormat,
            target.repo.decryptBackup("not a backup".toByteArray(), "correct-passphrase".toCharArray()),
        )

        assertEquals(Accent.AMBER, target.accentSetting.accent.first())
        assertEquals(setOf("keep-me"), target.pinnedStore.readPinnedIds(ownerHash))
    }
}
