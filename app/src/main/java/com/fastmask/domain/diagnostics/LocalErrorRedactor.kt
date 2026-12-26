package com.fastmask.domain.diagnostics

/**
 * Mandatory redaction filter applied before any diagnostic entry is persisted to disk
 * or formatted for clipboard/support sharing.
 *
 * Strips Bearer tokens, authorization headers, Fastmail API tokens, generic secrets,
 * email addresses, account IDs, mask domains, URLs, and user notes/descriptions.
 */
object LocalErrorRedactor {

    const val REDACTED_TOKEN = "[redacted-token]"
    const val REDACTED_EMAIL = "[redacted-email]"
    const val REDACTED_ACCOUNT = "[redacted-account]"
    const val REDACTED_DOMAIN = "[redacted-domain]"
    const val REDACTED_GENERIC = "[redacted]"

    private const val MAX_MESSAGE_LENGTH = 240

    private val ALLOWED_HOSTS = setOf(
        "api.fastmail.com",
    )

    private val CODE_PACKAGE_PREFIXES = listOf(
        "java.",
        "javax.",
        "kotlin.",
        "kotlinx.",
        "android.",
        "androidx.",
        "com.fastmask.",
        "okhttp3.",
        "retrofit2.",
    )

    private val AUTHORIZATION_HEADER_REGEX = Regex(
        """(?i)\b(authorization\s*[:=]\s*)(?:bearer\s+)?[^\s,;]+""",
    )

    private val BEARER_TOKEN_REGEX = Regex(
        """(?i)\bbearer\s+[A-Za-z0-9._~+/=-]+""",
    )

    private val FASTMAIL_TOKEN_REGEX = Regex(
        """(?i)\bfmu\d+-[A-Za-z0-9._-]+\b""",
    )

    private val SECRET_KV_REGEX = Regex(
        """(?i)(["']?\b(?:token|api[_-]?key|secret|passphrase|password|cookie)\b["']?\s*[:=]\s*)(?:"[^"]*"|'[^']*'|[^\s,;}]+)""",
    )

    private val EMAIL_REGEX = Regex(
        """[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""",
    )

    private val ACCOUNT_KV_REGEX = Regex(
        """(?i)(["']?\b(?:account[_-]?id|owner)\b["']?\s*[:=]\s*)(?:"[^"]*"|'[^']*'|[^\s,;}]+)""",
    )

    private val ACCOUNT_OWNER_REGEX = Regex(
        """(?i)\bacct:[A-Za-z0-9_-]+\b""",
    )

    private val FASTMAIL_ACCOUNT_ID_REGEX = Regex(
        """\bu[0-9a-fA-F]{6,}\b""",
    )

    private val USER_FIELD_KV_REGEX = Regex(
        """(?i)(["']?\b(?:forDomain|description|note|notes)\b["']?\s*[:=]\s*)(?:"[^"]*"|'[^']*'|[^\s,;}]+)""",
    )

    private val URL_REGEX = Regex(
        """(?i)\bhttps?://([A-Za-z0-9.-]+)(?::\d+)?(?:/[^\s"'<>)}\]]*)?""",
    )

    private val DOMAIN_REGEX = Regex(
        """(?i)\b(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+(?:com|org|net|io|co|uk|de|fr|pl|app|dev|me|xyz|shop|store|bank|gov|edu|info|biz|ai|gg|tv|ca|au|jp|nl|es|it|ch|se|no|eu|us|ru|in|br|kr|cn|mx|id|vn|tr|ua|th|example|test|local|mail|cloud|online|site|tech|email|page|pro|one|live|world|news|blog|work)\b""",
    )

    private val WHITESPACE_REGEX = Regex("""[\r\n\t]+|\s{2,}""")

    fun redact(raw: String?): String {
        if (raw.isNullOrBlank()) return ""

        var text = raw.replace(WHITESPACE_REGEX, " ").trim()
        text = AUTHORIZATION_HEADER_REGEX.replace(text) { match ->
            "${match.groupValues[1]}$REDACTED_TOKEN"
        }
        text = BEARER_TOKEN_REGEX.replace(text, "Bearer $REDACTED_TOKEN")
        text = FASTMAIL_TOKEN_REGEX.replace(text, REDACTED_TOKEN)
        text = SECRET_KV_REGEX.replace(text) { match ->
            "${match.groupValues[1]}$REDACTED_TOKEN"
        }
        text = EMAIL_REGEX.replace(text, REDACTED_EMAIL)
        text = ACCOUNT_KV_REGEX.replace(text) { match ->
            "${match.groupValues[1]}$REDACTED_ACCOUNT"
        }
        text = ACCOUNT_OWNER_REGEX.replace(text, REDACTED_ACCOUNT)
        text = FASTMAIL_ACCOUNT_ID_REGEX.replace(text, REDACTED_ACCOUNT)
        text = USER_FIELD_KV_REGEX.replace(text) { match ->
            "${match.groupValues[1]}$REDACTED_GENERIC"
        }
        text = URL_REGEX.replace(text) { match ->
            val host = match.groupValues[1].lowercase()
            if (host in ALLOWED_HOSTS) host else REDACTED_DOMAIN
        }
        text = DOMAIN_REGEX.replace(text) { match ->
            val candidate = match.value
            val lower = candidate.lowercase()
            when {
                lower in ALLOWED_HOSTS -> candidate
                CODE_PACKAGE_PREFIXES.any { lower.startsWith(it) } -> candidate
                else -> REDACTED_DOMAIN
            }
        }

        val cleaned = text.filter { ch -> ch >= ' ' }.trim()
        return if (cleaned.length <= MAX_MESSAGE_LENGTH) {
            cleaned
        } else {
            cleaned.take(MAX_MESSAGE_LENGTH - 1).trimEnd() + "…"
        }
    }
}
