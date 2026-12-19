package com.fastmask.ui.list

internal const val WORD_JOINER = '⁠'

/**
 * Display form of a masked address's local part with word joiners (U+2060) around
 * punctuation (the middle-cut ellipsis too), so lines fill up instead of breaking at
 * `.`, `_`, `-` or `…`.
 *
 * Only for display: keep the plain address as the semantics text so TalkBack and
 * copy/search read the real address.
 */
internal fun joinedLocal(local: String): String =
    buildString(local.length * 2) {
        local.forEach { c ->
            if (c.isLetterOrDigit()) append(c) else append(WORD_JOINER).append(c).append(WORD_JOINER)
        }
    }
