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

        val uri = parseValidatedOriginUri(value) ?: return null
        val scheme = uri.scheme.lowercase(Locale.ROOT)
        val host = uri.host.lowercase(Locale.ROOT)

        return runCatching {
            URI(scheme, null, host, uri.port, null, null, null).toASCIIString()
        }.getOrNull()
    }

    /**
     * Extracts the canonical lowercase host from [raw] with any leading `www.` stripped,
     * applying the exact same scheme, authority, userinfo, and Punycode validation as
     * [normalizeForDomain] in a single [URI] parse pass.
     */
    fun canonicalHost(raw: String?): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val uri = parseValidatedOriginUri(value) ?: return null
        return uri.host
            ?.lowercase(Locale.ROOT)
            ?.removePrefix("www.")
            ?.takeIf { it.isNotEmpty() }
    }

    private val AUTHORITY = Regex("^([A-Za-z][A-Za-z0-9+.-]*://)([^/?#@]*)")

    private fun parseValidatedOriginUri(trimmed: String): URI? {
        val withScheme = if (hasSchemePrefix(trimmed)) trimmed else "https://$trimmed"
        val candidate = withAsciiHost(stripPathQueryAndFragment(withScheme))
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        if (uri.userInfo != null) return null
        if (uri.host == null) return null
        return uri
    }

    private fun hasSchemePrefix(value: String): Boolean {
        val separator = value.indexOf("://")
        if (separator <= 0) return false
        val first = value[0]
        if (first !in 'A'..'Z' && first !in 'a'..'z') return false
        for (i in 1 until separator) {
            val c = value[i]
            val valid = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '+' || c == '.' || c == '-'
            if (!valid) return false
        }
        return true
    }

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
