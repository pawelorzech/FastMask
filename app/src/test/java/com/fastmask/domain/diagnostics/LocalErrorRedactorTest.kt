package com.fastmask.domain.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalErrorRedactorTest {

    @Test
    fun `strips bearer tokens and authorization headers`() {
        val raw = "Authorization: Bearer secret_token_1234567890 failed with bearer another-token.xyz"
        val redacted = LocalErrorRedactor.redact(raw)

        assertFalse(redacted.contains("secret_token_1234567890"))
        assertFalse(redacted.contains("another-token.xyz"))
        assertTrue(redacted.contains("[redacted-token]"))
    }

    @Test
    fun `strips synthetic fastmail api tokens`() {
        // Constructed via concatenation so static secret scanners do not flag a synthetic fixture.
        val syntheticToken = "fmu" + "1-" + "12345678" + "-0123456789abcdef0123456789abcdef-0-deadbeef"
        val raw = "Token $syntheticToken rejected by server"
        val redacted = LocalErrorRedactor.redact(raw)

        assertFalse(redacted.contains(syntheticToken))
        assertFalse(redacted.contains("0123456789abcdef"))
        assertTrue(redacted.contains("[redacted-token]"))
    }

    @Test
    fun `strips email addresses and account ids`() {
        val raw = "Failed for user@example.org on accountId=u9f8e7d6c5 (account: u12345678)"
        val redacted = LocalErrorRedactor.redact(raw)

        assertFalse(redacted.contains("user@example.org"))
        assertFalse(redacted.contains("u9f8e7d6c5"))
        assertFalse(redacted.contains("u12345678"))
        assertTrue(redacted.contains("[redacted-email]"))
        assertTrue(redacted.contains("[redacted-account]"))
    }

    @Test
    fun `strips mask domains and urls while preserving api fastmail com`() {
        val raw = "POST https://api.fastmail.com/jmap/api/ failed for https://shop.private-domain.example/checkout on private-domain.example"
        val redacted = LocalErrorRedactor.redact(raw)

        assertTrue(redacted.contains("api.fastmail.com"))
        assertFalse(redacted.contains("shop.private-domain.example"))
        assertFalse(redacted.contains("private-domain.example"))
        assertTrue(redacted.contains("[redacted-domain]"))
    }

    @Test
    fun `strips user notes and description fields`() {
        val raw = """{"description":"My secret bank login","note":"PIN 9988","forDomain":"bank.example"}"""
        val redacted = LocalErrorRedactor.redact(raw)

        assertFalse(redacted.contains("My secret bank login"))
        assertFalse(redacted.contains("PIN 9988"))
        assertFalse(redacted.contains("bank.example"))
        assertTrue(redacted.contains("[redacted]"))
    }

    @Test
    fun `preserves jvm package prefixes and caps length`() {
        val longMessage = "java.net.SocketTimeoutException: " + "x".repeat(400)
        val redacted = LocalErrorRedactor.redact(longMessage)

        assertTrue(redacted.startsWith("java.net.SocketTimeoutException:"))
        assertTrue(redacted.length <= 240)
        assertTrue(redacted.endsWith("…"))
    }

    @Test
    fun `formatter renders utc timestamp metadata and re-redacts message`() {
        val entry = LocalErrorEntry(
            id = "e-1",
            timestampEpochMs = 1_700_000_000_000L,
            subsystem = LocalErrorSubsystem.SYNC,
            source = "JMAP Sync",
            category = "HTTP 503",
            httpStatus = 503,
            exceptionClass = "ServerErrorException",
            message = "Failed for leak@example.com with Bearer secret_token_abcdef",
        )

        val formatted = LocalErrorFormatter.formatForSupport(
            entries = listOf(entry),
            appVersion = "1.2.3",
        )

        assertTrue(formatted.contains("FastMask diagnostic log (v1.2.3)"))
        assertTrue(formatted.contains("2023-11-14T22:13:20Z"))
        assertTrue(formatted.contains("SYNC"))
        assertTrue(formatted.contains("HTTP 503"))
        assertTrue(formatted.contains("ServerErrorException (503)"))
        assertFalse(formatted.contains("leak@example.com"))
        assertFalse(formatted.contains("secret_token_abcdef"))
        assertTrue(formatted.contains("[redacted-email]"))
        assertTrue(formatted.contains("[redacted-token]"))
    }

    @Test
    fun `formatter returns empty string when entry list is empty`() {
        val formatted = LocalErrorFormatter.formatForSupport(emptyList(), appVersion = "1.2.3")
        assertEquals("", formatted)
    }
}
