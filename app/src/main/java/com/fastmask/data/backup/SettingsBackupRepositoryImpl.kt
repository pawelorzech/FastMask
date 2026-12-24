package com.fastmask.data.backup

import com.fastmask.core.DefaultDispatcher
import com.fastmask.core.IoDispatcher
import com.fastmask.core.runSuspendCatching
import com.fastmask.core.sha256Hex
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.local.WatchedMasksStore
import com.fastmask.domain.model.Accent
import com.fastmask.domain.model.BackupDecryptResult
import com.fastmask.domain.model.BackupRestoreResult
import com.fastmask.domain.model.BackupSummary
import com.fastmask.domain.model.DecryptedBackup
import com.fastmask.domain.model.Language
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.PortableSettingsSnapshot
import com.fastmask.domain.model.RestoreMode
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.SwipeAction
import com.fastmask.domain.model.WatchInterval
import com.fastmask.domain.repository.AccentSetting
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.LanguageSetting
import com.fastmask.domain.repository.MaskSortSetting
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SettingsBackupRepository
import com.fastmask.domain.repository.SwipeActionSetting
import com.fastmask.domain.repository.WatchSettings
import com.fastmask.domain.repository.WatchedMaskSyncScheduler
import com.fastmask.domain.repository.WidgetSetting
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SettingsBackupRepositoryImpl internal constructor(
    private val accentSetting: AccentSetting,
    private val maskSortSetting: MaskSortSetting,
    private val swipeActionSetting: SwipeActionSetting,
    private val widgetSetting: WidgetSetting,
    private val watchSettings: WatchSettings,
    private val languageSetting: LanguageSetting,
    private val appLockSetting: AppLockSetting,
    private val pinnedMasksStore: PinnedMasksStore,
    private val watchedMasksStore: WatchedMasksStore,
    private val tokenStorage: TokenStorage,
    private val sessionRepository: SessionRepository,
    private val watchedMaskSyncScheduler: WatchedMaskSyncScheduler,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @param:DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    private val crypto: SettingsBackupCrypto,
    private val nowEpochMs: () -> Long,
) : SettingsBackupRepository {

    @Inject
    constructor(
        accentSetting: AccentSetting,
        maskSortSetting: MaskSortSetting,
        swipeActionSetting: SwipeActionSetting,
        widgetSetting: WidgetSetting,
        watchSettings: WatchSettings,
        languageSetting: LanguageSetting,
        appLockSetting: AppLockSetting,
        pinnedMasksStore: PinnedMasksStore,
        watchedMasksStore: WatchedMasksStore,
        tokenStorage: TokenStorage,
        sessionRepository: SessionRepository,
        watchedMaskSyncScheduler: WatchedMaskSyncScheduler,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @DefaultDispatcher defaultDispatcher: CoroutineDispatcher,
    ) : this(
        accentSetting = accentSetting,
        maskSortSetting = maskSortSetting,
        swipeActionSetting = swipeActionSetting,
        widgetSetting = widgetSetting,
        watchSettings = watchSettings,
        languageSetting = languageSetting,
        appLockSetting = appLockSetting,
        pinnedMasksStore = pinnedMasksStore,
        watchedMasksStore = watchedMasksStore,
        tokenStorage = tokenStorage,
        sessionRepository = sessionRepository,
        watchedMaskSyncScheduler = watchedMaskSyncScheduler,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher,
        crypto = SettingsBackupCrypto(),
        nowEpochMs = System::currentTimeMillis,
    )

    override suspend fun createEncryptedBackup(passphrase: CharArray): Result<ByteArray> {
        return try {
            runSuspendCatching {
                val sessionSnapshot = sessionRepository.currentSnapshot()
                check(sessionSnapshot.session == Session.ACCOUNT) { "Backup requires a signed-in account" }
                val ownerHash = withContext(ioDispatcher) { currentOwnerHash() }
                    ?: error("No active account token")

                val payload = withContext(ioDispatcher) {
                    val accent = accentSetting.accent.first()
                    val sort = maskSortSetting.sort.first()
                    val swipeStartToEnd = swipeActionSetting.swipeStartToEnd.first()
                    val swipeEndToStart = swipeActionSetting.swipeEndToStart.first()
                    val widgetShowAddresses = widgetSetting.showAddresses.first()
                    val watchInterval = watchSettings.currentCheckInterval()
                    val language = languageSetting.language.first()
                    val pinnedIds = pinnedMasksStore.readPinnedIds(ownerHash).sorted()
                    val watchedWatermarks = watchedMasksStore.readWatchedMasks(ownerHash)

                    SettingsBackupPayload(
                        version = SettingsBackupPayload.CURRENT_SCHEMA_VERSION,
                        createdAtEpochMs = nowEpochMs(),
                        preferences = SettingsBackupPreferences(
                            accent = accent.name,
                            sortField = sort.field.name,
                            sortDirection = sort.direction.name,
                            swipeStartToEnd = swipeStartToEnd.name,
                            swipeEndToStart = swipeEndToStart.name,
                            widgetShowAddresses = widgetShowAddresses,
                            watchCheckInterval = watchInterval.name,
                            languageCode = language?.code,
                        ),
                        pinnedMasks = PinnedMasksBackup(
                            ownerHash = ownerHash,
                            pinnedIds = pinnedIds,
                        ),
                        watchedMasks = WatchedMasksBackup(
                            ownerHash = ownerHash,
                            watermarks = watchedWatermarks,
                        ),
                    )
                }

                withContext(defaultDispatcher) {
                    val serialized = SettingsBackupSerializer.encode(payload)
                    crypto.encrypt(serialized, passphrase)
                }
            }
        } finally {
            passphrase.fill('\u0000')
        }
    }

    override fun hasValidEnvelopeHeader(bytes: ByteArray): Boolean =
        crypto.hasEnvelopeHeader(bytes)

    override suspend fun decryptBackup(bytes: ByteArray, passphrase: CharArray): BackupDecryptResult {
        return try {
            val plaintext = try {
                withContext(defaultDispatcher) {
                    crypto.decrypt(bytes, passphrase)
                }
            } catch (_: WrongBackupPassphraseException) {
                return BackupDecryptResult.WrongPassphrase
            } catch (_: InvalidBackupEnvelopeException) {
                return BackupDecryptResult.InvalidFormat
            } catch (_: Exception) {
                return BackupDecryptResult.InvalidFormat
            }

            val payload = try {
                SettingsBackupSerializer.decode(plaintext)
            } catch (_: Exception) {
                return BackupDecryptResult.InvalidFormat
            } finally {
                plaintext.fill(0)
            }

            if (payload.version != SettingsBackupPayload.CURRENT_SCHEMA_VERSION) {
                return BackupDecryptResult.InvalidFormat
            }

            val currentOwner = withContext(ioDispatcher) { currentOwnerHash() }
            val backupOwners = listOfNotNull(
                payload.pinnedMasks.ownerHash?.takeIf { it.isNotBlank() },
                payload.watchedMasks.ownerHash?.takeIf { it.isNotBlank() },
            )
            val isDifferentAccount = currentOwner != null &&
                backupOwners.any { it != currentOwner }

            val prefs = PortableSettingsSnapshot(
                accent = Accent.fromName(payload.preferences.accent),
                sort = MaskSort.fromStored(
                    fieldName = payload.preferences.sortField,
                    directionName = payload.preferences.sortDirection,
                ),
                swipeStartToEnd = SwipeAction.fromName(
                    payload.preferences.swipeStartToEnd,
                    SwipeAction.DEFAULT_START_TO_END,
                ),
                swipeEndToStart = SwipeAction.fromName(
                    payload.preferences.swipeEndToStart,
                    SwipeAction.DEFAULT_END_TO_START,
                ),
                widgetShowAddresses = payload.preferences.widgetShowAddresses,
                watchCheckInterval = WatchInterval.fromName(payload.preferences.watchCheckInterval),
                language = Language.fromCode(payload.preferences.languageCode),
            )

            val pinnedIds = payload.pinnedMasks.pinnedIds
                .filter { it.isNotBlank() }
                .toCollection(LinkedHashSet())
            val watchedWatermarks = payload.watchedMasks.watermarks
                .filterKeys { it.isNotBlank() }

            val summary = BackupSummary(
                createdAtEpochMs = payload.createdAtEpochMs,
                pinnedCount = pinnedIds.size,
                watchedCount = watchedWatermarks.size,
                preferencesCount = SettingsBackupPayload.PORTABLE_PREFERENCES_COUNT,
                isDifferentAccount = isDifferentAccount,
            )

            BackupDecryptResult.Success(
                DecryptedBackup(
                    summary = summary,
                    preferences = prefs,
                    pinnedOwnerHash = payload.pinnedMasks.ownerHash,
                    pinnedIds = pinnedIds,
                    watchedOwnerHash = payload.watchedMasks.ownerHash,
                    watchedWatermarks = watchedWatermarks,
                ),
            )
        } finally {
            passphrase.fill('\u0000')
        }
    }

    override suspend fun applyRestore(backup: DecryptedBackup, mode: RestoreMode): BackupRestoreResult {
        val snapshot = sessionRepository.currentSnapshot()
        if (snapshot.session != Session.ACCOUNT) return BackupRestoreResult.NotSignedIn

        val applied = runSuspendCatching {
            val ownerHash = withContext(ioDispatcher) { currentOwnerHash() }
                ?: return BackupRestoreResult.NotSignedIn

            val effectiveMode = if (backup.summary.isDifferentAccount) {
                RestoreMode.PREFERENCES_ONLY
            } else {
                mode
            }

            withContext(ioDispatcher) {
                val prefs = backup.preferences
                accentSetting.setAccent(prefs.accent)
                maskSortSetting.setSort(prefs.sort)
                swipeActionSetting.setSwipeStartToEnd(prefs.swipeStartToEnd)
                swipeActionSetting.setSwipeEndToStart(prefs.swipeEndToStart)
                watchSettings.setCheckInterval(prefs.watchCheckInterval)

                // Enforce widget privacy when biometric app lock is armed on this device.
                val appLockArmed = appLockSetting.lockAtLaunch()
                val effectiveShowAddresses = if (appLockArmed) false else prefs.widgetShowAddresses
                widgetSetting.setShowAddresses(effectiveShowAddresses)

                val resultingWatched: Map<String, Long> = when (effectiveMode) {
                    RestoreMode.MERGE -> {
                        if (backup.pinnedIds.isNotEmpty()) {
                            pinnedMasksStore.setPinned(ownerHash, backup.pinnedIds, pinned = true)
                        }
                        if (backup.watchedWatermarks.isNotEmpty()) {
                            watchedMasksStore.mergeWatched(ownerHash, backup.watchedWatermarks)
                        } else {
                            watchedMasksStore.readWatchedMasks(ownerHash)
                        }
                    }
                    RestoreMode.REPLACE -> {
                        pinnedMasksStore.replacePinned(ownerHash, backup.pinnedIds)
                        watchedMasksStore.replaceWatched(ownerHash, backup.watchedWatermarks)
                    }
                    RestoreMode.PREFERENCES_ONLY -> {
                        watchedMasksStore.readWatchedMasks(ownerHash)
                    }
                }

                if (resultingWatched.isNotEmpty()) {
                    watchedMaskSyncScheduler.schedule(prefs.watchCheckInterval)
                } else if (effectiveMode == RestoreMode.REPLACE) {
                    watchedMaskSyncScheduler.cancel()
                }
            }

            // Apply language last: AppCompatDelegate.setApplicationLocales touches Main.
            languageSetting.set(backup.preferences.language)
        }

        return if (applied.isSuccess) BackupRestoreResult.Restored else BackupRestoreResult.Failed
    }

    private fun currentOwnerHash(): String? = tokenStorage.getToken()?.sha256Hex()
}
