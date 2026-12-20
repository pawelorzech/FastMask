package com.fastmask.ui.list

import androidx.annotation.StringRes
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail

enum class EmailFilter(
    @StringRes val labelRes: Int,
    private val admits: (MaskedEmail) -> Boolean,
) {
    ALL(R.string.filter_all, { true }),
    ENABLED(R.string.filter_enabled, { it.isActive }),
    DISABLED(R.string.filter_disabled, { it.state == EmailState.DISABLED }),
    DELETED(R.string.filter_deleted, { it.state == EmailState.DELETED });

    fun matches(email: MaskedEmail): Boolean = admits(email)

    companion object {
        fun countsOf(emails: List<MaskedEmail>, query: String = ""): Map<EmailFilter, Int> {
            val scoped = if (query.isNotBlank()) emails.filter { it.matchesQuery(query) } else emails
            return entries.associateWith { filter -> scoped.count(filter::matches) }
        }
    }
}

internal fun MaskedEmail.matchesQuery(query: String): Boolean =
    email.contains(query, ignoreCase = true) ||
        description?.contains(query, ignoreCase = true) == true ||
        forDomain?.contains(query, ignoreCase = true) == true ||
        url?.contains(query, ignoreCase = true) == true

fun filterMasks(emails: List<MaskedEmail>, query: String, filter: EmailFilter): List<MaskedEmail> {
    val hasQuery = query.isNotBlank()
    if (filter == EmailFilter.ALL && !hasQuery) return emails
    return emails.filter { email ->
        filter.matches(email) && (!hasQuery || email.matchesQuery(query))
    }
}
