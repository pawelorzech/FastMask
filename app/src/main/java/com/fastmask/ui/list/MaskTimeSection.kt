package com.fastmask.ui.list

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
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

@Immutable
data class MaskListSection(
    val key: String,
    @param:StringRes val titleRes: Int?,
    val items: List<MaskedEmail>,
)

private fun timeSectionMomentSec(
    email: MaskedEmail,
    field: MaskSortField,
): Long? = when (field) {
    MaskSortField.LAST_ACTIVITY -> email.lastActivityAt?.epochSecond
    MaskSortField.LAST_MESSAGE -> email.lastMessageAt?.epochSecond
    MaskSortField.CREATED_AT -> email.createdAt?.epochSecond
    else -> email.lastActivityAt?.epochSecond
}

private fun safeAddSeconds(momentSec: Long, deltaSec: Long): Long? =
    if (momentSec > Long.MAX_VALUE - deltaSec) null else momentSec + deltaSec

internal fun nextMomentBoundarySec(momentSec: Long, nowSec: Long): Long? {
    val dayBoundary = safeAddSeconds(momentSec, RelativeTimeBuckets.DAY_SECONDS) ?: return null
    if (nowSec < dayBoundary) return dayBoundary
    val weekBoundary = safeAddSeconds(momentSec, RelativeTimeBuckets.WEEK_SECONDS) ?: return null
    if (nowSec < weekBoundary) return weekBoundary
    val monthBoundary = safeAddSeconds(momentSec, RelativeTimeBuckets.MONTH_SECONDS) ?: return null
    return if (nowSec < monthBoundary) monthBoundary else null
}

internal fun nextTimeSectionBoundarySec(
    emails: List<MaskedEmail>,
    sortField: MaskSortField,
    nowSec: Long,
    pinnedIds: Set<String> = emptySet(),
    selectedFilter: EmailFilter = EmailFilter.ALL,
): Long? {
    if (emails.isEmpty()) return null
    when (sortField) {
        MaskSortField.LAST_ACTIVITY,
        MaskSortField.LAST_MESSAGE,
        MaskSortField.CREATED_AT -> Unit
        else -> return null
    }
    val skipPinned = selectedFilter != EmailFilter.PINNED && pinnedIds.isNotEmpty()
    var earliest: Long? = null
    for (email in emails) {
        if (skipPinned && email.state != EmailState.DELETED && email.id in pinnedIds) continue
        val moment = timeSectionMomentSec(email, sortField) ?: continue
        val boundary = nextMomentBoundarySec(moment, nowSec) ?: continue
        if (earliest == null || boundary < earliest) {
            earliest = boundary
        }
    }
    return earliest
}

internal fun maskTimeSection(
    email: MaskedEmail,
    nowSec: Long,
    field: MaskSortField = MaskSortField.LAST_ACTIVITY,
): MaskTimeSection {
    val moment = if (field == MaskSortField.LAST_MESSAGE) {
        email.lastMessageAt?.epochSecond ?: return MaskTimeSection.NEVER_USED
    } else {
        timeSectionMomentSec(email, field)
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
            val pinnedSection = MaskListSection(
                key = "pinned",
                titleRes = R.string.list_section_pinned,
                items = pinned,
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
