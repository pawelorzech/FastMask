package com.fastmask.backup

import com.fastmask.domain.model.AutoBackupRetention
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

class AutoBackupFileNameAndRetentionTest {

    private val utc = ZoneOffset.UTC

    @Test
    fun formatMatchAndParseRoundTrip() {
        val instant = ZonedDateTime.of(2026, 7, 15, 14, 35, 0, 0, utc).toInstant()
        val name = AutoBackupFileName.format(instant.toEpochMilli(), utc)

        assertEquals("fastmask-auto-2026-07-15-1435.fastmask-backup", name)
        assertTrue(AutoBackupFileName.isAutoBackupFile(name))
        assertEquals(instant.toEpochMilli(), AutoBackupFileName.parseTimestampEpochMs(name, utc))
    }

    @Test
    fun manualAndArbitraryFileNamesDoNotMatchAutoPattern() {
        assertFalse(AutoBackupFileName.isAutoBackupFile("fastmask-2026-07-15.fastmask-backup"))
        assertFalse(AutoBackupFileName.isAutoBackupFile("notes.txt"))
        assertFalse(AutoBackupFileName.isAutoBackupFile("fastmask-auto-invalid.fastmask-backup"))
        assertNull(AutoBackupFileName.parseTimestampEpochMs("fastmask-2026-07-15.fastmask-backup", utc))
    }

    @Test
    fun retentionPrunesOnlyExpiredAutoArchivesAndPreservesManualAndNewestAuto() {
        val now = ZonedDateTime.of(2026, 7, 30, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
        val dayMs = TimeUnit.DAYS.toMillis(1)

        val entries = listOf(
            // Manual export older than 30 days: must NEVER be deleted.
            BackupFolderEntry("manual-old", "fastmask-2026-01-01.fastmask-backup", now - 200 * dayMs),
            // Unrelated file: must NEVER be deleted.
            BackupFolderEntry("other", "readme.txt", now - 200 * dayMs),
            // Two expired automatic backups (> 30 days old).
            BackupFolderEntry(
                "auto-45d",
                AutoBackupFileName.format(now - 45 * dayMs, utc),
                now - 45 * dayMs,
            ),
            BackupFolderEntry(
                "auto-35d",
                AutoBackupFileName.format(now - 35 * dayMs, utc),
                now - 35 * dayMs,
            ),
            // Two fresh automatic backups (<= 30 days old).
            BackupFolderEntry(
                "auto-10d",
                AutoBackupFileName.format(now - 10 * dayMs, utc),
                now - 10 * dayMs,
            ),
            BackupFolderEntry(
                "auto-1d",
                AutoBackupFileName.format(now - 1 * dayMs, utc),
                now - 1 * dayMs,
            ),
        )

        val toDelete = AutoBackupRetentionPolicy.selectFilesToDelete(
            entries = entries,
            retentionDays = AutoBackupRetention.THIRTY_DAYS.days,
            nowEpochMs = now,
            zoneId = utc,
        )

        assertEquals(setOf("auto-45d", "auto-35d"), toDelete.map { it.documentId }.toSet())
    }

    @Test
    fun retentionAlwaysPreservesNewestValidAutoArchiveEvenWhenAllAreExpired() {
        val now = ZonedDateTime.of(2026, 7, 30, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
        val dayMs = TimeUnit.DAYS.toMillis(1)

        val entries = listOf(
            BackupFolderEntry(
                "auto-90d",
                AutoBackupFileName.format(now - 90 * dayMs, utc),
                now - 90 * dayMs,
            ),
            BackupFolderEntry(
                "auto-60d",
                AutoBackupFileName.format(now - 60 * dayMs, utc),
                now - 60 * dayMs,
            ),
            BackupFolderEntry(
                "auto-20d",
                AutoBackupFileName.format(now - 20 * dayMs, utc),
                now - 20 * dayMs,
            ),
        )

        val toDelete = AutoBackupRetentionPolicy.selectFilesToDelete(
            entries = entries,
            retentionDays = AutoBackupRetention.FOURTEEN_DAYS.days,
            nowEpochMs = now,
            zoneId = utc,
        )

        // auto-20d is the newest valid auto archive and must be kept even though 20 > 14.
        assertEquals(setOf("auto-90d", "auto-60d"), toDelete.map { it.documentId }.toSet())
    }
}
