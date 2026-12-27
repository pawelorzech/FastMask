package com.fastmask.backup

import java.time.ZoneId

internal data class BackupFolderEntry(
    val documentId: String,
    val displayName: String,
    val lastModifiedEpochMs: Long,
)

/**
 * Selects expired `fastmask-auto-*.fastmask-backup` archives for deletion.
 *
 * Rules:
 * - Never selects manual backups or non-matching files.
 * - Always preserves at least the newest valid automatic archive (and [newestWrittenName] if present).
 * - Deletes only automatic archives whose effective timestamp is strictly older than
 *   `nowEpochMs - retentionDays * 86_400_000L`.
 */
internal object AutoBackupRetentionPolicy {
    private const val DAY_MS: Long = 24L * 60L * 60L * 1_000L

    fun selectFilesToDelete(
        entries: List<BackupFolderEntry>,
        retentionDays: Int,
        nowEpochMs: Long,
        newestWrittenName: String? = null,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): List<BackupFolderEntry> {
        if (retentionDays <= 0 || entries.isEmpty()) return emptyList()

        val autoEntries = entries.mapNotNull { entry ->
            if (!AutoBackupFileName.isAutoBackupFile(entry.displayName)) return@mapNotNull null
            val parsedEpochMs = AutoBackupFileName.parseTimestampEpochMs(entry.displayName, zoneId)
                ?: return@mapNotNull null
            val effectiveEpochMs = maxOf(parsedEpochMs, entry.lastModifiedEpochMs)
            entry to effectiveEpochMs
        }.sortedWith(
            compareByDescending<Pair<BackupFolderEntry, Long>> { it.second }
                .thenByDescending { it.first.displayName },
        )

        if (autoEntries.size <= 1) return emptyList()

        val cutoffEpochMs = nowEpochMs - retentionDays.toLong() * DAY_MS
        val newestProtectedId = autoEntries.first().first.documentId

        return autoEntries
            .filter { (entry, effectiveEpochMs) ->
                entry.documentId != newestProtectedId &&
                    (newestWrittenName == null || entry.displayName != newestWrittenName) &&
                    effectiveEpochMs < cutoffEpochMs
            }
            .map { it.first }
    }
}
