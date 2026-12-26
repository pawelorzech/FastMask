package com.fastmask.data.backup

import com.fastmask.core.DefaultDispatcher
import com.fastmask.core.IoDispatcher
import com.fastmask.core.runSuspendCatching
import com.fastmask.core.sha256Hex
import com.fastmask.data.api.JmapApi
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.local.WatchedMasksStore
import com.fastmask.domain.diagnostics.LocalErrorLogger
import com.fastmask.domain.diagnostics.LocalErrorSubsystem
import com.fastmask.domain.diagnostics.NoOpLocalErrorLogger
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
import com.fastmask.domain.repository.ACCOUNT_OWNER_PREFIX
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
import kotlinx.coroutines.NonCancellable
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
    private val resolveAccountId: suspend (String) -> String?,
    private val localErrorLogger: LocalErrorLogger = NoOpLocalErrorLogger,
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
        jmapApi: JmapApi,
        sessionRepository: SessionRepository,
        watchedMaskSyncScheduler: WatchedMaskSyncScheduler,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @DefaultDispatcher defaultDispatcher: CoroutineDispatcher,
        localErrorLogger: LocalErrorLogger,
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
        resolveAccountId = { token -> jmapApi.getAccountId(token).getOrNull() },
        localErrorLogger = localErrorLogger,
    )

    override suspend fun createEncryptedBackup(passphrase: CharArray): Result<ByteArray> {
        return try {
            runSuspendCatching {
                val sessionSnapshot = sessionRepository.currentSnapshot()
                check(sessionSnapshot.session == Session.ACCOUNT) { "Backup requires a signed-in account" }

                val token = sessionRepository.withCurrentAccount(sessionSnapshot.accountGeneration) {
                    withContext(ioDispatcher) { currentToken() }
                } ?: error("No active account token")

                // Resolve stable JMAP account identity outside the session lock so network I/O
                // never blocks sign-in or sign-out transitions.
                val accountIdentityHash = resolveAccountIdentityHash(token)
                    ?: error("Unable to resolve account identity")

                val payload = sessionRepository.withCurrentAccount(sessionSnapshot.accountGeneration) {
                    withContext(ioDispatcher) {
                        val liveToken = currentToken() ?: error("No active account token")
                        check(liveToken == token) { "Active account token changed during backup" }
                        val localOwnerHash = localOwner(liveToken)
                        val accent = accentSetting.accent.first()
                        val sort = maskSortSetting.sort.first()
                        val swipeStartToEnd = swipeActionSetting.swipeStartToEnd.first()
                        val swipeEndToStart = swipeActionSetting.swipeEndToStart.first()
                        val widgetShowAddresses = widgetSetting.showAddresses.first()
                        val watchInterval = watchSettings.currentCheckInterval()
                        val language = languageSetting.language.first()
                        val pinnedIds = pinnedMasksStore.readPinnedIds(localOwnerHash).sorted()
                        val watchedWatermarks = watchedMasksStore.readWatchedMasks(localOwnerHash)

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
                                ownerHash = accountIdentityHash,
                                pinnedIds = pinnedIds,
                            ),
                            watchedMasks = WatchedMasksBackup(
                                ownerHash = accountIdentityHash,
                                watermarks = watchedWatermarks,
                            ),
                        )
                    }
                } ?: error("Backup requires an active signed-in account")

                withContext(defaultDispatcher) {
                    val serialized = SettingsBackupSerializer.encode(payload)
                    crypto.encrypt(serialized, passphrase)
                }
            }.onFailure { error ->
                localErrorLogger.record(
                    subsystem = LocalErrorSubsystem.BACKUP,
                    source = "Encrypted backup creation",
                    throwable = error,
                )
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
            } catch (error: WrongBackupPassphraseException) {
                localErrorLogger.record(
                    subsystem = LocalErrorSubsystem.BACKUP,
                    source = "Encrypted backup decryption",
                    throwable = error,
                    messageOverride = "Wrong backup passphrase",
                )
                return BackupDecryptResult.WrongPassphrase
            } catch (error: InvalidBackupEnvelopeException) {
                localErrorLogger.record(
                    subsystem = LocalErrorSubsystem.BACKUP,
                    source = "Encrypted backup decryption",
                    throwable = error,
                    messageOverride = "Invalid backup format",
                )
                return BackupDecryptResult.InvalidFormat
            } catch (error: Exception) {
                localErrorLogger.record(
                    subsystem = LocalErrorSubsystem.BACKUP,
                    source = "Encrypted backup decryption",
                    throwable = error,
                    messageOverride = "Backup decryption failed",
                )
                return BackupDecryptResult.InvalidFormat
            }

            val payload = try {
                SettingsBackupSerializer.decode(plaintext)
            } catch (error: Exception) {
                localErrorLogger.record(
                    subsystem = LocalErrorSubsystem.BACKUP,
                    source = "Encrypted backup decode",
                    throwable = error,
                    messageOverride = "Invalid backup payload",
                )
                return BackupDecryptResult.InvalidFormat
            } finally {
                plaintext.fill(0)
            }

            if (payload.version != SettingsBackupPayload.CURRENT_SCHEMA_VERSION) {
                return BackupDecryptResult.InvalidFormat
            }

            val snapshot = sessionRepository.currentSnapshot()
            val token = if (snapshot.session == Session.ACCOUNT) {
                sessionRepository.withCurrentAccount(snapshot.accountGeneration) {
                    withContext(ioDispatcher) { currentToken() }
                }
            } else {
                null
            }
            val resolvedAccountHash = if (token != null) {
                resolveAccountIdentityHash(token)
            } else {
                null
            }
            val currentAccountHash = if (token != null && resolvedAccountHash != null) {
                sessionRepository.withCurrentAccount(snapshot.accountGeneration) {
                    val liveToken = withContext(ioDispatcher) { currentToken() }
                    if (liveToken == token) resolvedAccountHash else null
                }
            } else {
                null
            }
            val pinnedOwnerMatches = ownerMatches(payload.pinnedMasks.ownerHash, currentAccountHash)
            val watchedOwnerMatches = ownerMatches(payload.watchedMasks.ownerHash, currentAccountHash)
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
            val token = sessionRepository.withCurrentAccount(snapshot.accountGeneration) {
                withContext(ioDispatcher) { currentToken() }
            } ?: return BackupRestoreResult.NotSignedIn

            // Resolve stable JMAP account identity outside the session lock so network I/O
            // never blocks sign-in or sign-out transitions.
            val resolvedAccountHash = resolveAccountIdentityHash(token)

            val guardedOutcome = sessionRepository.withCurrentAccount(snapshot.accountGeneration) {
                val liveToken = withContext(ioDispatcher) { currentToken() }
                    ?: return@withCurrentAccount BackupRestoreResult.NotSignedIn
                val currentAccountHash = if (liveToken == token) resolvedAccountHash else null
                val localOwnerHash = localOwner(liveToken)

                val pinnedOwnerMatches = ownerMatches(backup.pinnedOwnerHash, currentAccountHash)
                val watchedOwnerMatches = ownerMatches(backup.watchedOwnerHash, currentAccountHash)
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

                // Every write records how to put the old value back: a restore is all or nothing.
                val undo = mutableListOf<suspend () -> Unit>()
                try {
                    withContext(ioDispatcher) {
                        val prefs = backup.preferences
                        val oldAccent = accentSetting.accent.first()
                        val oldSort = maskSortSetting.sort.first()
                        val oldStartToEnd = swipeActionSetting.swipeStartToEnd.first()
                        val oldEndToStart = swipeActionSetting.swipeEndToStart.first()
                        val oldInterval = watchSettings.currentCheckInterval()
                        val oldPinned = pinnedMasksStore.readPinnedIds(localOwnerHash)
                        val oldWatched = watchedMasksStore.readWatchedMasks(localOwnerHash)

                        undo += { accentSetting.setAccent(oldAccent) }
                        accentSetting.setAccent(prefs.accent)
                        undo += { maskSortSetting.setSort(oldSort) }
                        maskSortSetting.setSort(prefs.sort)
                        undo += { swipeActionSetting.setSwipeStartToEnd(oldStartToEnd) }
                        swipeActionSetting.setSwipeStartToEnd(prefs.swipeStartToEnd)
                        undo += { swipeActionSetting.setSwipeEndToStart(oldEndToStart) }
                        swipeActionSetting.setSwipeEndToStart(prefs.swipeEndToStart)
                        undo += { watchSettings.setCheckInterval(oldInterval) }
                        watchSettings.setCheckInterval(prefs.watchCheckInterval)

                        // widgetShowAddresses is an account-specific privacy choice; never copy it
                        // across accounts (even in PREFERENCES_ONLY) and keep it off when app lock is armed.
                        if (!isDifferentAccountNow && effectiveMode != RestoreMode.PREFERENCES_ONLY) {
                            val appLockArmed = appLockSetting.lockAtLaunch()
                            val effectiveShowAddresses = if (appLockArmed) false else prefs.widgetShowAddresses
                            val oldShowAddresses = widgetSetting.showAddresses.first()
                            undo += { widgetSetting.setShowAddresses(oldShowAddresses) }
                            widgetSetting.setShowAddresses(effectiveShowAddresses)
                        }

                        // Mail that arrived before this restore is old news: a watch new to this
                        // device starts now, and one already here never moves backwards.
                        val restoredAt = nowEpochMs()
                        val restoredWatches = backup.watchedWatermarks.mapValues { (id, watermark) ->
                            oldWatched[id]?.let { maxOf(it, watermark) } ?: maxOf(watermark, restoredAt)
                        }
                        val writesPins = effectiveMode != RestoreMode.PREFERENCES_ONLY && pinnedOwnerMatches
                        val writesWatches = effectiveMode != RestoreMode.PREFERENCES_ONLY && watchedOwnerMatches

                        if (writesPins) {
                            undo += { pinnedMasksStore.replacePinned(localOwnerHash, oldPinned) }
                            if (effectiveMode == RestoreMode.REPLACE) {
                                pinnedMasksStore.replacePinned(localOwnerHash, backup.pinnedIds)
                            } else if (backup.pinnedIds.isNotEmpty()) {
                                pinnedMasksStore.setPinned(localOwnerHash, backup.pinnedIds, pinned = true)
                            }
                        }
                        var resultingWatched = oldWatched
                        if (writesWatches) {
                            undo += { watchedMasksStore.replaceWatched(localOwnerHash, oldWatched) }
                            if (effectiveMode == RestoreMode.REPLACE) {
                                resultingWatched = watchedMasksStore.replaceWatched(localOwnerHash, restoredWatches)
                            } else if (restoredWatches.isNotEmpty()) {
                                resultingWatched = watchedMasksStore.mergeWatched(localOwnerHash, restoredWatches)
                            }
                        }

                        undo += {
                            if (oldWatched.isNotEmpty()) {
                                watchedMaskSyncScheduler.schedule(oldInterval)
                            } else {
                                watchedMaskSyncScheduler.cancel()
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
                } catch (failure: Throwable) {
                    withContext(NonCancellable + ioDispatcher) {
                        undo.asReversed().forEach { step -> runSuspendCatching { step() } }
                    }
                    throw failure
                }
                BackupRestoreResult.Restored
            }
            outcome = guardedOutcome ?: BackupRestoreResult.NotSignedIn
        }

        return if (applied.isSuccess) {
            outcome
        } else {
            localErrorLogger.record(
                subsystem = LocalErrorSubsystem.BACKUP,
                source = "Encrypted backup restore",
                throwable = applied.exceptionOrNull(),
                messageOverride = "Failed to apply restored settings",
            )
            BackupRestoreResult.Failed
        }
    }

    /** The key the pin and watch repositories store under: the bound account, else the token. */
    private fun localOwner(token: String): String =
        sessionRepository.accountOwnerFor(token) ?: token.sha256Hex()

    private fun currentToken(): String? = tokenStorage.getToken()?.takeIf { it.isNotBlank() }

    /** The stored owner of [token] works offline; the network is only the fallback. */
    private suspend fun resolveAccountIdentityHash(token: String): String? =
        sessionRepository.accountOwnerFor(token)
            ?.takeIf { it.startsWith(ACCOUNT_OWNER_PREFIX) }
            ?.removePrefix(ACCOUNT_OWNER_PREFIX)
            ?: resolveAccountId(token)?.takeIf { it.isNotBlank() }?.sha256Hex()

    private fun ownerMatches(backupOwner: String?, currentOwner: String?): Boolean =
        !currentOwner.isNullOrBlank() &&
            !backupOwner.isNullOrBlank() &&
            backupOwner == currentOwner
}
