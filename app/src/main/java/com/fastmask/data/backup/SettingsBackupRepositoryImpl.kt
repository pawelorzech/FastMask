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

                val payload = sessionRepository.withCurrentAccount(sessionSnapshot.accountGeneration) {
                    withContext(ioDispatcher) {
                        val ownerHash = currentOwnerHash()?.takeIf { it.isNotBlank() }
                            ?: error("No active account token")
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
                } ?: error("Backup requires an active signed-in account")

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

            val snapshot = sessionRepository.currentSnapshot()
            val currentOwner = if (snapshot.session == Session.ACCOUNT) {
                sessionRepository.withCurrentAccount(snapshot.accountGeneration) {
                    withContext(ioDispatcher) { currentOwnerHash() }
                }
            } else {
                null
            }
            val pinnedOwnerMatches = ownerMatches(payload.pinnedMasks.ownerHash, currentOwner)
            val watchedOwnerMatches = ownerMatches(payload.watchedMasks.ownerHash, currentOwner)
            val isDifferentAccount = !pinnedOwnerMatches || !watchedOwnerMatches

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
                    previewAccountGeneration = snapshot.accountGeneration,
                ),
            )
        } finally {
            passphrase.fill('\u0000')
        }
    }

    override suspend fun applyRestore(backup: DecryptedBackup, mode: RestoreMode): BackupRestoreResult {
        val snapshot = sessionRepository.currentSnapshot()
        if (snapshot.session != Session.ACCOUNT) return BackupRestoreResult.NotSignedIn

        var outcome: BackupRestoreResult = BackupRestoreResult.NotSignedIn
        val applied = runSuspendCatching {
            val guardedOutcome = sessionRepository.withCurrentAccount(snapshot.accountGeneration) {
                val ownerHash = withContext(ioDispatcher) { currentOwnerHash() }
                    ?.takeIf { it.isNotBlank() }
                    ?: return@withCurrentAccount BackupRestoreResult.NotSignedIn

                val pinnedOwnerMatches = ownerMatches(backup.pinnedOwnerHash, ownerHash)
                val watchedOwnerMatches = ownerMatches(backup.watchedOwnerHash, ownerHash)
                val isDifferentAccountNow = !pinnedOwnerMatches || !watchedOwnerMatches

                val previewStale = backup.previewAccountGeneration != snapshot.accountGeneration ||
                    (!backup.summary.isDifferentAccount && isDifferentAccountNow)
                if (previewStale) {
                    val refreshed = DecryptedBackup(
                        summary = backup.summary.copy(isDifferentAccount = isDifferentAccountNow),
                        preferences = backup.preferences,
                        pinnedOwnerHash = backup.pinnedOwnerHash,
                        pinnedIds = backup.pinnedIds,
                        watchedOwnerHash = backup.watchedOwnerHash,
                        watchedWatermarks = backup.watchedWatermarks,
                        previewAccountGeneration = snapshot.accountGeneration,
                    )
                    return@withCurrentAccount BackupRestoreResult.AccountChanged(refreshed)
                }

                val effectiveMode = if (isDifferentAccountNow) {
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

                    // widgetShowAddresses is an account-specific privacy choice; never copy it
                    // across accounts (even in PREFERENCES_ONLY) and keep it off when app lock is armed.
                    if (!isDifferentAccountNow && effectiveMode != RestoreMode.PREFERENCES_ONLY) {
                        val appLockArmed = appLockSetting.lockAtLaunch()
                        val effectiveShowAddresses = if (appLockArmed) false else prefs.widgetShowAddresses
                        widgetSetting.setShowAddresses(effectiveShowAddresses)
                    }

                    val resultingWatched: Map<String, Long> = when (effectiveMode) {
                        RestoreMode.MERGE -> {
                            if (pinnedOwnerMatches && backup.pinnedIds.isNotEmpty()) {
                                pinnedMasksStore.setPinned(ownerHash, backup.pinnedIds, pinned = true)
                            }
                            if (watchedOwnerMatches && backup.watchedWatermarks.isNotEmpty()) {
                                watchedMasksStore.mergeWatched(ownerHash, backup.watchedWatermarks)
                            } else {
                                watchedMasksStore.readWatchedMasks(ownerHash)
                            }
                        }
                        RestoreMode.REPLACE -> {
                            if (pinnedOwnerMatches) {
                                pinnedMasksStore.replacePinned(ownerHash, backup.pinnedIds)
                            }
                            if (watchedOwnerMatches) {
                                watchedMasksStore.replaceWatched(ownerHash, backup.watchedWatermarks)
                            } else {
                                watchedMasksStore.readWatchedMasks(ownerHash)
                            }
                        }
                        RestoreMode.PREFERENCES_ONLY -> {
                            watchedMasksStore.readWatchedMasks(ownerHash)
                        }
                    }

                    if (resultingWatched.isNotEmpty()) {
                        watchedMaskSyncScheduler.schedule(prefs.watchCheckInterval)
                    } else if (effectiveMode == RestoreMode.REPLACE && watchedOwnerMatches) {
                        watchedMaskSyncScheduler.cancel()
                    }
                }

                // Apply language last inside the session-guarded block so sign-out cannot interleave.
                languageSetting.set(backup.preferences.language)
                BackupRestoreResult.Restored
            }
            outcome = guardedOutcome ?: BackupRestoreResult.NotSignedIn
        }

        return if (applied.isSuccess) outcome else BackupRestoreResult.Failed
    }

    private fun currentOwnerHash(): String? = tokenStorage.getToken()?.sha256Hex()

    private fun ownerMatches(backupOwner: String?, currentOwner: String?): Boolean =
        !currentOwner.isNullOrBlank() &&
            !backupOwner.isNullOrBlank() &&
            backupOwner == currentOwner
}
