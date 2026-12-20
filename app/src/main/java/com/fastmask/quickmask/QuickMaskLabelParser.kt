package com.fastmask.quickmask

import com.fastmask.domain.share.SharedLinkParser

/**
 * Parsed inline reply submitted from a Quick Mask confirmation notification.
 * At least one of [forDomain] or [description] is guaranteed non-null.
 */
internal data class QuickMaskLabelInput(
    val forDomain: String? = null,
    val description: String? = null,
)

/**
 * Splits free-form inline notification text into Fastmail's `forDomain` origin
 * and optional `description` note using [SharedLinkParser].
 */
internal object QuickMaskLabelParser {
    private val leadingSeparators: Set<Char> = setOf('-', '–', '—', ':', ',', ';', '|', ')', ']', '}')
    private val trailingSeparators: Set<Char> = setOf('-', '–', '—', ':', ',', ';', '|', '(', '[', '{')

    fun parse(rawInput: CharSequence?): QuickMaskLabelInput? {
        val trimmed = rawInput?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val match = SharedLinkParser.parseMatch(trimmed)
            ?: return QuickMaskLabelInput(forDomain = null, description = trimmed)

        val before = trimmed
            .substring(0, match.startIndex)
            .trim()
            .trimEnd { it in trailingSeparators }
            .trim()
        val after = trimmed
            .substring(match.endIndex)
            .trim()
            .trimStart { it in leadingSeparators }
            .trim()

        val description = listOf(before, after)
            .filter { it.isNotEmpty() }
            .joinToString(" ")
            .takeIf { it.isNotEmpty() }

        return QuickMaskLabelInput(
            forDomain = match.prefill.forDomain,
            description = description,
        )
    }
}
