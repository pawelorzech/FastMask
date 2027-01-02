package com.fastmask.data.backup

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.fastmask.core.sha256Hex
import com.fastmask.data.local.AesGcmCrypto
import com.fastmask.data.local.LegacyTokenStore
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.SettingsDataStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.local.WatchedMasksStore
import com.fastmask.domain.model.Accent
import com.fastmask.domain.model.BackupDecryptResult
import com.fastmask.domain.model.BackupRestoreResult
import com.fastmask.domain.model.Language
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.MaskSortField
import com.fastmask.domain.model.RestoreMode
import com.fastmask.domain.model.RowMetadataField
import com.fastmask.domain.model.RowTapAction
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.SortDirection
import com.fastmask.domain.model.SwipeAction
import com.fastmask.domain.model.ThemeMode
import com.fastmask.domain.model.WatchInterval
import com.fastmask.domain.repository.LanguageSetting
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeLanguageSetting
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeWatchedMaskSyncScheduler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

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

    private class CountingPreferencesDataStore(
        private val delegate: DataStore<Preferences>,
    ) : DataStore<Preferences> {
        private val edits = AtomicInteger(0)

        val editCount: Int
            get() = edits.get()

        fun resetEditCount() {
            edits.set(0)
        }

        override val data: Flow<Preferences>
            get() = delegate.data

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            edits.incrementAndGet()
            return delegate.updateData(transform)
        }
    }

    private data class Harness(
        val settingsDataStore: SettingsDataStore,
        val settingsCounter: CountingPreferencesDataStore,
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
        accountId: String = "u-account-a",
        accountIdsByToken: Map<String, String> = mapOf(token to accountId),
        appLockEnabled: Boolean = false,
        fixedTimeMs: Long = 1_798_099_200_000L,
    ): Harness {
        val dir = temp.newFolder()
        val settingsCounter = CountingPreferencesDataStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                produceFile = { File(dir, "settings.preferences_pb") },
            ),
        )
        val settingsDataStore = SettingsDataStore(settingsCounter)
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

        val languageSetting = FakeLanguageSetting(null)
        val appLockSetting = FakeAppLockSetting(enabled = appLockEnabled)
        val sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT)
        val scheduler = FakeWatchedMaskSyncScheduler()

        val repo = SettingsBackupRepositoryImpl(
            settingsDataStore = settingsDataStore,
            languageSetting = languageSetting,
            appLockSetting = appLockSetting,
            pinnedMasksStore = pinnedStore,
            watchedMasksStore = watchedStore,
            tokenStorage = tokenStorage,
            sessionRepository = sessionRepository,
            watchedMaskSyncScheduler = scheduler,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            crypto = SettingsBackupCrypto(defaultIterations = SettingsBackupCrypto.MIN_KDF_ITERATIONS),
            nowEpochMs = { fixedTimeMs },
            resolveAccountId = { currentToken -> accountIdsByToken[currentToken] },
        )
        return Harness(
            settingsDataStore = settingsDataStore,
            settingsCounter = settingsCounter,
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

            source.settingsDataStore.setAccent(Accent.PLUM)
            source.settingsDataStore.setThemeMode(ThemeMode.DARK)
            source.settingsDataStore.setSort(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.DESCENDING))
            source.settingsDataStore.setRowTapAction(RowTapAction.COPY_EMAIL)
            source.settingsDataStore.setSwipeStartToEnd(SwipeAction.PIN_UNPIN)
            source.settingsDataStore.setSwipeEndToStart(SwipeAction.NONE)
            source.settingsDataStore.setConfirmBeforeDisable(true)
            source.settingsDataStore.setShowAddresses(true)
            source.settingsDataStore.setCheckInterval(WatchInterval.ONE_HOUR)
            source.settingsDataStore.setDefaultPrefix("mysite_")
            source.settingsDataStore.setVisibleRowMetadata(setOf(RowMetadataField.DOMAIN, RowMetadataField.TIME))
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

            assertEquals(Accent.PLUM, target.settingsDataStore.accent.first())
            assertEquals(ThemeMode.DARK, target.settingsDataStore.themeMode.first())
            assertEquals(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.DESCENDING), target.settingsDataStore.sort.first())
            assertEquals(RowTapAction.COPY_EMAIL, target.settingsDataStore.rowTapAction.first())
            assertEquals(SwipeAction.PIN_UNPIN, target.settingsDataStore.swipeStartToEnd.first())
            assertEquals(SwipeAction.NONE, target.settingsDataStore.swipeEndToStart.first())
            assertTrue(target.settingsDataStore.confirmBeforeDisable.first())
            assertEquals(true, target.settingsDataStore.showAddresses.first())
            assertEquals(WatchInterval.ONE_HOUR, target.settingsDataStore.currentCheckInterval())
            assertEquals("mysite_", target.settingsDataStore.currentDefaultPrefix())
            assertEquals(
                setOf(RowMetadataField.DOMAIN, RowMetadataField.TIME),
                target.settingsDataStore.visibleRowMetadata.first(),
            )
            assertEquals(Language.POLISH, target.languageSetting.language.first())
            assertEquals(setOf("mask-1", "mask-2"), target.pinnedStore.readPinnedIds(ownerHash))
            assertEquals(
                mapOf("mask-2" to 1_798_099_200_000L, "mask-3" to 1_798_099_200_000L),
                target.watchedStore.readWatchedMasks(ownerHash),
            )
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
        source.settingsDataStore.setCheckInterval(WatchInterval.THREE_HOURS)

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
            mapOf("local-watch" to 300L, "shared-watch" to 1200L, "backup-watch" to 1_798_099_200_000L),
            target.watchedStore.readWatchedMasks(ownerHash),
        )
        assertEquals(listOf(WatchInterval.THREE_HOURS), target.scheduler.scheduledIntervals)

        // Replace mode: overwrite local pins and watches with backup contents.
        assertEquals(BackupRestoreResult.Restored, target.repo.applyRestore(decrypted, RestoreMode.REPLACE))
        assertEquals(setOf("backup-pin", "shared-pin"), target.pinnedStore.readPinnedIds(ownerHash))
        assertEquals(
            mapOf("backup-watch" to 1_798_099_200_000L, "shared-watch" to 1200L),
            target.watchedStore.readWatchedMasks(ownerHash),
        )
    }

    @Test
    fun `different account backup flags mismatch and restores only general preferences without widgetShowAddresses`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sourceToken = "fmu1-account-alpha"
        val targetToken = "fmu1-account-beta"
        val sourceOwner = sourceToken.sha256Hex()
        val targetOwner = targetToken.sha256Hex()

        val source = createHarness(dispatcher, token = sourceToken, accountId = "u-account-alpha")
        source.settingsDataStore.setAccent(Accent.COBALT)
        source.settingsDataStore.setShowAddresses(true)
        source.pinnedStore.setPinned(sourceOwner, setOf("alpha-pin"), pinned = true)
        source.watchedStore.replaceWatched(sourceOwner, mapOf("alpha-watch" to 123L))

        val encrypted = source.repo.createEncryptedBackup("account-passphrase".toCharArray()).getOrThrow()

        val target = createHarness(dispatcher, token = targetToken, accountId = "u-account-beta")
        target.settingsDataStore.setShowAddresses(false)
        target.pinnedStore.setPinned(targetOwner, setOf("beta-pin"), pinned = true)
        target.watchedStore.replaceWatched(targetOwner, mapOf("beta-watch" to 456L))

        val decrypted = (target.repo.decryptBackup(encrypted, "account-passphrase".toCharArray())
            as BackupDecryptResult.Success).backup

        assertTrue(decrypted.summary.isDifferentAccount)

        // Even if caller passes REPLACE, repository enforces PREFERENCES_ONLY for different account
        // and never copies account-specific widgetShowAddresses.
        assertEquals(BackupRestoreResult.Restored, target.repo.applyRestore(decrypted, RestoreMode.REPLACE))
        assertEquals(Accent.COBALT, target.settingsDataStore.accent.first())
        assertFalse(target.settingsDataStore.showAddresses.first())
        assertEquals(setOf("beta-pin"), target.pinnedStore.readPinnedIds(targetOwner))
        assertEquals(mapOf("beta-watch" to 456L), target.watchedStore.readWatchedMasks(targetOwner))
    }

    @Test
    fun `same account with a new rotated token restores pins and watches without flagging different account`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val oldToken = "fmu1-old-device-token"
        val newToken = "fmu1-new-phone-rotated-token"
        val sharedAccountId = "u12345678"
        val oldLocalOwner = oldToken.sha256Hex()
        val newLocalOwner = newToken.sha256Hex()

        val source = createHarness(dispatcher, token = oldToken, accountId = sharedAccountId)
        source.settingsDataStore.setAccent(Accent.SAGE)
        source.settingsDataStore.setShowAddresses(true)
        source.settingsDataStore.setCheckInterval(WatchInterval.ONE_HOUR)
        source.pinnedStore.setPinned(oldLocalOwner, setOf("mask-a", "mask-b"), pinned = true)
        source.watchedStore.replaceWatched(oldLocalOwner, mapOf("mask-b" to 4200L, "mask-c" to 8400L))

        val encrypted = source.repo.createEncryptedBackup("rotated-token-pass".toCharArray()).getOrThrow()

        // New phone signed into the same Fastmail account using a freshly minted API token.
        val target = createHarness(dispatcher, token = newToken, accountId = sharedAccountId)
        val decryptResult = target.repo.decryptBackup(encrypted, "rotated-token-pass".toCharArray())
        assertTrue(decryptResult is BackupDecryptResult.Success)
        val backup = (decryptResult as BackupDecryptResult.Success).backup

        // Must recognize the same account via hashed JMAP account ID, not the API token.
        assertFalse(backup.summary.isDifferentAccount)
        assertEquals(sharedAccountId.sha256Hex(), backup.pinnedOwnerHash)
        assertEquals(sharedAccountId.sha256Hex(), backup.watchedOwnerHash)

        assertEquals(BackupRestoreResult.Restored, target.repo.applyRestore(backup, RestoreMode.MERGE))
        assertEquals(Accent.SAGE, target.settingsDataStore.accent.first())
        assertEquals(true, target.settingsDataStore.showAddresses.first())
        assertEquals(setOf("mask-a", "mask-b"), target.pinnedStore.readPinnedIds(newLocalOwner))
        assertEquals(
            mapOf("mask-b" to 1_798_099_200_000L, "mask-c" to 1_798_099_200_000L),
            target.watchedStore.readWatchedMasks(newLocalOwner),
        )
        assertEquals(listOf(WatchInterval.ONE_HOUR), target.scheduler.scheduledIntervals)
    }

    @Test
    fun `decrypt on account A then switch to account B requires fresh consent and never copies pins watches or widgetShowAddresses`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val tokenA = "fmu1-account-a-switch"
            val tokenB = "fmu1-account-b-switch"
            val ownerA = tokenA.sha256Hex()
            val ownerB = tokenB.sha256Hex()

            val harness = createHarness(
                dispatcher = dispatcher,
                token = tokenA,
                accountIdsByToken = mapOf(tokenA to "u-account-a", tokenB to "u-account-b"),
                appLockEnabled = false,
            )
            harness.settingsDataStore.setAccent(Accent.PLUM)
            harness.settingsDataStore.setShowAddresses(true)
            harness.languageSetting.set(Language.POLISH)
            harness.pinnedStore.setPinned(ownerA, setOf("a-pin"), pinned = true)
            harness.watchedStore.replaceWatched(ownerA, mapOf("a-watch" to 777L))

            val encrypted = harness.repo.createEncryptedBackup("switch-passphrase".toCharArray()).getOrThrow()

            // Preview while signed in as account A: summary says same account.
            val previewA = (harness.repo.decryptBackup(encrypted, "switch-passphrase".toCharArray())
                as BackupDecryptResult.Success).backup
            assertFalse(previewA.summary.isDifferentAccount)

            // Switch active session from A to B after preview (bumps accountGeneration and swaps token).
            harness.tokenStorage.saveToken(tokenB)
            harness.sessionRepository.signIn(tokenB)
            harness.settingsDataStore.setAccent(Accent.AMBER)
            harness.settingsDataStore.setShowAddresses(false)
            harness.languageSetting.set(Language.GERMAN)
            harness.pinnedStore.replacePinned(ownerB, setOf("b-pin"))
            harness.watchedStore.replaceWatched(ownerB, mapOf("b-watch" to 999L))

            // Attempting to apply stale previewA must fail with AccountChanged and mutate NOTHING on B.
            val staleResult = harness.repo.applyRestore(previewA, RestoreMode.REPLACE)
            assertTrue(staleResult is BackupRestoreResult.AccountChanged)
            val refreshed = (staleResult as BackupRestoreResult.AccountChanged).updatedBackup
            assertTrue(refreshed.summary.isDifferentAccount)

            assertEquals(Accent.AMBER, harness.settingsDataStore.accent.first())
            assertFalse(harness.settingsDataStore.showAddresses.first())
            assertEquals(Language.GERMAN, harness.languageSetting.language.first())
            assertEquals(setOf("b-pin"), harness.pinnedStore.readPinnedIds(ownerB))
            assertEquals(mapOf("b-watch" to 999L), harness.watchedStore.readWatchedMasks(ownerB))
            assertTrue(harness.scheduler.scheduledIntervals.isEmpty())

            // Fresh consent on the refreshed preview restores only non-account-specific preferences.
            assertEquals(
                BackupRestoreResult.Restored,
                harness.repo.applyRestore(refreshed, RestoreMode.PREFERENCES_ONLY),
            )
            assertEquals(Accent.PLUM, harness.settingsDataStore.accent.first())
            assertEquals(Language.POLISH, harness.languageSetting.language.first())
            assertFalse(harness.settingsDataStore.showAddresses.first())
            assertEquals(setOf("b-pin"), harness.pinnedStore.readPinnedIds(ownerB))
            assertEquals(mapOf("b-watch" to 999L), harness.watchedStore.readWatchedMasks(ownerB))
        }

    @Test
    fun `sign out mid restore between snapshot and guarded mutation aborts without mutating state`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val token = "fmu1-signout-mid-restore"
        val ownerHash = token.sha256Hex()

        val source = createHarness(dispatcher, token = token)
        source.settingsDataStore.setAccent(Accent.PLUM)
        source.settingsDataStore.setShowAddresses(true)
        source.pinnedStore.setPinned(ownerHash, setOf("pin-1"), pinned = true)
        source.watchedStore.replaceWatched(ownerHash, mapOf("watch-1" to 500L))
        val encrypted = source.repo.createEncryptedBackup("signout-passphrase".toCharArray()).getOrThrow()

        val base = createHarness(dispatcher, token = token)
        base.settingsDataStore.setAccent(Accent.AMBER)
        base.settingsDataStore.setShowAddresses(false)
        base.languageSetting.set(Language.FRENCH)

        val decrypted = (base.repo.decryptBackup(encrypted, "signout-passphrase".toCharArray())
            as BackupDecryptResult.Success).backup

        // Simulate sign-out landing after currentSnapshot() is read, right before withCurrentAccount() runs.
        var signOutOnNextGuard = true
        val racingSessionRepo = object : com.fastmask.domain.repository.SessionRepository by base.sessionRepository {
            override suspend fun <T> withCurrentAccount(
                expectedGeneration: Long,
                block: suspend () -> T,
            ): T? {
                if (signOutOnNextGuard) {
                    signOutOnNextGuard = false
                    base.sessionRepository.signOut()
                }
                return base.sessionRepository.withCurrentAccount(expectedGeneration, block)
            }
        }
        val racingRepo = SettingsBackupRepositoryImpl(
            settingsDataStore = base.settingsDataStore,
            languageSetting = base.languageSetting,
            appLockSetting = base.appLockSetting,
            pinnedMasksStore = base.pinnedStore,
            watchedMasksStore = base.watchedStore,
            tokenStorage = base.tokenStorage,
            sessionRepository = racingSessionRepo,
            watchedMaskSyncScheduler = base.scheduler,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            crypto = SettingsBackupCrypto(defaultIterations = SettingsBackupCrypto.MIN_KDF_ITERATIONS),
            nowEpochMs = { 1_798_099_200_000L },
            resolveAccountId = { "u-account-a" },
        )

        val result = racingRepo.applyRestore(decrypted, RestoreMode.REPLACE)
        assertEquals(BackupRestoreResult.NotSignedIn, result)
        assertEquals(Accent.AMBER, base.settingsDataStore.accent.first())
        assertFalse(base.settingsDataStore.showAddresses.first())
        assertEquals(Language.FRENCH, base.languageSetting.language.first())
        assertTrue(base.pinnedStore.readPinnedIds(ownerHash).isEmpty())
        assertTrue(base.watchedStore.readWatchedMasks(ownerHash).isEmpty())
        assertTrue(base.scheduler.scheduledIntervals.isEmpty())
    }

    @Test
    fun `blank or partially mismatched owner hashes are rejected independently at apply time`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val token = "fmu1-owner-check"
        val accountId = "u-owner-check"
        val localOwnerHash = token.sha256Hex()
        val accountIdentityHash = accountId.sha256Hex()

        val harness = createHarness(dispatcher, token = token, accountId = accountId)
        harness.settingsDataStore.setAccent(Accent.AMBER)
        harness.settingsDataStore.setShowAddresses(false)
        harness.pinnedStore.replacePinned(localOwnerHash, setOf("keep-pin"))
        harness.watchedStore.replaceWatched(localOwnerHash, mapOf("keep-watch" to 10L))

        val basePrefs = com.fastmask.domain.model.PortableSettingsSnapshot(
            accent = Accent.COBALT,
            sort = MaskSort.DEFAULT,
            swipeStartToEnd = SwipeAction.DEFAULT_START_TO_END,
            swipeEndToStart = SwipeAction.DEFAULT_END_TO_START,
            widgetShowAddresses = true,
            watchCheckInterval = WatchInterval.ONE_HOUR,
            language = null,
        )
        val staleSummary = com.fastmask.domain.model.BackupSummary(
            createdAtEpochMs = 1_798_099_200_000L,
            pinnedCount = 1,
            watchedCount = 1,
            preferencesCount = SettingsBackupPayload.PORTABLE_PREFERENCES_COUNT,
            isDifferentAccount = false,
        )

        // Case 1: Blank pinnedOwnerHash with matching watchedOwnerHash.
        val blankPinnedOwner = com.fastmask.domain.model.DecryptedBackup(
            summary = staleSummary,
            preferences = basePrefs,
            pinnedOwnerHash = "   ",
            pinnedIds = setOf("injected-pin"),
            watchedOwnerHash = accountIdentityHash,
            watchedWatermarks = mapOf("injected-watch" to 999L),
            previewAccountGeneration = harness.sessionRepository.accountGeneration,
        )
        val blankResult = harness.repo.applyRestore(blankPinnedOwner, RestoreMode.MERGE)
        assertTrue(blankResult is BackupRestoreResult.AccountChanged)
        assertTrue((blankResult as BackupRestoreResult.AccountChanged).updatedBackup.summary.isDifferentAccount)

        // Case 2: Matching pinnedOwnerHash with mismatched watchedOwnerHash.
        val mismatchedWatchedOwner = com.fastmask.domain.model.DecryptedBackup(
            summary = staleSummary,
            preferences = basePrefs,
            pinnedOwnerHash = accountIdentityHash,
            pinnedIds = setOf("injected-pin"),
            watchedOwnerHash = "different-owner-hash",
            watchedWatermarks = mapOf("injected-watch" to 999L),
            previewAccountGeneration = harness.sessionRepository.accountGeneration,
        )
        val mismatchResult = harness.repo.applyRestore(mismatchedWatchedOwner, RestoreMode.REPLACE)
        assertTrue(mismatchResult is BackupRestoreResult.AccountChanged)
        assertTrue((mismatchResult as BackupRestoreResult.AccountChanged).updatedBackup.summary.isDifferentAccount)

        // Neither attempt mutated local pins, watches, or widgetShowAddresses.
        assertEquals(Accent.AMBER, harness.settingsDataStore.accent.first())
        assertFalse(harness.settingsDataStore.showAddresses.first())
        assertEquals(setOf("keep-pin"), harness.pinnedStore.readPinnedIds(localOwnerHash))
        assertEquals(mapOf("keep-watch" to 10L), harness.watchedStore.readWatchedMasks(localOwnerHash))
    }

    @Test
    fun `armed app lock enforces widget privacy false on restore`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val token = "fmu1-lock-widget-test"

        val source = createHarness(dispatcher, token = token, appLockEnabled = false)
        source.settingsDataStore.setShowAddresses(true)
        val encrypted = source.repo.createEncryptedBackup("widget-passphrase".toCharArray()).getOrThrow()

        val target = createHarness(dispatcher, token = token, appLockEnabled = true)
        val decrypted = (target.repo.decryptBackup(encrypted, "widget-passphrase".toCharArray())
            as BackupDecryptResult.Success).backup

        assertEquals(BackupRestoreResult.Restored, target.repo.applyRestore(decrypted, RestoreMode.MERGE))
        assertFalse(target.settingsDataStore.showAddresses.first())
    }

    @Test
    fun `wrong passphrase and corrupted archive fail cleanly without altering local state`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val token = "fmu1-fail-cleanly"
        val ownerHash = token.sha256Hex()

        val source = createHarness(dispatcher, token = token)
        source.settingsDataStore.setAccent(Accent.SAGE)
        val encrypted = source.repo.createEncryptedBackup("correct-passphrase".toCharArray()).getOrThrow()

        val target = createHarness(dispatcher, token = token)
        target.settingsDataStore.setAccent(Accent.AMBER)
        target.pinnedStore.setPinned(ownerHash, setOf("keep-me"), pinned = true)

        assertEquals(
            BackupDecryptResult.WrongPassphrase,
            target.repo.decryptBackup(encrypted, "wrong-passphrase".toCharArray()),
        )
        assertEquals(
            BackupDecryptResult.InvalidFormat,
            target.repo.decryptBackup("not a backup".toByteArray(), "correct-passphrase".toCharArray()),
        )

        assertEquals(Accent.AMBER, target.settingsDataStore.accent.first())
        assertEquals(setOf("keep-me"), target.pinnedStore.readPinnedIds(ownerHash))
    }

    @Test
    fun `pins and watches are read and restored under the bound account owner`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val owner = "account:bound-owner"
        val source = createHarness(dispatcher)
        source.sessionRepository.accountOwner = owner
        source.pinnedStore.setPinned(owner, setOf("mask-1"), pinned = true)
        source.watchedStore.replaceWatched(owner, mapOf("mask-2" to 700L))

        val encrypted = source.repo.createEncryptedBackup("owner-passphrase".toCharArray()).getOrThrow()

        val target = createHarness(dispatcher)
        target.sessionRepository.accountOwner = owner
        val backup = (target.repo.decryptBackup(encrypted, "owner-passphrase".toCharArray())
            as BackupDecryptResult.Success).backup

        assertEquals(1, backup.summary.pinnedCount)
        assertEquals(1, backup.summary.watchedCount)
        assertEquals(BackupRestoreResult.Restored, target.repo.applyRestore(backup, RestoreMode.REPLACE))
        assertEquals(setOf("mask-1"), target.pinnedStore.readPinnedIds(owner))
        assertEquals(mapOf("mask-2" to 1_798_099_200_000L), target.watchedStore.readWatchedMasks(owner))
    }

    @Test
    fun `own backup is recognised offline from the stored account owner`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val owner = "account:stored-hash"
        val source = createHarness(dispatcher, accountIdsByToken = emptyMap())
        source.sessionRepository.accountOwner = owner
        source.pinnedStore.setPinned(owner, setOf("mask-1"), pinned = true)

        val encrypted = source.repo.createEncryptedBackup("offline-passphrase".toCharArray()).getOrThrow()
        val backup = (source.repo.decryptBackup(encrypted, "offline-passphrase".toCharArray())
            as BackupDecryptResult.Success).backup

        assertFalse(backup.summary.isDifferentAccount)
        assertEquals(BackupRestoreResult.Restored, source.repo.applyRestore(backup, RestoreMode.MERGE))
    }

    @Test
    fun `a restore that fails half way puts the old values back`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val token = "fmu1-rollback"
        val ownerHash = token.sha256Hex()
        val source = createHarness(dispatcher, token = token)
        source.settingsDataStore.setAccent(Accent.PLUM)
        source.settingsDataStore.setThemeMode(ThemeMode.DARK)
        source.settingsDataStore.setSort(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.DESCENDING))
        source.settingsDataStore.setRowTapAction(RowTapAction.COPY_EMAIL)
        source.settingsDataStore.setSwipeStartToEnd(SwipeAction.PIN_UNPIN)
        source.settingsDataStore.setSwipeEndToStart(SwipeAction.NONE)
        source.settingsDataStore.setShowAddresses(true)
        source.settingsDataStore.setCheckInterval(WatchInterval.ONE_HOUR)
        source.pinnedStore.setPinned(ownerHash, setOf("backup-pin"), pinned = true)
        source.watchedStore.replaceWatched(ownerHash, mapOf("backup-watch" to 500L))
        val encrypted = source.repo.createEncryptedBackup("rollback-passphrase".toCharArray()).getOrThrow()

        val target = createHarness(dispatcher, token = token)
        target.settingsDataStore.setAccent(Accent.AMBER)
        target.settingsDataStore.setThemeMode(ThemeMode.LIGHT)
        target.settingsDataStore.setSort(MaskSort.DEFAULT)
        target.settingsDataStore.setRowTapAction(RowTapAction.OPEN_DETAILS)
        target.settingsDataStore.setSwipeStartToEnd(SwipeAction.DEFAULT_START_TO_END)
        target.settingsDataStore.setSwipeEndToStart(SwipeAction.DEFAULT_END_TO_START)
        target.settingsDataStore.setShowAddresses(false)
        target.settingsDataStore.setCheckInterval(WatchInterval.THREE_HOURS)
        target.pinnedStore.setPinned(ownerHash, setOf("local-pin"), pinned = true)
        target.watchedStore.replaceWatched(ownerHash, mapOf("local-watch" to 300L))
        val failingLanguage = object : LanguageSetting by target.languageSetting {
            override suspend fun set(language: Language?) = throw java.io.IOException("disk full")
        }
        val repo = SettingsBackupRepositoryImpl(
            settingsDataStore = target.settingsDataStore,
            languageSetting = failingLanguage,
            appLockSetting = target.appLockSetting,
            pinnedMasksStore = target.pinnedStore,
            watchedMasksStore = target.watchedStore,
            tokenStorage = target.tokenStorage,
            sessionRepository = target.sessionRepository,
            watchedMaskSyncScheduler = target.scheduler,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            crypto = SettingsBackupCrypto(defaultIterations = SettingsBackupCrypto.MIN_KDF_ITERATIONS),
            nowEpochMs = { 1_798_099_200_000L },
            resolveAccountId = { "u-account-a" },
        )
        val backup = (repo.decryptBackup(encrypted, "rollback-passphrase".toCharArray())
            as BackupDecryptResult.Success).backup

        target.settingsCounter.resetEditCount()
        assertEquals(BackupRestoreResult.Failed, repo.applyRestore(backup, RestoreMode.REPLACE))

        // 1 edit for the batched restore write + 1 edit for the batched rollback write.
        assertEquals(2, target.settingsCounter.editCount)
        assertEquals(Accent.AMBER, target.settingsDataStore.accent.first())
        assertEquals(ThemeMode.LIGHT, target.settingsDataStore.themeMode.first())
        assertEquals(MaskSort.DEFAULT, target.settingsDataStore.sort.first())
        assertEquals(RowTapAction.OPEN_DETAILS, target.settingsDataStore.rowTapAction.first())
        assertEquals(SwipeAction.DEFAULT_START_TO_END, target.settingsDataStore.swipeStartToEnd.first())
        assertEquals(SwipeAction.DEFAULT_END_TO_START, target.settingsDataStore.swipeEndToStart.first())
        assertFalse(target.settingsDataStore.showAddresses.first())
        assertEquals(WatchInterval.THREE_HOURS, target.settingsDataStore.currentCheckInterval())
        assertEquals(setOf("local-pin"), target.pinnedStore.readPinnedIds(ownerHash))
        assertEquals(mapOf("local-watch" to 300L), target.watchedStore.readWatchedMasks(ownerHash))
    }

    @Test
    fun `applyRestore performs a single DataStore edit for full and preferences-only restores`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val token = "fmu1-single-edit"
        val source = createHarness(dispatcher, token = token)
        source.settingsDataStore.setAccent(Accent.PLUM)
        source.settingsDataStore.setSort(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.DESCENDING))
        source.settingsDataStore.setSwipeStartToEnd(SwipeAction.PIN_UNPIN)
        source.settingsDataStore.setSwipeEndToStart(SwipeAction.NONE)
        source.settingsDataStore.setShowAddresses(true)
        source.settingsDataStore.setCheckInterval(WatchInterval.ONE_HOUR)

        val encrypted = source.repo.createEncryptedBackup("single-edit-pass".toCharArray()).getOrThrow()

        // Full same-account restore: updates all six keys in 1 DataStore edit.
        val fullTarget = createHarness(dispatcher, token = token)
        val fullBackup = (fullTarget.repo.decryptBackup(encrypted, "single-edit-pass".toCharArray())
            as BackupDecryptResult.Success).backup
        fullTarget.settingsCounter.resetEditCount()

        assertEquals(BackupRestoreResult.Restored, fullTarget.repo.applyRestore(fullBackup, RestoreMode.REPLACE))
        assertEquals(1, fullTarget.settingsCounter.editCount)
        assertEquals(Accent.PLUM, fullTarget.settingsDataStore.accent.first())
        assertTrue(fullTarget.settingsDataStore.showAddresses.first())

        // PREFERENCES_ONLY restore: updates five portable keys in 1 DataStore edit and leaves widgetShowAddresses untouched.
        val prefsOnlyTarget = createHarness(dispatcher, token = token)
        prefsOnlyTarget.settingsDataStore.setShowAddresses(false)
        val prefsOnlyBackup = (prefsOnlyTarget.repo.decryptBackup(encrypted, "single-edit-pass".toCharArray())
            as BackupDecryptResult.Success).backup
        prefsOnlyTarget.settingsCounter.resetEditCount()

        assertEquals(
            BackupRestoreResult.Restored,
            prefsOnlyTarget.repo.applyRestore(prefsOnlyBackup, RestoreMode.PREFERENCES_ONLY),
        )
        assertEquals(1, prefsOnlyTarget.settingsCounter.editCount)
        assertEquals(Accent.PLUM, prefsOnlyTarget.settingsDataStore.accent.first())
        assertFalse(prefsOnlyTarget.settingsDataStore.showAddresses.first())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `unchanged accent sort and quickMaskUsed flows do not re-emit on restore writes`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val token = "fmu1-distinct-emissions"
        val sharedSort = MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.DESCENDING)

        val source = createHarness(dispatcher, token = token)
        source.settingsDataStore.setAccent(Accent.PLUM)
        source.settingsDataStore.setSort(sharedSort)
        source.settingsDataStore.setSwipeStartToEnd(SwipeAction.PIN_UNPIN)
        source.settingsDataStore.setSwipeEndToStart(SwipeAction.NONE)
        source.settingsDataStore.setShowAddresses(true)
        source.settingsDataStore.setCheckInterval(WatchInterval.ONE_HOUR)

        val encrypted = source.repo.createEncryptedBackup("distinct-pass".toCharArray()).getOrThrow()

        val target = createHarness(dispatcher, token = token)
        target.settingsDataStore.setAccent(Accent.PLUM)
        target.settingsDataStore.setSort(sharedSort)
        target.settingsDataStore.setQuickMaskUsed(true)

        val backup = (target.repo.decryptBackup(encrypted, "distinct-pass".toCharArray())
            as BackupDecryptResult.Success).backup

        val accentEmissions = mutableListOf<Accent>()
        val sortEmissions = mutableListOf<MaskSort>()
        val quickMaskEmissions = mutableListOf<Boolean>()
        val collectorDispatcher = UnconfinedTestDispatcher(testScheduler)
        val accentJob = backgroundScope.launch(collectorDispatcher) {
            target.settingsDataStore.accent.collect { accentEmissions += it }
        }
        val sortJob = backgroundScope.launch(collectorDispatcher) {
            target.settingsDataStore.sort.collect { sortEmissions += it }
        }
        val quickMaskJob = backgroundScope.launch(collectorDispatcher) {
            target.settingsDataStore.quickMaskUsed.collect { quickMaskEmissions += it }
        }

        // Wait for initial emissions to settle.
        assertEquals(Accent.PLUM, target.settingsDataStore.accent.first())
        assertEquals(sharedSort, target.settingsDataStore.sort.first())
        assertTrue(target.settingsDataStore.quickMaskUsed.first())
        testScheduler.advanceUntilIdle()

        assertEquals(listOf(Accent.PLUM), accentEmissions)
        assertEquals(listOf(sharedSort), sortEmissions)
        assertEquals(listOf(true), quickMaskEmissions)

        // Restore updates swipe/widget/interval while keeping accent, sort, and quickMaskUsed unchanged.
        assertEquals(BackupRestoreResult.Restored, target.repo.applyRestore(backup, RestoreMode.REPLACE))
        testScheduler.advanceUntilIdle()

        assertEquals(listOf(Accent.PLUM), accentEmissions)
        assertEquals(listOf(sharedSort), sortEmissions)
        assertEquals(listOf(true), quickMaskEmissions)

        accentJob.cancel()
        sortJob.cancel()
        quickMaskJob.cancel()
    }

    @Test
    fun `legacy v1 backup without theme_mode or row_tap_action decodes cleanly reports 8 preferences and preserves local values`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val token = "fmu1-legacy-v1-token"
            val accountId = "u-legacy-v1"
            val accountHash = accountId.sha256Hex()
            val legacyJson = """
                {
                  "version": 1,
                  "created_at_epoch_ms": 1798099200000,
                  "preferences": {
                    "accent": "PLUM",
                    "sort_field": "SITE_DOMAIN",
                    "sort_direction": "DESCENDING",
                    "swipe_start_to_end": "PIN_UNPIN",
                    "swipe_end_to_start": "NONE",
                    "widget_show_addresses": true,
                    "watch_check_interval": "ONE_HOUR",
                    "language_code": "pl"
                  },
                  "pinned_masks": {
                    "owner_hash": "$accountHash",
                    "pinned_ids": ["mask-legacy"]
                  },
                  "watched_masks": {
                    "owner_hash": "$accountHash",
                    "watermarks": {}
                  }
                }
            """.trimIndent()
            val crypto = SettingsBackupCrypto(defaultIterations = SettingsBackupCrypto.MIN_KDF_ITERATIONS)
            val encrypted = crypto.encrypt(legacyJson.toByteArray(Charsets.UTF_8), "legacy-passphrase".toCharArray())

            val target = createHarness(dispatcher, token = token, accountId = accountId)
            target.settingsDataStore.setThemeMode(ThemeMode.DARK)
            target.settingsDataStore.setRowTapAction(RowTapAction.COPY_EMAIL)
            target.settingsDataStore.setConfirmBeforeDisable(true)
            target.settingsDataStore.setDefaultPrefix("keep_me_")
            target.settingsDataStore.setVisibleRowMetadata(setOf(RowMetadataField.DOMAIN))

            val decryptResult = target.repo.decryptBackup(encrypted, "legacy-passphrase".toCharArray())
            assertTrue(decryptResult is BackupDecryptResult.Success)
            val backup = (decryptResult as BackupDecryptResult.Success).backup

            assertEquals(8, backup.summary.preferencesCount)
            assertNull(backup.preferences.themeMode)
            assertNull(backup.preferences.rowTapAction)
            assertNull(backup.preferences.confirmBeforeDisable)
            assertNull(backup.preferences.defaultPrefix)
            assertNull(backup.preferences.visibleRowMetadata)

            assertEquals(BackupRestoreResult.Restored, target.repo.applyRestore(backup, RestoreMode.REPLACE))
            assertEquals(Accent.PLUM, target.settingsDataStore.accent.first())
            assertEquals(Language.POLISH, target.languageSetting.language.first())
            assertEquals(ThemeMode.DARK, target.settingsDataStore.themeMode.first())
            assertEquals(RowTapAction.COPY_EMAIL, target.settingsDataStore.rowTapAction.first())
            assertTrue(target.settingsDataStore.confirmBeforeDisable.first())
            assertEquals("keep_me_", target.settingsDataStore.currentDefaultPrefix())
            assertEquals(setOf(RowMetadataField.DOMAIN), target.settingsDataStore.visibleRowMetadata.first())
        }

    @Test
    fun `backup with unsanitized default_mask_prefix sanitizes on decode and restores cleanly`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val token = "fmu1-sanitize-prefix-token"
        val accountId = "u-sanitize-prefix"
        val accountHash = accountId.sha256Hex()
        val rawPrefix = "My-Prefix!_" + "X".repeat(80)
        val json = """
            {
              "version": 1,
              "created_at_epoch_ms": 1798099200000,
              "preferences": {
                "accent": "AMBER",
                "theme_mode": "SYSTEM",
                "sort_field": "CREATED_AT",
                "sort_direction": "DESCENDING",
                "row_tap_action": "OPEN_DETAILS",
                "swipe_start_to_end": "TOGGLE_STATE",
                "swipe_end_to_start": "ARCHIVE",
                "confirm_before_disable": false,
                "widget_show_addresses": false,
                "watch_check_interval": "OFF",
                "language_code": null,
                "default_mask_prefix": "$rawPrefix",
                "row_metadata_fields": "DOMAIN,STATE,TIME,NOTE"
              },
              "pinned_masks": {
                "owner_hash": "$accountHash",
                "pinned_ids": []
              },
              "watched_masks": {
                "owner_hash": "$accountHash",
                "watermarks": {}
              }
            }
        """.trimIndent()
        val crypto = SettingsBackupCrypto(defaultIterations = SettingsBackupCrypto.MIN_KDF_ITERATIONS)
        val encrypted = crypto.encrypt(json.toByteArray(Charsets.UTF_8), "sanitize-pass".toCharArray())

        val target = createHarness(dispatcher, token = token, accountId = accountId)
        val backup = (target.repo.decryptBackup(encrypted, "sanitize-pass".toCharArray())
            as BackupDecryptResult.Success).backup

        val expected = ("myprefix_" + "x".repeat(80)).take(64)
        assertEquals(SettingsBackupPayload.PORTABLE_PREFERENCES_COUNT, backup.summary.preferencesCount)
        assertEquals(expected, backup.preferences.defaultPrefix)

        assertEquals(BackupRestoreResult.Restored, target.repo.applyRestore(backup, RestoreMode.REPLACE))
        assertEquals(expected, target.settingsDataStore.currentDefaultPrefix())
    }

    @Test
    fun `round trip backup and restore preserves explicit empty row metadata for address-only mode`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val token = "fmu1-address-only-row-metadata"
        val source = createHarness(dispatcher, token = token)
        source.settingsDataStore.setVisibleRowMetadata(emptySet())

        val encrypted = source.repo.createEncryptedBackup("address-only-pass".toCharArray()).getOrThrow()

        val target = createHarness(dispatcher, token = token)
        assertEquals(RowMetadataField.DEFAULT, target.settingsDataStore.visibleRowMetadata.first())

        val backup = (target.repo.decryptBackup(encrypted, "address-only-pass".toCharArray())
            as BackupDecryptResult.Success).backup
        assertEquals(emptySet<RowMetadataField>(), backup.preferences.visibleRowMetadata)
        assertEquals(SettingsBackupPayload.PORTABLE_PREFERENCES_COUNT, backup.summary.preferencesCount)

        assertEquals(BackupRestoreResult.Restored, target.repo.applyRestore(backup, RestoreMode.REPLACE))
        assertEquals(emptySet<RowMetadataField>(), target.settingsDataStore.visibleRowMetadata.first())
    }
}
