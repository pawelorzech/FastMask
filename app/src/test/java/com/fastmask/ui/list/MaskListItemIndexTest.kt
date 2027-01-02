package com.fastmask.ui.list

import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.MaskSortField
import com.fastmask.domain.model.SortDirection
import com.fastmask.testutil.mask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class MaskListItemIndexTest {

    private val now: Instant = Instant.parse("2026-06-15T12:00:00Z")
    private val nowSec = now.epochSecond

    private fun ago(seconds: Long): Instant = now.minusSeconds(seconds)

    @Test
    fun `flat section without header offsets by leading banner slot`() {
        val masks = listOf(
            mask("a", email = "alpha@fastmail.com", forDomain = "alpha.com"),
            mask("b", email = "beta@fastmail.com", forDomain = "beta.com"),
            mask("c", email = "gamma@fastmail.com", forDomain = "gamma.com"),
        )
        val sections = groupMasksForSort(
            emails = masks,
            sort = MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.ASCENDING),
            nowSec = nowSec,
        )

        // 0: demo-banner, 1: alpha, 2: beta, 3: gamma
        assertEquals(1, findMaskListItemIndex(sections, "alpha@fastmail.com"))
        assertEquals(2, findMaskListItemIndex(sections, "beta@fastmail.com"))
        assertEquals(3, findMaskListItemIndex(sections, "gamma@fastmail.com"))
    }

    @Test
    fun `pinned section offsets unpinned time-grouped rows across headers and pinned items`() {
        val masks = listOf(
            mask("p1", email = "pin1@fastmail.com", createdAt = ago(60)),
            mask("p2", email = "pin2@fastmail.com", createdAt = ago(120)),
            mask("new", email = "new@fastmail.com", createdAt = ago(30)),
            mask("old", email = "old@fastmail.com", createdAt = ago(90 * 86_400L)),
        )
        val sections = groupMasksForSort(
            emails = masks,
            sort = MaskSort.DEFAULT,
            nowSec = nowSec,
            pinnedIds = setOf("p1", "p2"),
            selectedFilter = EmailFilter.ALL,
        )

        // 0: demo-banner
        // 1: Pinned header, 2: pin1, 3: pin2
        // 4: Today header, 5: new
        // 6: Earlier header, 7: old
        assertEquals(2, findMaskListItemIndex(sections, "pin1@fastmail.com"))
        assertEquals(3, findMaskListItemIndex(sections, "pin2@fastmail.com"))
        assertEquals(5, findMaskListItemIndex(sections, "new@fastmail.com"))
        assertEquals(7, findMaskListItemIndex(sections, "old@fastmail.com"))
    }

    @Test
    fun `pinned section followed by flat section skips header for flat section`() {
        val masks = listOf(
            mask("a", email = "alpha@fastmail.com", forDomain = "alpha.com"),
            mask("b", email = "beta@fastmail.com", forDomain = "beta.com"),
            mask("c", email = "gamma@fastmail.com", forDomain = "gamma.com"),
        )
        val sections = groupMasksForSort(
            emails = masks,
            sort = MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.ASCENDING),
            nowSec = nowSec,
            pinnedIds = setOf("c"),
            selectedFilter = EmailFilter.ALL,
        )

        // 0: demo-banner
        // 1: Pinned header, 2: gamma
        // (no header for flat section) 3: alpha, 4: beta
        assertEquals(2, findMaskListItemIndex(sections, "gamma@fastmail.com"))
        assertEquals(3, findMaskListItemIndex(sections, "alpha@fastmail.com"))
        assertEquals(4, findMaskListItemIndex(sections, "beta@fastmail.com"))
    }

    @Test
    fun `last message descending places newly created mask in never used section`() {
        val masks = listOf(
            mask("today", email = "today@fastmail.com", createdAt = ago(90 * 86_400L), lastMessageAt = ago(60)),
            mask("earlier", email = "earlier@fastmail.com", createdAt = ago(90 * 86_400L), lastMessageAt = ago(60 * 86_400L)),
            mask("fresh", email = "fresh@fastmail.com", createdAt = ago(10), lastMessageAt = null),
        )
        val sections = groupMasksForSort(
            emails = masks,
            sort = MaskSort(MaskSortField.LAST_MESSAGE, SortDirection.DESCENDING),
            nowSec = nowSec,
        )

        // 0: demo-banner
        // 1: Today header, 2: today
        // 3: Earlier header, 4: earlier
        // 5: Never used header, 6: fresh
        assertEquals(2, findMaskListItemIndex(sections, "today@fastmail.com"))
        assertEquals(4, findMaskListItemIndex(sections, "earlier@fastmail.com"))
        assertEquals(6, findMaskListItemIndex(sections, "fresh@fastmail.com"))
    }

    @Test
    fun `returns null when target email is missing or sections are empty`() {
        assertNull(findMaskListItemIndex(emptyList(), "missing@fastmail.com"))

        val sections = groupMasksForSort(
            emails = listOf(mask("a", email = "alpha@fastmail.com", createdAt = ago(60))),
            sort = MaskSort.DEFAULT,
            nowSec = nowSec,
        )
        assertNull(findMaskListItemIndex(sections, "missing@fastmail.com"))
    }
}
