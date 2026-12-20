package com.fastmask.ui.list

import androidx.annotation.StringRes
import com.fastmask.R
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.ui.util.RelativeTimeBuckets
import com.fastmask.ui.util.RelativeTimeUnit

enum class MaskTimeSection(@StringRes val titleRes: Int) {
    TODAY(R.string.list_section_today),
    THIS_WEEK(R.string.list_section_this_week),
    THIS_MONTH(R.string.list_section_this_month),
    EARLIER(R.string.list_section_earlier),
}

data class MaskSection(val section: MaskTimeSection, val items: List<MaskedEmail>)

internal fun maskTimeSection(email: MaskedEmail, nowSec: Long): MaskTimeSection {
    val moment = email.lastActivityAt?.epochSecond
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
            MaskTimeSection.EARLIER -> earlier.add(email)
        }
    }
    return buildList(4) {
        if (today.isNotEmpty()) add(MaskSection(MaskTimeSection.TODAY, today))
        if (thisWeek.isNotEmpty()) add(MaskSection(MaskTimeSection.THIS_WEEK, thisWeek))
        if (thisMonth.isNotEmpty()) add(MaskSection(MaskTimeSection.THIS_MONTH, thisMonth))
        if (earlier.isNotEmpty()) add(MaskSection(MaskTimeSection.EARLIER, earlier))
    }
}
