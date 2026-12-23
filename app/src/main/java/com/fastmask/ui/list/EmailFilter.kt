package com.fastmask.ui.list

import androidx.annotation.StringRes
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail

enum class EmailFilter(
    @StringRes val labelRes: Int,
    private val admits: (MaskedEmail, Set<String>, Set<String>) -> Boolean,
) {
    ALL(R.string.filter_all, { _, _, _ -> true }),
    PINNED(R.string.filter_pinned, { email, pinnedIds, _ ->
        email.state != EmailState.DELETED && email.id in pinnedIds
    }),
    WATCHED(R.string.filter_watched, { email, _, watchedIds ->
        email.state != EmailState.DELETED && email.id in watchedIds
    }),
    ENABLED(R.string.filter_enabled, { email, _, _ -> email.isActive }),
    DISABLED(R.string.filter_disabled, { email, _, _ -> email.state == EmailState.DISABLED }),
    DELETED(R.string.filter_deleted, { email, _, _ -> email.state == EmailState.DELETED });

    fun matches(email: MaskedEmail): Boolean = admits(email, emptySet(), emptySet())

    fun matches(email: MaskedEmail, pinnedIds: Set<String>): Boolean = admits(email, pinnedIds, emptySet())

    fun matches(email: MaskedEmail, pinnedIds: Set<String>, watchedIds: Set<String>): Boolean =
        admits(email, pinnedIds, watchedIds)

    companion object {
        fun countsOf(
            emails: List<MaskedEmail>,
            query: String = "",
            pinnedIds: Set<String> = emptySet(),
            watchedIds: Set<String> = emptySet(),
        ): Map<EmailFilter, Int> {
            val hasQuery = query.isNotBlank()
            val hasPinned = pinnedIds.isNotEmpty()
            val hasWatched = watchedIds.isNotEmpty()
            var all = 0
            var pinned = 0
            var watched = 0
            var enabled = 0
            var disabled = 0
            var deleted = 0
            for (email in emails) {
                if (hasQuery && !email.matchesQuery(query)) continue
                all++
                if (email.state != EmailState.DELETED) {
                    if (hasPinned && email.id in pinnedIds) {
                        pinned++
                    }
                    if (hasWatched && email.id in watchedIds) {
                        watched++
                    }
                }
                when (email.state) {
                    EmailState.ENABLED, EmailState.PENDING -> enabled++
                    EmailState.DISABLED -> disabled++
                    EmailState.DELETED -> deleted++
                }
            }
            return mapOf(
                ALL to all,
                PINNED to pinned,
                WATCHED to watched,
                ENABLED to enabled,
                DISABLED to disabled,
                DELETED to deleted,
            )
        }
    }
}

internal fun MaskedEmail.matchesQuery(query: String): Boolean =
    email.contains(query, ignoreCase = true) ||
        description?.contains(query, ignoreCase = true) == true ||
        forDomain?.contains(query, ignoreCase = true) == true ||
        url?.contains(query, ignoreCase = true) == true

internal data class FilteredMasksAndCounts(
    val filterCounts: Map<EmailFilter, Int>,
    val filteredEmails: List<MaskedEmail>,
)

internal fun filterAndCountMasks(
    emails: List<MaskedEmail>,
    query: String,
    filter: EmailFilter,
    pinnedIds: Set<String> = emptySet(),
    watchedIds: Set<String> = emptySet(),
): FilteredMasksAndCounts {
    val hasQuery = query.isNotBlank()
    val hasPinned = pinnedIds.isNotEmpty()
    val hasWatched = watchedIds.isNotEmpty()
    var all = 0
    var pinned = 0
    var watched = 0
    var enabled = 0
    var disabled = 0
    var deleted = 0
    val filtered = ArrayList<MaskedEmail>()
    for (email in emails) {
        if (hasQuery && !email.matchesQuery(query)) continue
        all++
        val isPinned = hasPinned && email.state != EmailState.DELETED && email.id in pinnedIds
        if (isPinned) {
            pinned++
        }
        val isWatched = hasWatched && email.state != EmailState.DELETED && email.id in watchedIds
        if (isWatched) {
            watched++
        }
        when (email.state) {
            EmailState.ENABLED, EmailState.PENDING -> enabled++
            EmailState.DISABLED -> disabled++
            EmailState.DELETED -> deleted++
        }
        val matchesFilter = when (filter) {
            EmailFilter.ALL -> true
            EmailFilter.PINNED -> isPinned
            EmailFilter.WATCHED -> isWatched
            EmailFilter.ENABLED -> email.isActive
            EmailFilter.DISABLED -> email.state == EmailState.DISABLED
            EmailFilter.DELETED -> email.state == EmailState.DELETED
        }
        if (matchesFilter) {
            filtered.add(email)
        }
    }
    return FilteredMasksAndCounts(
        filterCounts = mapOf(
            EmailFilter.ALL to all,
            EmailFilter.PINNED to pinned,
            EmailFilter.WATCHED to watched,
            EmailFilter.ENABLED to enabled,
            EmailFilter.DISABLED to disabled,
            EmailFilter.DELETED to deleted,
        ),
        filteredEmails = filtered,
    )
}

fun filterMasks(
    emails: List<MaskedEmail>,
    query: String,
    filter: EmailFilter,
    pinnedIds: Set<String> = emptySet(),
    watchedIds: Set<String> = emptySet(),
): List<MaskedEmail> {
    val hasQuery = query.isNotBlank()
    if (filter == EmailFilter.ALL && !hasQuery) return emails
    return emails.filter { email ->
        filter.matches(email, pinnedIds, watchedIds) && (!hasQuery || email.matchesQuery(query))
    }
}
