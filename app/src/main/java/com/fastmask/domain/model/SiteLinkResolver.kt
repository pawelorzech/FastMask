package com.fastmask.domain.model

import java.net.IDN
import java.net.URI
import java.util.Locale

/**
 * Resolves and validates external web destinations (`http` / `https` only) for masked emails.
 *
 * Rejects empty values, non-web URI schemes (`javascript:`, `file:`, `content:`, `intent:`,
 * `mailto:`, etc.), malformed hosts, and URLs carrying embedded `userInfo` credentials.
 */
object SiteLinkResolver {

    private val HTTP_OR_HTTPS_SCHEME = Regex("^https?://", RegexOption.IGNORE_CASE)
    private val ANY_URI_SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val BARE_HOST_WITH_PORT = Regex("^([^:/?#]+\\.[^:/?#]+|localhost):\\d+([/?#].*)?$", RegexOption.IGNORE_CASE)
    private val AUTHORITY = Regex("^([A-Za-z][A-Za-z0-9+.-]*://)([^/?#@]*)")

    /**
     * Validates an explicit `http` or `https` URL (origin or full URL with path/query/fragment).
     * Returns a normalized ASCII-host URL string, or `null` if invalid or unsafe.
     */
    fun resolveWebUrl(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        if (!HTTP_OR_HTTPS_SCHEME.containsMatchIn(value)) return null

        val candidate = withAsciiHost(value)
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        if (uri.userInfo != null) return null
        if (uri.rawAuthority?.contains('@') == true) return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        if (uri.port != -1 && uri.port !in 1..65535) return null
        // Guard against single-label schemes or malformed authority parsing.
        if (host.any { it.isWhitespace() }) return null

        return scheme + candidate.substring(scheme.length)
    }

    /**
     * Normalizes a domain or origin string via [MaskedEmailMetadata.normalizeForDomain],
     * rejecting blank values and non-web URI schemes.
     */
    fun resolveDomainUrl(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        if (ANY_URI_SCHEME.containsMatchIn(value) &&
            !HTTP_OR_HTTPS_SCHEME.containsMatchIn(value) &&
            !BARE_HOST_WITH_PORT.matches(value)
        ) {
            return null
        }
        val normalized = MaskedEmailMetadata.normalizeForDomain(value) ?: return null
        return normalized.takeIf { it.isNotEmpty() }
    }

    /**
     * Resolves the primary web destination for a mask by preferring a valid [url]
     * and falling back to [resolveDomainUrl] on [forDomain].
     */
    fun resolvePrimaryUrl(url: String?, forDomain: String?): String? =
        resolveWebUrl(url) ?: resolveDomainUrl(forDomain)

    fun resolvePrimaryUrl(email: MaskedEmail?): String? =
        email?.let { resolvePrimaryUrl(url = it.url, forDomain = it.forDomain) }

    /**
     * Returns a concise display host (without leading `www.`) for a validated `http`/`https` URL.
     */
    fun displayHost(url: String): String? {
        val valid = resolveWebUrl(url) ?: return null
        val host = runCatching { URI(valid).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val normalizedHost = host.lowercase(Locale.ROOT)
        return normalizedHost.removePrefix("www.").ifBlank { normalizedHost }
    }

    private fun withAsciiHost(candidate: String): String {
        val match = AUTHORITY.find(candidate) ?: return candidate
        val authority = match.groupValues[2]
        if (authority.all { it.code < 128 }) return candidate
        val colon = authority.lastIndexOf(":").takeIf { it >= 0 && !authority.endsWith("]") } ?: authority.length
        val ascii = runCatching { IDN.toASCII(authority.substring(0, colon)) }.getOrNull() ?: return candidate
        return match.groupValues[1] + ascii + authority.substring(colon) + candidate.substring(match.value.length)
    }
}
