package com.fastmask.domain.model

import com.fastmask.domain.error.InvalidRequestException
import java.net.IDN
import java.net.URI
import java.util.Locale

object MaskedEmailMetadata {

    /**
     * Fastmail defines `forDomain` as an HTTP(S) origin, not a bare host or a page URL.
     */
    fun normalizeForDomain(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty()) return ""

        val origin = parseOrigin(value) ?: return null
        return runCatching {
            URI(origin.scheme, null, origin.host, origin.port, null, null, null).toASCIIString()
        }.getOrNull()
    }

    /**
     * Extracts a canonical lowercase host with any leading `www.` stripped in a single
     * `java.net.URI` parse, preserving [normalizeForDomain] validation rules.
     */
    fun canonicalHost(raw: String?): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val host = parseOrigin(value)?.host ?: return null
        return host.removePrefix("www.").takeIf { it.isNotEmpty() }
    }

    private data class ParsedOrigin(
        val scheme: String,
        val host: String,
        val port: Int,
    )

    private fun parseOrigin(trimmed: String): ParsedOrigin? {
        val withScheme = if (SCHEME.matchesAt(trimmed, 0)) trimmed else "https://$trimmed"
        val candidate = withAsciiHost(stripPathQueryAndFragment(withScheme))
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        if (uri.userInfo != null) return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        return ParsedOrigin(scheme = scheme, host = host, port = uri.port)
    }

    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")
    private val AUTHORITY = Regex("^([A-Za-z][A-Za-z0-9+.-]*://)([^/?#@]*)")

    /**
     * `normalizeForDomain` only keeps scheme and authority. Stripping the path, query, and fragment
     * before `URI(...)` prevents valid HTTP(S) URLs with unescaped query or path characters such as
     * `|`, `{`, `}`, or `^` from failing URI parsing.
     */
    private fun stripPathQueryAndFragment(url: String): String {
        val separator = url.indexOf("://")
        if (separator < 0) return url
        val authorityStart = separator + 3
        val delimiterIndex = url.indexOfAny(charArrayOf('/', '?', '#'), startIndex = authorityStart)
        return if (delimiterIndex >= 0) url.substring(0, delimiterIndex) else url
    }

    /**
     * java.net.URI does not take a non-ASCII host (it parses it as a registry authority and reports no host), so
     * "żółć.example" was refused as an invalid web origin. The host goes to Punycode first; a host that cannot be
     * converted stays as typed and is refused by the parse that follows.
     */
    private fun withAsciiHost(candidate: String): String {
        if (candidate.all { it.code < 128 }) return candidate
        val match = AUTHORITY.find(candidate) ?: return candidate
        val authority = match.groupValues[2]
        if (authority.all { it.code < 128 }) return candidate
        val colon = authority.lastIndexOf(":").takeIf { it >= 0 && !authority.endsWith("]") } ?: authority.length
        val ascii = runCatching { IDN.toASCII(authority.substring(0, colon)) }.getOrNull() ?: return candidate
        return match.groupValues[1] + ascii + authority.substring(colon) + candidate.substring(match.value.length)
    }
}

fun CreateMaskedEmailParams.normalized(): Result<CreateMaskedEmailParams> {
    val origin = normalizedOrigin(forDomain).getOrElse { return Result.failure(it) }
    return Result.success(
        CreateMaskedEmailParams(
            state = state,
            forDomain = origin?.takeIf { it.isNotBlank() },
            description = description?.takeIf { it.isNotBlank() },
            emailPrefix = emailPrefix?.takeIf { it.isNotBlank() },
            url = url?.takeIf { it.isNotBlank() },
        )
    )
}

// Unlike create, empty strings keep their meaning here: they clear the field.
fun UpdateMaskedEmailParams.normalized(): Result<UpdateMaskedEmailParams> {
    val origin = normalizedOrigin(forDomain).getOrElse { return Result.failure(it) }
    return Result.success(copy(forDomain = origin))
}

private fun normalizedOrigin(forDomain: String?): Result<String?> {
    if (forDomain == null) return Result.success(null)
    val origin = MaskedEmailMetadata.normalizeForDomain(forDomain)
        ?: return Result.failure(InvalidRequestException("Invalid web origin"))
    return Result.success(origin)
}
