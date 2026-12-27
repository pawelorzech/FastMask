package com.fastmask.domain.model

/** Minimum passphrase length required to encrypt a settings backup. */
const val MIN_BACKUP_PASSPHRASE_LENGTH = 8

enum class RestoreMode {
    /** Union backup pinned and watched masks with local ones while applying preferences. */
    MERGE,

    /** Overwrite local pinned masks, watched masks, and preferences with the backup. */
    REPLACE,

    /** Apply only portable general preferences; leave account-scoped pins and watches untouched. */
    PREFERENCES_ONLY,
}

data class BackupSummary(
    val createdAtEpochMs: Long,
    val pinnedCount: Int,
    val watchedCount: Int,
    val preferencesCount: Int,
    val isDifferentAccount: Boolean,
)

data class PortableSettingsSnapshot(
    val accent: Accent,
    val sort: MaskSort,
    val swipeStartToEnd: SwipeAction,
    val swipeEndToStart: SwipeAction,
    val widgetShowAddresses: Boolean,
    val watchCheckInterval: WatchInterval,
    val language: Language?,
)

/**
 * Encrypted `.fastmask-backup` archive along with its non-sensitive summary counts.
 *
 * Not a data class: avoids printing archive bytes in `toString()`.
 */
class EncryptedBackupArtifact(
    val bytes: ByteArray,
    val createdAtEpochMs: Long,
    val pinnedCount: Int,
    val watchedCount: Int,
) {
    override fun toString(): String =
        "EncryptedBackupArtifact(createdAtEpochMs=$createdAtEpochMs, pinnedCount=$pinnedCount, watchedCount=$watchedCount)"
}

/**
 * Validated, decrypted backup ready to be previewed and applied.
 *
 * Not a data class: avoids exposing mask IDs or hashes through a generated `toString()`.
 */
class DecryptedBackup(
    val summary: BackupSummary,
    val preferences: PortableSettingsSnapshot,
    val pinnedOwnerHash: String?,
    val pinnedIds: Set<String>,
    val watchedOwnerHash: String?,
    val watchedWatermarks: Map<String, Long>,
    val previewAccountGeneration: Long = 0L,
) {
    override fun toString(): String = "DecryptedBackup(summary=$summary)"
}

sealed interface BackupDecryptResult {
    data class Success(val backup: DecryptedBackup) : BackupDecryptResult
    data object WrongPassphrase : BackupDecryptResult
    data object InvalidFormat : BackupDecryptResult
}

sealed interface BackupRestoreResult {
    data object Restored : BackupRestoreResult
    data object NotSignedIn : BackupRestoreResult

    /**
     * The active account or session generation changed since [DecryptedBackup] was previewed.
     * No local state was mutated; callers must present [updatedBackup] for fresh user consent.
     */
    data class AccountChanged(val updatedBackup: DecryptedBackup) : BackupRestoreResult

    data object Failed : BackupRestoreResult
}
