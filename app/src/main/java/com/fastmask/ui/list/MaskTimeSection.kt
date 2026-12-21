package com.fastmask.ui.list

import androidx.annotation.StringRes
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.MaskSortField
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.SortDirection
import com.fastmask.ui.components.expressive.labelRes
import com.fastmask.ui.util.RelativeTimeBuckets
import com.fastmask.ui.util.RelativeTimeUnit

enum class MaskTimeSection(@param:StringRes val titleRes: Int) {
    TODAY(R.string.list_section_today),
    THIS_WEEK(R.string.list_section_this_week),
    THIS_MONTH(R.string.list_section_this_month),
    EARLIER(R.string.list_section_earlier),
    NEVER_USED(R.string.list_section_never_used),
}

data class MaskSection(val section: MaskTimeSection, val items: List<MaskedEmail>)

data class MaskListSection(
    val key: String,
    @param:StringRes val titleRes: Int?,
    val items: List<MaskedEmail>,
)

internal fun maskTimeSection(
    email: MaskedEmail,
    nowSec: Long,
    field: MaskSortField = MaskSortField.LAST_ACTIVITY,
): MaskTimeSection {
    val moment = when (field) {
        MaskSortField.LAST_ACTIVITY -> email.lastActivityAt?.epochSecond
        MaskSortField.LAST_MESSAGE -> {
            val lastMessage = email.lastMessageAt ?: return MaskTimeSection.NEVER_USED
            lastMessage.epochSecond
        }
        MaskSortField.CREATED_AT -> email.createdAt?.epochSecond
        else -> email.lastActivityAt?.epochSecond
    }
    return when (RelativeTimeBuckets.of(moment, nowSec).unit) {
        RelativeTimeUnit.JUST_NOW,
        RelativeTimeUnit.MINUTES,
        RelativeTimeUnit.HOURS -> MaskTimeSection.TODAY
        RelativeTimeUnit.DAYS -> MaskTimeSection.THIS_WEEK
        RelativeTimeUnit.WEEKS -> MaskTimeSection.THIS_MONTH
        RelativeTimeUnit.MONTHS,
        RelativeTimeUnit.YEARS,
        RelativeTimeUnit.NEVER -> MaskTimeSection.EARLIER
    }
}

internal fun groupMasksBySection(emails: List<MaskedEmail>, nowSec: Long): List<MaskSection> {
    if (emails.isEmpty()) return emptyList()
    val today = ArrayList<MaskedEmail>()
    val thisWeek = ArrayList<MaskedEmail>()
    val thisMonth = ArrayList<MaskedEmail>()
    val earlier = ArrayList<MaskedEmail>()
    for (email in emails) {
        when (maskTimeSection(email, nowSec)) {
            MaskTimeSection.TODAY -> today.add(email)
            MaskTimeSection.THIS_WEEK -> thisWeek.add(email)
            MaskTimeSection.THIS_MONTH -> thisMonth.add(email)
            MaskTimeSection.EARLIER,
            MaskTimeSection.NEVER_USED -> earlier.add(email)
        }
    }
    return buildList(4) {
        if (today.isNotEmpty()) add(MaskSection(MaskTimeSection.TODAY, today))
        if (thisWeek.isNotEmpty()) add(MaskSection(MaskTimeSection.THIS_WEEK, thisWeek))
        if (thisMonth.isNotEmpty()) add(MaskSection(MaskTimeSection.THIS_MONTH, thisMonth))
        if (earlier.isNotEmpty()) add(MaskSection(MaskTimeSection.EARLIER, earlier))
    }
}

internal fun groupMasksForSort(
    emails: List<MaskedEmail>,
    sort: MaskSort,
    nowSec: Long,
    pinnedIds: Set<String> = emptySet(),
    selectedFilter: EmailFilter = EmailFilter.ALL,
): List<MaskListSection> {
    if (emails.isEmpty()) return emptyList()
    if (selectedFilter != EmailFilter.PINNED && pinnedIds.isNotEmpty()) {
        val (pinned, unpinned) = emails.partition { it.state != EmailState.DELETED && it.id in pinnedIds }
        if (pinned.isNotEmpty()) {
            val pinnedSorted = if (pinned.size > 1) pinned.sortedWith(sort.comparator()) else pinned
            val pinnedSection = MaskListSection(
                key = "pinned",
                titleRes = R.string.list_section_pinned,
                items = pinnedSorted,
            )
            return if (unpinned.isEmpty()) {
                listOf(pinnedSection)
            } else {
                buildList {
                    add(pinnedSection)
                    addAll(groupUnpinnedForSort(unpinned, sort, nowSec))
                }
            }
        }
    }
    return groupUnpinnedForSort(emails, sort, nowSec)
}

private fun groupUnpinnedForSort(
    emails: List<MaskedEmail>,
    sort: MaskSort,
    nowSec: Long,
): List<MaskListSection> {
    return when (sort.field) {
        MaskSortField.LAST_ACTIVITY,
        MaskSortField.LAST_MESSAGE,
        MaskSortField.CREATED_AT -> {
            val order = if (sort.direction == SortDirection.DESCENDING) {
                MaskTimeSection.entries
            } else {
                MaskTimeSection.entries.reversed()
            }
            val grouped = emails.groupBy { maskTimeSection(it, nowSec, sort.field) }
            order.mapNotNull { bucket ->
                val items = grouped[bucket] ?: return@mapNotNull null
                MaskListSection(
                    key = "time-${bucket.name}",
                    titleRes = bucket.titleRes,
                    items = items,
                )
            }
        }
        MaskSortField.STATUS -> {
            val statusOrder = listOf(
                EmailState.ENABLED,
                EmailState.PENDING,
                EmailState.DISABLED,
                EmailState.DELETED,
            ).let { states ->
                if (sort.direction == SortDirection.ASCENDING) states else states.reversed()
            }
            val grouped = emails.groupBy { it.state }
            statusOrder.mapNotNull { state ->
                val items = grouped[state] ?: return@mapNotNull null
                MaskListSection(
                    key = "status-${state.name}",
                    titleRes = state.labelRes,
                    items = items,
                )
            }
        }
        MaskSortField.SITE_DOMAIN,
        MaskSortField.EMAIL_ADDRESS -> listOf(
            MaskListSection(
                key = "flat",
                titleRes = null,
                items = emails,
            ),
        )
    }
}
