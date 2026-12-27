package com.fastmask.domain.model

enum class AutoBackupFrequency(val intervalDays: Int) {
    DAILY(1),
    EVERY_TWO_DAYS(2),
    WEEKLY(7),
    ;

    companion object {
        val DEFAULT: AutoBackupFrequency = EVERY_TWO_DAYS

        fun fromName(name: String?): AutoBackupFrequency =
            entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

enum class AutoBackupRetention(val days: Int) {
    FOURTEEN_DAYS(14),
    THIRTY_DAYS(30),
    SIXTY_DAYS(60),
    ;

    companion object {
        val DEFAULT: AutoBackupRetention = THIRTY_DAYS

        fun fromName(name: String?): AutoBackupRetention =
            entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

enum class AutoBackupFailureReason {
    FOLDER_PERMISSION_LOST,
    STORAGE_FULL,
    ENCRYPTION_FAILED,
    PASSPHRASE_MISSING,
    WRITE_FAILED,
    ;

    companion object {
        fun fromName(name: String?): AutoBackupFailureReason? =
            entries.firstOrNull { it.name == name }
    }
}

data class AutoBackupConfig(
    val enabled: Boolean = false,
    val folderUri: String? = null,
    val folderDisplayName: String? = null,
    val frequency: AutoBackupFrequency = AutoBackupFrequency.DEFAULT,
    val retention: AutoBackupRetention = AutoBackupRetention.DEFAULT,
    val hasPassphrase: Boolean = false,
    val lastBackupEpochMs: Long? = null,
    val lastBackupPinnedCount: Int? = null,
    val lastBackupWatchedCount: Int? = null,
    val lastFailureReason: AutoBackupFailureReason? = null,
    val lastFailureEpochMs: Long? = null,
) {
    val isConfigured: Boolean
        get() = !folderUri.isNullOrBlank() && hasPassphrase
}

sealed interface AutoBackupRunOutcome {
    data class Success(
        val createdAtEpochMs: Long,
        val pinnedCount: Int,
        val watchedCount: Int,
    ) : AutoBackupRunOutcome

    data object SkippedNotSignedIn : AutoBackupRunOutcome

    data object SkippedDisabled : AutoBackupRunOutcome

    data class Failure(
        val reason: AutoBackupFailureReason,
        val retryable: Boolean,
    ) : AutoBackupRunOutcome
}
