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
    data object Failed : BackupRestoreResult
}
