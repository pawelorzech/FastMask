package com.fastmask.domain.share

import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.MaskedEmailMetadata
import java.net.URI
import java.util.Locale

/**
 * Resolves shared text and domain inputs against locally cached masks.
 *
 * Pure Kotlin with strictly linear $O(n)$ text scanning so large shared payloads
 * cannot stall the main thread.
 */
object ShareMaskResolver {

    private val trailingPunctuation: Set<Char> = setOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '"', '\'', '>')
    private val leadingPunctuation: Set<Char> = setOf('<', '(', '[', '{', '"', '\'', ':')

    /**
     * Extracts candidate email addresses from [text] in a single linear pass,
     * preserving order of appearance. URLs with `://` (e.g. `https://user@host`)
     * are ignored so URL userinfo is never mistaken for an email address.
     */
    fun extractEmails(text: CharSequence?): List<String> {
        val input = text?.takeIf { it.isNotBlank() } ?: return emptyList()
        val results = mutableListOf<String>()
        val length = input.length
        var index = 0

        while (index < length) {
            while (index < length && isTokenDelimiter(input[index])) {
                index++
            }
            if (index >= length) break

            val start = index
            while (index < length && !isTokenDelimiter(input[index])) {
                index++
            }
            val candidate = parseEmailToken(input.subSequence(start, index).toString())
            if (candidate != null) {
                results.add(candidate)
            }
        }

        return results
    }

    /**
     * Matches the first email address found in [text] case-insensitively against [cachedMasks].
     */
    fun findMaskByEmail(text: CharSequence?, cachedMasks: List<MaskedEmail>): MaskedEmail? {
        if (cachedMasks.isEmpty()) return null
        val emails = extractEmails(text)
        if (emails.isEmpty()) return null

        val byEmail = HashMap<String, MaskedEmail>(cachedMasks.size)
        for (mask in cachedMasks) {
            val key = mask.email.lowercase(Locale.ROOT)
            val existing = byEmail[key]
            if (existing == null || statePriority(mask.state) < statePriority(existing.state)) {
                byEmail[key] = mask
            }
        }

        return emails.firstNotNullOfOrNull { email -> byEmail[email.lowercase(Locale.ROOT)] }
    }

    /**
     * Normalizes [raw] with [MaskedEmailMetadata.normalizeForDomain] and extracts a
     * canonical lowercase host with any leading `www.` stripped, so `http`, `https`,
     * and `www.` variants compare equal.
     */
    fun canonicalHost(raw: String?): String? {
        val value = raw?.takeIf { it.isNotBlank() } ?: return null
        val normalizedOrigin = MaskedEmailMetadata.normalizeForDomain(value)
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val host = runCatching { URI(normalizedOrigin).host }.getOrNull()
            ?.lowercase(Locale.ROOT)
            ?.removePrefix("www.")
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        return host
    }

    /**
     * Groups [cachedMasks] by [canonicalHost] and sorts each host bucket once by
     * [statePriority] (ENABLED -> PENDING -> DISABLED -> DELETED). Masks with blank
     * or invalid `forDomain` values are skipped.
     */
    fun indexMasksByHost(cachedMasks: List<MaskedEmail>): Map<String, List<MaskedEmail>> {
        if (cachedMasks.isEmpty()) return emptyMap()
        val grouped = HashMap<String, MutableList<MaskedEmail>>()
        for (mask in cachedMasks) {
            val host = canonicalHost(mask.forDomain) ?: continue
            grouped.getOrPut(host) { mutableListOf() }.add(mask)
        }
        for (bucket in grouped.values) {
            if (bucket.size > 1) {
                bucket.sortBy { statePriority(it.state) }
            }
        }
        return grouped
    }

    /**
     * Returns all masks in [indexedMasks] whose normalized host matches [forDomain],
     * preserving the state ordering established by [indexMasksByHost].
     */
    fun findMasksForDomain(
        forDomain: String?,
        indexedMasks: Map<String, List<MaskedEmail>>,
    ): List<MaskedEmail> {
        if (indexedMasks.isEmpty()) return emptyList()
        val targetHost = canonicalHost(forDomain) ?: return emptyList()
        return indexedMasks[targetHost].orEmpty()
    }

    /**
     * Returns all masks in [cachedMasks] whose normalized host matches [forDomain],
     * ordered with enabled masks first (ENABLED -> PENDING -> DISABLED -> DELETED).
     */
    fun findMasksForDomain(forDomain: String?, cachedMasks: List<MaskedEmail>): List<MaskedEmail> {
        if (cachedMasks.isEmpty()) return emptyList()
        val targetHost = canonicalHost(forDomain) ?: return emptyList()

        return cachedMasks
            .filter { mask -> canonicalHost(mask.forDomain) == targetHost }
            .sortedBy { statePriority(it.state) }
    }

    private fun parseEmailToken(rawToken: String): String? {
        if (rawToken.contains("://")) return null

        var token = rawToken
            .trimStart { it in leadingPunctuation }
            .trimEnd { it in trailingPunctuation }
        if (token.isEmpty()) return null

        val colonIndex = token.indexOf(':')
        val atIndex = token.indexOf('@')
        if (atIndex <= 0 || atIndex == token.lastIndex) return null
        // Reject tokens with multiple '@' characters.
        if (token.indexOf('@', startIndex = atIndex + 1) >= 0) return null

        if (colonIndex in 0 until atIndex) {
            val prefix = token.substring(0, colonIndex)
            // Strip mailto: or label prefixes like "from:" / "to:"
            if (!prefix.equals("mailto", ignoreCase = true) && !prefix.all { it.isLetter() }) {
                return null
            }
            token = token.substring(colonIndex + 1)
                .trimStart { it in leadingPunctuation }
        }

        // Strip query string from mailto:user@example.com?subject=foo
        val queryIndex = token.indexOf('?')
        if (queryIndex >= 0) {
            token = token.substring(0, queryIndex)
        }

        token = token.trimEnd { it in trailingPunctuation }
        val finalAt = token.indexOf('@')
        if (finalAt <= 0 || finalAt == token.lastIndex) return null

        val local = token.substring(0, finalAt)
        val domain = token.substring(finalAt + 1)

        if (!isValidLocalPart(local) || !isValidHost(domain)) return null
        return "$local@$domain"
    }

    private fun isTokenDelimiter(char: Char): Boolean =
        char.isWhitespace() ||
            char == '<' || char == '>' ||
            char == '(' || char == ')' ||
            char == '[' || char == ']' ||
            char == '{' || char == '}' ||
            char == '"' || char == '\'' ||
            char == ',' || char == ';'

    private fun isValidLocalPart(local: String): Boolean {
        if (local.isEmpty() || local.startsWith('.') || local.endsWith('.')) return false
        var previousDot = false
        for (char in local) {
            if (char == '.') {
                if (previousDot) return false
                previousDot = true
            } else {
                previousDot = false
                if (!isLocalPartChar(char)) return false
            }
        }
        return true
    }

    private fun isLocalPartChar(char: Char): Boolean =
        char in 'a'..'z' ||
            char in 'A'..'Z' ||
            char in '0'..'9' ||
            char == '_' || char == '%' || char == '+' || char == '-'

    private fun isValidHost(host: String): Boolean {
        val labels = host.split('.')
        if (labels.size < 2) return false
        for (label in labels) {
            if (label.isEmpty() || label.startsWith('-') || label.endsWith('-')) return false
            if (!label.all { it.isLetterOrDigit() || it == '-' }) return false
        }
        val tld = labels.last()
        return tld.length >= 2 && tld.all { it in 'a'..'z' || it in 'A'..'Z' }
    }

    private fun statePriority(state: EmailState): Int = when (state) {
        EmailState.ENABLED -> 0
        EmailState.PENDING -> 1
        EmailState.DISABLED -> 2
        EmailState.DELETED -> 3
    }
}
