package com.fastmask.domain.diagnostics

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Formats [LocalErrorEntry] records into a redacted plain-text diagnostic block
 * suitable for copying to the clipboard or prefilling into a `mailto:` support email.
 */
object LocalErrorFormatter {

    private val utcFormatter: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT

    fun formatForSupport(
        entries: List<LocalErrorEntry>,
        appVersion: String,
    ): String {
        if (entries.isEmpty()) return ""
        return buildString {
            appendLine("FastMask diagnostic log (v${appVersion.trim()})")
            appendLine("Redacted on device — no tokens, addresses, or mask notes included.")
            appendLine()
            entries.forEachIndexed { index, entry ->
                val timestamp = utcFormatter.format(
                    Instant.ofEpochMilli(entry.timestampEpochMs).atOffset(ZoneOffset.UTC),
                )
                val safeCategory = LocalErrorRedactor.redact(entry.category).ifEmpty { "Operation failed" }
                val safeExceptionClass = LocalErrorRedactor.redact(entry.exceptionClass).ifEmpty { "DiagnosticError" }
                val statusPart = entry.httpStatus?.let { " (HTTP $it)" }.orEmpty()
                val codePart = entry.httpStatus?.let { "$safeExceptionClass ($it)" }
                    ?: safeExceptionClass
                appendLine("[$timestamp] ${entry.subsystem.name} · $safeCategory$statusPart")
                appendLine("Source: ${LocalErrorRedactor.redact(entry.source)}")
                appendLine("Code: $codePart")
                val detail = LocalErrorRedactor.redact(entry.message)
                if (detail.isNotEmpty()) {
                    appendLine("Detail: $detail")
                }
                if (index < entries.lastIndex) {
                    appendLine()
                }
            }
        }.trimEnd()
    }
}
