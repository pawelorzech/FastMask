package com.fastmask.ui.list

import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import org.junit.Assert.assertEquals
import org.junit.Test

class EmailFilterTest {

    private fun mask(
        id: String,
        state: EmailState,
        forDomain: String? = null,
        description: String? = null,
        url: String? = null,
    ) = MaskedEmail(
        id = id, email = "$id@fastmail.com", state = state,
        forDomain = forDomain, description = description, createdBy = null,
        url = url, emailPrefix = null, createdAt = null, lastMessageAt = null,
    )

    private val masks = listOf(
        mask("a", EmailState.ENABLED, forDomain = "github.com"),
        mask("b", EmailState.PENDING, description = "Banking alerts"),
        mask("c", EmailState.DISABLED, url = "https://billing.example.org/bank"),
        mask("d", EmailState.DELETED, description = "Old bank account"),
        mask("e", EmailState.ENABLED, forDomain = "shop.example.com"),
    )

    @Test
    fun `counts are exactly the sizes of what each filter admits`() {
        val counts = EmailFilter.countsOf(masks)
        EmailFilter.entries.forEach { filter ->
            assertEquals(filter.name, masks.filter(filter::matches).size, counts[filter])
        }
    }

    @Test
    fun `Active admits PENDING as well as ENABLED`() {
        assertEquals(listOf("a", "b", "e"), masks.filter(EmailFilter.ENABLED::matches).map { it.id })
        assertEquals(3, EmailFilter.countsOf(masks)[EmailFilter.ENABLED])
        assertEquals(5, EmailFilter.countsOf(masks)[EmailFilter.ALL])
    }

    @Test
    fun `countsOf returns zero for every filter on an empty list`() {
        val counts = EmailFilter.countsOf(emptyList())
        assertEquals(EmailFilter.entries.size, counts.size)
        EmailFilter.entries.forEach { filter ->
            assertEquals(filter.name, 0, counts[filter])
        }
    }

    @Test
    fun `countsOf matches every filter predicate across 1000 masks`() {
        val states = EmailState.entries
        val large = List(1_000) { i -> mask("m$i", states[i % states.size]) }
        val counts = EmailFilter.countsOf(large)
        EmailFilter.entries.forEach { filter ->
            assertEquals(filter.name, large.count(filter::matches), counts[filter])
        }
    }

    @Test
    fun `blank and whitespace queries keep account totals`() {
        val totals = EmailFilter.countsOf(masks)
        assertEquals(totals, EmailFilter.countsOf(masks, ""))
        assertEquals(totals, EmailFilter.countsOf(masks, "   \t  "))
    }

    @Test
    fun `non-blank query scopes counts across email description domain and url`() {
        val bankCounts = EmailFilter.countsOf(masks, "BANK")
        assertEquals(3, bankCounts[EmailFilter.ALL])
        assertEquals(1, bankCounts[EmailFilter.ENABLED])
        assertEquals(1, bankCounts[EmailFilter.DISABLED])
        assertEquals(1, bankCounts[EmailFilter.DELETED])

        val domainCounts = EmailFilter.countsOf(masks, "github.com")
        assertEquals(1, domainCounts[EmailFilter.ALL])
        assertEquals(1, domainCounts[EmailFilter.ENABLED])
        assertEquals(0, domainCounts[EmailFilter.DISABLED])
        assertEquals(0, domainCounts[EmailFilter.DELETED])

        val emailCounts = EmailFilter.countsOf(masks, "d@fastmail")
        assertEquals(1, emailCounts[EmailFilter.ALL])
        assertEquals(0, emailCounts[EmailFilter.ENABLED])
        assertEquals(0, emailCounts[EmailFilter.DISABLED])
        assertEquals(1, emailCounts[EmailFilter.DELETED])
    }

    @Test
    fun `non-matching query produces zero for every filter`() {
        val counts = EmailFilter.countsOf(masks, "zzzz-no-match")
        EmailFilter.entries.forEach { filter ->
            assertEquals(filter.name, 0, counts[filter])
        }
    }

    @Test
    fun `query-scoped counts never exceed account totals`() {
        val totals = EmailFilter.countsOf(masks)
        for (query in listOf("", " ", "bank", "example", "d@", "no-match")) {
            val scoped = EmailFilter.countsOf(masks, query)
            EmailFilter.entries.forEach { filter ->
                val count = scoped.getValue(filter)
                val total = totals.getValue(filter)
                assert(count <= total) { "Expected $count <= $total for $filter with query='$query'" }
            }
        }
    }

    @Test
    fun `pinned filter matches only non-deleted pinned masks and respects search query`() {
        val pinnedIds = setOf("a", "c", "d") // d is DELETED
        val counts = EmailFilter.countsOf(masks, pinnedIds = pinnedIds)
        assertEquals(2, counts[EmailFilter.PINNED])

        val filtered = filterMasks(masks, "", EmailFilter.PINNED, pinnedIds)
        assertEquals(listOf("a", "c"), filtered.map { it.id })

        val queryCounts = EmailFilter.countsOf(masks, query = "bank", pinnedIds = pinnedIds)
        assertEquals(1, queryCounts[EmailFilter.PINNED])
        assertEquals(listOf("c"), filterMasks(masks, "bank", EmailFilter.PINNED, pinnedIds).map { it.id })
    }

    @Test
    fun `watched filter matches only non-deleted watched masks and respects search query`() {
        val watchedIds = setOf("a", "b", "d") // d is DELETED
        val counts = EmailFilter.countsOf(masks, watchedIds = watchedIds)
        assertEquals(2, counts[EmailFilter.WATCHED])

        val filtered = filterMasks(masks, "", EmailFilter.WATCHED, watchedIds = watchedIds)
        assertEquals(listOf("a", "b"), filtered.map { it.id })

        val queryCounts = EmailFilter.countsOf(masks, query = "bank", watchedIds = watchedIds)
        assertEquals(1, queryCounts[EmailFilter.WATCHED])
        assertEquals(
            listOf("b"),
            filterMasks(masks, "bank", EmailFilter.WATCHED, watchedIds = watchedIds).map { it.id },
        )
    }

    @Test
    fun `filterAndCountMasks matches countsOf and filterMasks across all filters queries pinned and watched sets`() {
        val pinnedIds = setOf("a", "c", "d")
        val watchedIds = setOf("a", "b", "d")
        val queries = listOf("", "   ", "bank", "BANK", "github.com", "d@fastmail", "zzzz-no-match")
        for (query in queries) {
            val expectedCounts = EmailFilter.countsOf(masks, query = query, pinnedIds = pinnedIds, watchedIds = watchedIds)
            for (filter in EmailFilter.entries) {
                val expectedFiltered = filterMasks(masks, query, filter, pinnedIds, watchedIds)
                val result = filterAndCountMasks(masks, query, filter, pinnedIds, watchedIds)
                assertEquals("counts mismatch for query='$query' filter=$filter", expectedCounts, result.filterCounts)
                assertEquals("filtered mismatch for query='$query' filter=$filter", expectedFiltered, result.filteredEmails)
            }
        }
    }
}
