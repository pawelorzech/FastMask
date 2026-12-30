package com.fastmask.ui.list

import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.MaskSortField
import com.fastmask.domain.model.SortDirection
import com.fastmask.testutil.mask
import com.fastmask.ui.util.RelativeTimeBuckets
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MaskTimeSectionTest {

    private val now: Instant = Instant.parse("2026-06-15T12:00:00Z")
    private val nowSec = now.epochSecond

    private fun ago(seconds: Long): Instant = now.minusSeconds(seconds)

    private fun sectionOf(createdAt: Instant?, lastMessageAt: Instant? = null) =
        maskTimeSection(mask("m", createdAt = createdAt, lastMessageAt = lastMessageAt), nowSec)

    @Test
    fun `thresholds match the relative time label`() {
        assertEquals(MaskTimeSection.TODAY, sectionOf(ago(30)))
        assertEquals(MaskTimeSection.TODAY, sectionOf(ago(23 * 3_600L)))
        assertEquals(MaskTimeSection.THIS_WEEK, sectionOf(ago(24 * 3_600L)))
        assertEquals(MaskTimeSection.THIS_WEEK, sectionOf(ago(6 * 86_400L)))
        assertEquals(MaskTimeSection.THIS_MONTH, sectionOf(ago(7 * 86_400L)))
        assertEquals(MaskTimeSection.THIS_MONTH, sectionOf(ago(29 * 86_400L)))
        assertEquals(MaskTimeSection.EARLIER, sectionOf(ago(30 * 86_400L)))
    }

    @Test
    fun `last message beats creation time and a missing time is earlier`() {
        assertEquals(MaskTimeSection.TODAY, sectionOf(createdAt = ago(400 * 86_400L), lastMessageAt = ago(60)))
        assertEquals(MaskTimeSection.EARLIER, sectionOf(createdAt = null))
    }

    @Test
    fun `a future timestamp from a skewed clock lands in today`() {
        assertEquals(MaskTimeSection.TODAY, sectionOf(now.plusSeconds(3_600)))
    }

    @Test
    fun `sections are ordered newest first and keep row order`() {
        val masks = listOf(
            mask("old", createdAt = ago(90 * 86_400L)),
            mask("a", createdAt = ago(60)),
            mask("week", createdAt = ago(3 * 86_400L)),
            mask("b", createdAt = ago(120)),
        )

        val sections = groupMasksForSort(masks, MaskSort.DEFAULT, nowSec)

        assertEquals(
            listOf(
                R.string.list_section_today,
                R.string.list_section_this_week,
                R.string.list_section_earlier,
            ),
            sections.map { it.titleRes },
        )
        assertEquals(listOf("a", "b"), sections[0].items.map { it.id })
    }

    @Test
    fun `last message sort separates never used masks and reverses buckets when ascending`() {
        val masks = listOf(
            mask("today", createdAt = ago(90 * 86_400L), lastMessageAt = ago(60)),
            mask("earlier", createdAt = ago(90 * 86_400L), lastMessageAt = ago(60 * 86_400L)),
            mask("never", createdAt = ago(60), lastMessageAt = null),
        )

        val desc = groupMasksForSort(masks, MaskSort(MaskSortField.LAST_MESSAGE, SortDirection.DESCENDING), nowSec)
        assertEquals(
            listOf(R.string.list_section_today, R.string.list_section_earlier, R.string.list_section_never_used),
            desc.map { it.titleRes },
        )

        val asc = groupMasksForSort(masks.reversed(), MaskSort(MaskSortField.LAST_MESSAGE, SortDirection.ASCENDING), nowSec)
        assertEquals(
            listOf(R.string.list_section_never_used, R.string.list_section_earlier, R.string.list_section_today),
            asc.map { it.titleRes },
        )
    }

    @Test
    fun `created date sort groups by createdAt rather than lastMessageAt`() {
        val masks = listOf(
            mask("oldCreatedNewMail", createdAt = ago(90 * 86_400L), lastMessageAt = ago(30)),
            mask("newCreated", createdAt = ago(120), lastMessageAt = null),
        )

        val sections = groupMasksForSort(masks, MaskSort(MaskSortField.CREATED_AT, SortDirection.DESCENDING), nowSec)
        assertEquals(listOf(R.string.list_section_today, R.string.list_section_earlier), sections.map { it.titleRes })
        assertEquals(listOf("newCreated"), sections[0].items.map { it.id })
        assertEquals(listOf("oldCreatedNewMail"), sections[1].items.map { it.id })
    }

    @Test
    fun `status sort groups by EmailState in active-first and archived-first order`() {
        val masks = listOf(
            mask("archived", state = EmailState.DELETED),
            mask("active", state = EmailState.ENABLED),
            mask("off", state = EmailState.DISABLED),
            mask("pending", state = EmailState.PENDING),
        )

        val activeFirst = groupMasksForSort(masks, MaskSort(MaskSortField.STATUS, SortDirection.ASCENDING), nowSec)
        assertEquals(
            listOf(R.string.state_enabled, R.string.state_pending, R.string.state_disabled, R.string.state_deleted),
            activeFirst.map { it.titleRes },
        )

        val archivedFirst = groupMasksForSort(masks, MaskSort(MaskSortField.STATUS, SortDirection.DESCENDING), nowSec)
        assertEquals(
            listOf(R.string.state_deleted, R.string.state_disabled, R.string.state_pending, R.string.state_enabled),
            archivedFirst.map { it.titleRes },
        )
    }

    @Test
    fun `site domain and email address sorts render a single flat section with no header`() {
        val masks = listOf(mask("a"), mask("b"))

        val byDomain = groupMasksForSort(masks, MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.ASCENDING), nowSec)
        assertEquals(1, byDomain.size)
        assertEquals(null, byDomain[0].titleRes)
        assertEquals(listOf("a", "b"), byDomain[0].items.map { it.id })

        val byEmail = groupMasksForSort(masks, MaskSort(MaskSortField.EMAIL_ADDRESS, SortDirection.DESCENDING), nowSec)
        assertEquals(1, byEmail.size)
        assertEquals(null, byEmail[0].titleRes)
        assertEquals(listOf("a", "b"), byEmail[0].items.map { it.id })
    }

    @Test
    fun `empty list produces no sections and all four buckets preserve enum order`() {
        assertEquals(emptyList<MaskListSection>(), groupMasksForSort(emptyList(), MaskSort.DEFAULT, nowSec))

        val masks = listOf(
            mask("earlier", createdAt = ago(60 * 86_400L)),
            mask("month", createdAt = ago(14 * 86_400L)),
            mask("week", createdAt = ago(2 * 86_400L)),
            mask("today", createdAt = ago(300)),
        )
        val sections = groupMasksForSort(masks, MaskSort.DEFAULT, nowSec)
        assertEquals(
            listOf(
                R.string.list_section_today,
                R.string.list_section_this_week,
                R.string.list_section_this_month,
                R.string.list_section_earlier,
            ),
            sections.map { it.titleRes },
        )
    }

    @Test
    fun `pinned masks are grouped into a leading Pinned section preserving active sort order`() {
        val masks = listOf(
            mask("todayUnpinned", createdAt = ago(60), lastMessageAt = ago(60)),
            mask("todayPinned", createdAt = ago(120), lastMessageAt = ago(120)),
            mask("earlierPinned", createdAt = ago(90 * 86_400L), lastMessageAt = ago(90 * 86_400L)),
            mask("earlierUnpinned", createdAt = ago(100 * 86_400L), lastMessageAt = ago(100 * 86_400L)),
        )

        val sections = groupMasksForSort(
            emails = masks,
            sort = MaskSort.DEFAULT,
            nowSec = nowSec,
            pinnedIds = setOf("todayPinned", "earlierPinned"),
            selectedFilter = EmailFilter.ALL,
        )

        assertEquals(
            listOf(R.string.list_section_pinned, R.string.list_section_today, R.string.list_section_earlier),
            sections.map { it.titleRes },
        )
        assertEquals(listOf("todayPinned", "earlierPinned"), sections[0].items.map { it.id })
        assertEquals(listOf("todayUnpinned"), sections[1].items.map { it.id })
        assertEquals(listOf("earlierUnpinned"), sections[2].items.map { it.id })
    }

    @Test
    fun `pinned section is omitted when Pinned filter is active`() {
        val masks = listOf(
            mask("todayPinned", createdAt = ago(60), lastMessageAt = ago(60)),
            mask("earlierPinned", createdAt = ago(90 * 86_400L), lastMessageAt = ago(90 * 86_400L)),
        )

        val sections = groupMasksForSort(
            emails = masks,
            sort = MaskSort.DEFAULT,
            nowSec = nowSec,
            pinnedIds = setOf("todayPinned", "earlierPinned"),
            selectedFilter = EmailFilter.PINNED,
        )

        assertEquals(
            listOf(R.string.list_section_today, R.string.list_section_earlier),
            sections.map { it.titleRes },
        )
    }

    @Test
    fun `deleted masks are never placed in the leading Pinned section`() {
        val masks = listOf(
            mask("activePinned", state = EmailState.ENABLED, createdAt = ago(60)),
            mask("deletedPinned", state = EmailState.DELETED, createdAt = ago(120)),
        )

        val sections = groupMasksForSort(
            emails = masks,
            sort = MaskSort(MaskSortField.STATUS, SortDirection.ASCENDING),
            nowSec = nowSec,
            pinnedIds = setOf("activePinned", "deletedPinned"),
            selectedFilter = EmailFilter.ALL,
        )

        assertEquals(listOf(R.string.list_section_pinned, R.string.state_deleted), sections.map { it.titleRes })
        assertEquals(listOf("activePinned"), sections[0].items.map { it.id })
        assertEquals(listOf("deletedPinned"), sections[1].items.map { it.id })
    }

    @Test
    fun `flat domain sort still separates pinned masks into a leading Pinned section`() {
        val masks = listOf(
            mask("a", forDomain = "alpha.com"),
            mask("b", forDomain = "beta.com"),
        )

        val sections = groupMasksForSort(
            emails = masks,
            sort = MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.ASCENDING),
            nowSec = nowSec,
            pinnedIds = setOf("b"),
            selectedFilter = EmailFilter.ALL,
        )

        assertEquals(listOf(R.string.list_section_pinned, null), sections.map { it.titleRes })
        assertEquals(listOf("b"), sections[0].items.map { it.id })
        assertEquals(listOf("a"), sections[1].items.map { it.id })
    }

    @Test
    fun `nextTimeSectionBoundarySec returns earliest day week and month boundaries`() {
        val todayMask = mask("today", createdAt = ago(30))
        val weekMask = mask("week", createdAt = ago(2 * RelativeTimeBuckets.DAY_SECONDS))
        val monthMask = mask("month", createdAt = ago(10 * RelativeTimeBuckets.DAY_SECONDS))

        assertEquals(
            todayMask.createdAt!!.epochSecond + RelativeTimeBuckets.DAY_SECONDS,
            nextTimeSectionBoundarySec(listOf(todayMask), MaskSortField.LAST_ACTIVITY, nowSec),
        )
        assertEquals(
            weekMask.createdAt!!.epochSecond + RelativeTimeBuckets.WEEK_SECONDS,
            nextTimeSectionBoundarySec(listOf(weekMask), MaskSortField.LAST_ACTIVITY, nowSec),
        )
        assertEquals(
            monthMask.createdAt!!.epochSecond + RelativeTimeBuckets.MONTH_SECONDS,
            nextTimeSectionBoundarySec(listOf(monthMask), MaskSortField.LAST_ACTIVITY, nowSec),
        )

        // Earliest boundary across mixed buckets is the TODAY mask's 1-day boundary.
        assertEquals(
            todayMask.createdAt!!.epochSecond + RelativeTimeBuckets.DAY_SECONDS,
            nextTimeSectionBoundarySec(listOf(monthMask, weekMask, todayMask), MaskSortField.LAST_ACTIVITY, nowSec),
        )
    }

    @Test
    fun `nextTimeSectionBoundarySec returns null for EARLIER NEVER_USED empty and non-date sorts`() {
        val earlierMask = mask("earlier", createdAt = ago(30 * RelativeTimeBuckets.DAY_SECONDS))
        val neverUsedMask = mask("never", createdAt = ago(60), lastMessageAt = null)
        val noTimestampMask = mask("none", createdAt = null, lastMessageAt = null)
        val todayMask = mask("today", createdAt = ago(60))

        assertNull(nextTimeSectionBoundarySec(emptyList(), MaskSortField.LAST_ACTIVITY, nowSec))
        assertNull(nextTimeSectionBoundarySec(listOf(earlierMask, noTimestampMask), MaskSortField.LAST_ACTIVITY, nowSec))
        assertNull(nextTimeSectionBoundarySec(listOf(neverUsedMask), MaskSortField.LAST_MESSAGE, nowSec))
        assertNull(nextTimeSectionBoundarySec(listOf(todayMask), MaskSortField.STATUS, nowSec))
        assertNull(nextTimeSectionBoundarySec(listOf(todayMask), MaskSortField.SITE_DOMAIN, nowSec))
        assertNull(nextTimeSectionBoundarySec(listOf(todayMask), MaskSortField.EMAIL_ADDRESS, nowSec))
    }

    @Test
    fun `nextTimeSectionBoundarySec skips pinned non-deleted masks unless PINNED filter is active`() {
        val pinnedToday = mask("pinnedToday", state = EmailState.ENABLED, createdAt = ago(60))
        val unpinnedWeek = mask("unpinnedWeek", state = EmailState.ENABLED, createdAt = ago(2 * RelativeTimeBuckets.DAY_SECONDS))
        val deletedPinnedToday = mask("deletedPinned", state = EmailState.DELETED, createdAt = ago(120))

        // Under ALL, pinned non-deleted mask is skipped so the unpinned week boundary is returned.
        assertEquals(
            unpinnedWeek.createdAt!!.epochSecond + RelativeTimeBuckets.WEEK_SECONDS,
            nextTimeSectionBoundarySec(
                emails = listOf(pinnedToday, unpinnedWeek),
                sortField = MaskSortField.LAST_ACTIVITY,
                nowSec = nowSec,
                pinnedIds = setOf("pinnedToday"),
                selectedFilter = EmailFilter.ALL,
            ),
        )

        // All-pinned list under ALL has no unpinned time-sectioned masks -> null.
        assertNull(
            nextTimeSectionBoundarySec(
                emails = listOf(pinnedToday),
                sortField = MaskSortField.LAST_ACTIVITY,
                nowSec = nowSec,
                pinnedIds = setOf("pinnedToday"),
                selectedFilter = EmailFilter.ALL,
            ),
        )

        // Under PINNED filter, pinned masks are time-sectioned so their boundary is returned.
        assertEquals(
            pinnedToday.createdAt!!.epochSecond + RelativeTimeBuckets.DAY_SECONDS,
            nextTimeSectionBoundarySec(
                emails = listOf(pinnedToday),
                sortField = MaskSortField.LAST_ACTIVITY,
                nowSec = nowSec,
                pinnedIds = setOf("pinnedToday"),
                selectedFilter = EmailFilter.PINNED,
            ),
        )

        // Deleted masks are never placed in the Pinned section even if their ID is in pinnedIds.
        assertEquals(
            deletedPinnedToday.createdAt!!.epochSecond + RelativeTimeBuckets.DAY_SECONDS,
            nextTimeSectionBoundarySec(
                emails = listOf(pinnedToday, deletedPinnedToday),
                sortField = MaskSortField.LAST_ACTIVITY,
                nowSec = nowSec,
                pinnedIds = setOf("pinnedToday", "deletedPinned"),
                selectedFilter = EmailFilter.ALL,
            ),
        )
    }

    @Test
    fun `nextTimeSectionBoundarySec handles future timestamps extreme timestamps and sort fields`() {
        val futureMoment = now.plusSeconds(3_600)
        val futureMask = mask("future", createdAt = futureMoment)
        assertEquals(
            futureMoment.epochSecond + RelativeTimeBuckets.DAY_SECONDS,
            nextTimeSectionBoundarySec(listOf(futureMask), MaskSortField.LAST_ACTIVITY, nowSec),
        )

        val maxMask = mask("max", createdAt = Instant.MAX)
        val minMask = mask("min", createdAt = Instant.MIN)
        assertEquals(
            Instant.MAX.epochSecond + RelativeTimeBuckets.DAY_SECONDS,
            nextTimeSectionBoundarySec(listOf(maxMask, minMask), MaskSortField.LAST_ACTIVITY, nowSec),
        )
        assertNull(nextMomentBoundarySec(Long.MAX_VALUE - 10, nowSec))
        assertNull(nextMomentBoundarySec(Long.MIN_VALUE, nowSec))

        // CREATED_AT uses createdAt even when lastMessageAt is newer.
        val oldCreatedRecentMsg = mask(
            "mixed",
            createdAt = ago(10 * RelativeTimeBuckets.DAY_SECONDS),
            lastMessageAt = ago(60),
        )
        assertEquals(
            oldCreatedRecentMsg.createdAt!!.epochSecond + RelativeTimeBuckets.MONTH_SECONDS,
            nextTimeSectionBoundarySec(listOf(oldCreatedRecentMsg), MaskSortField.CREATED_AT, nowSec),
        )
        assertEquals(
            oldCreatedRecentMsg.lastMessageAt!!.epochSecond + RelativeTimeBuckets.DAY_SECONDS,
            nextTimeSectionBoundarySec(listOf(oldCreatedRecentMsg), MaskSortField.LAST_MESSAGE, nowSec),
        )
    }
}
