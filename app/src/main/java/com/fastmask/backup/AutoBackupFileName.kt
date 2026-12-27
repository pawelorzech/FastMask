package com.fastmask.backup

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal object AutoBackupFileName {
    const val PREFIX: String = "fastmask-auto-"
    const val EXTENSION: String = ".fastmask-backup"

    private val timestampFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm", Locale.US)

    private val pattern: Regex =
        Regex("""^fastmask-auto-(\d{4}-\d{2}-\d{2}-\d{4})\.fastmask-backup$""")

    fun format(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String {
        val local = Instant.ofEpochMilli(epochMs).atZone(zoneId).toLocalDateTime()
        return "$PREFIX${local.format(timestampFormatter)}$EXTENSION"
    }

    fun isAutoBackupFile(displayName: String): Boolean = pattern.matches(displayName)

    fun parseTimestampEpochMs(
        displayName: String,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        val match = pattern.matchEntire(displayName) ?: return null
        val timestampText = match.groupValues[1]
        return runCatching {
            LocalDateTime.parse(timestampText, timestampFormatter)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
        }.getOrNull()
    }
}
