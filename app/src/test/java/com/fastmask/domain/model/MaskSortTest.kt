package com.fastmask.domain.model

import com.fastmask.testutil.mask
import java.time.Instant
import java.util.Locale
import kotlin.math.sign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MaskSortTest {

    private val t1: Instant = Instant.parse("2026-01-01T10:00:00Z")
    private val t2: Instant = Instant.parse("2026-02-01T10:00:00Z")
    private val t3: Instant = Instant.parse("2026-03-01T10:00:00Z")

    @Test
    fun `last activity sorts by lastMessageAt with createdAt fallback and deterministic tie-breaking`() {
        val items = listOf(
            mask("id2", email = "beta@fastmail.com", createdAt = t2, lastMessageAt = null),
            mask("id1", email = "alpha@fastmail.com", createdAt = t2, lastMessageAt = null),
            mask("id3", email = "alpha@fastmail.com", createdAt = t2, lastMessageAt = null),
            mask("newest", email = "z@fastmail.com", createdAt = t1, lastMessageAt = t3),
            mask("missing", email = "m@fastmail.com", createdAt = null, lastMessageAt = null),
        )

        val desc = items.sortedWith(MaskSort(MaskSortField.LAST_ACTIVITY, SortDirection.DESCENDING).comparator())
        assertEquals(listOf("newest", "id1", "id3", "id2", "missing"), desc.map { it.id })

        val asc = items.sortedWith(MaskSort(MaskSortField.LAST_ACTIVITY, SortDirection.ASCENDING).comparator())
        assertEquals(listOf("missing", "id1", "id3", "id2", "newest"), asc.map { it.id })
    }

    @Test
    fun `last message places never-used masks last in descending and first in ascending`() {
        val items = listOf(
            mask("neverB", email = "b@fastmail.com", createdAt = t3, lastMessageAt = null),
            mask("neverA", email = "a@fastmail.com", createdAt = t1, lastMessageAt = null),
            mask("oldMsg", email = "c@fastmail.com", createdAt = t1, lastMessageAt = t1),
            mask("newMsg", email = "d@fastmail.com", createdAt = t1, lastMessageAt = t2),
        )

        val desc = items.sortedWith(MaskSort(MaskSortField.LAST_MESSAGE, SortDirection.DESCENDING).comparator())
        assertEquals(listOf("newMsg", "oldMsg", "neverA", "neverB"), desc.map { it.id })

        val asc = items.sortedWith(MaskSort(MaskSortField.LAST_MESSAGE, SortDirection.ASCENDING).comparator())
        assertEquals(listOf("neverA", "neverB", "oldMsg", "newMsg"), asc.map { it.id })
    }

    @Test
    fun `created date ignores lastMessageAt and handles null createdAt`() {
        val items = listOf(
            mask("old", createdAt = t1, lastMessageAt = t3),
            mask("new", createdAt = t3, lastMessageAt = null),
            mask("mid", createdAt = t2, lastMessageAt = t2),
            mask("none", createdAt = null, lastMessageAt = t3),
        )

        val desc = items.sortedWith(MaskSort(MaskSortField.CREATED_AT, SortDirection.DESCENDING).comparator())
        assertEquals(listOf("new", "mid", "old", "none"), desc.map { it.id })

        val asc = items.sortedWith(MaskSort(MaskSortField.CREATED_AT, SortDirection.ASCENDING).comparator())
        assertEquals(listOf("none", "old", "mid", "new"), asc.map { it.id })
    }

    @Test
    fun `site domain sorts case-insensitively and keeps blank or missing domains last in both directions`() {
        val items = listOf(
            mask("blank", email = "a@fastmail.com", forDomain = "   "),
            mask("missing", email = "b@fastmail.com", forDomain = null),
            mask("zebra", email = "z@fastmail.com", forDomain = "https://www.Zebra.com/shop"),
            mask("alpha2", email = "b@fastmail.com", forDomain = "alpha.com"),
            mask("alpha1", email = "a@fastmail.com", forDomain = "ALPHA.COM"),
        )

        val aToZ = items.sortedWith(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.ASCENDING).comparator())
        assertEquals(listOf("alpha1", "alpha2", "zebra", "blank", "missing"), aToZ.map { it.id })

        val zToA = items.sortedWith(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.DESCENDING).comparator())
        assertEquals(listOf("zebra", "alpha1", "alpha2", "blank", "missing"), zToA.map { it.id })
    }

    @Test
    fun `email address sorts case-insensitively with id tie-breaking`() {
        val items = listOf(
            mask("2", email = "Beta@fastmail.com"),
            mask("1", email = "alpha@fastmail.com"),
            mask("3", email = "ALPHA@fastmail.com"),
            mask("4", email = "gamma@fastmail.com"),
        )

        val aToZ = items.sortedWith(MaskSort(MaskSortField.EMAIL_ADDRESS, SortDirection.ASCENDING).comparator())
        assertEquals(listOf("1", "3", "2", "4"), aToZ.map { it.id })

        val zToA = items.sortedWith(MaskSort(MaskSortField.EMAIL_ADDRESS, SortDirection.DESCENDING).comparator())
        assertEquals(listOf("4", "2", "1", "3"), zToA.map { it.id })
    }

    @Test
    fun `status sorts Active Pending Off Archived and reverses for Archived first`() {
        val items = listOf(
            mask("archived", email = "a@fastmail.com", state = EmailState.DELETED),
            mask("off", email = "b@fastmail.com", state = EmailState.DISABLED),
            mask("pending", email = "c@fastmail.com", state = EmailState.PENDING),
            mask("activeB", email = "z@fastmail.com", state = EmailState.ENABLED),
            mask("activeA", email = "a@fastmail.com", state = EmailState.ENABLED),
        )

        val activeFirst = items.sortedWith(MaskSort(MaskSortField.STATUS, SortDirection.ASCENDING).comparator())
        assertEquals(listOf("activeA", "activeB", "pending", "off", "archived"), activeFirst.map { it.id })

        val archivedFirst = items.sortedWith(MaskSort(MaskSortField.STATUS, SortDirection.DESCENDING).comparator())
        assertEquals(listOf("archived", "off", "pending", "activeA", "activeB"), archivedFirst.map { it.id })
    }

    @Test
    fun `withField preserves direction within the same group and uses default across groups`() {
        val oldestActivity = MaskSort(MaskSortField.LAST_ACTIVITY, SortDirection.ASCENDING)
        assertEquals(
            MaskSort(MaskSortField.CREATED_AT, SortDirection.ASCENDING),
            oldestActivity.withField(MaskSortField.CREATED_AT),
        )
        assertEquals(
            MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.ASCENDING),
            MaskSort.DEFAULT.withField(MaskSortField.SITE_DOMAIN),
        )
        assertEquals(
            MaskSort(MaskSortField.EMAIL_ADDRESS, SortDirection.DESCENDING),
            MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.DESCENDING).withField(MaskSortField.EMAIL_ADDRESS),
        )
        assertEquals(
            MaskSort(MaskSortField.STATUS, SortDirection.ASCENDING),
            MaskSort.DEFAULT.withField(MaskSortField.STATUS),
        )
    }

    @Test
    fun `fromStored falls back safely to default on missing or corrupt values`() {
        assertEquals(MaskSort.DEFAULT, MaskSort.fromStored(null, null))
        assertEquals(MaskSort.DEFAULT, MaskSort.fromStored("CORRUPT", "ASCENDING"))
        assertEquals(MaskSort.DEFAULT, MaskSort.fromStored("CREATED_AT", "CORRUPT"))
        assertEquals(MaskSort.DEFAULT, MaskSort.fromStored("CREATED_AT", null))

        val valid = MaskSort.fromStored("SITE_DOMAIN", "DESCENDING")
        assertEquals(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.DESCENDING), valid)
        assertFalse(valid.isDefault)
        assertTrue(MaskSort.DEFAULT.isDefault)
    }

    @Test
    fun `compareIgnoreCaseRoot matches Locale ROOT lowercase comparison`() {
        val samples = listOf(
            "",
            "a",
            "A",
            "alpha",
            "ALPHA",
            "Alpha.com",
            "alpha_1.com",
            "alpha-1.com",
            "alpha[1]",
            "beta@fastmail.com",
            "BETA@FASTMAIL.COM",
            "zebra",
            "Zebra",
            "ümlaut.de",
            "ÜMLAUT.DE",
            "allegro.pl",
            "ALLEGRO.PL",
            // Turkish dotted I (U+0130 -> "i\u0307" under Locale.ROOT)
            "\u0130zmir.com",
            "izmir.com",
            "i\u0307zmir.com",
            "Izmir.com",
            "IZMIR.COM",
            // Greek final sigma (U+03A3 -> U+03C2 at word end vs U+03C3 mid-word)
            "\u0391\u03A3",
            "\u0391\u03A3\u0391",
            "\u0391\u03C3",
            "\u0391\u03C2",
            "\u0391\u03A3~",
            "\u0391\u03A3a",
            "\u039F\u0394\u03A5\u03A3\u03A3\u0395\u03A5\u03A3.gr",
            "\u03BF\u03B4\u03C5\u03C3\u03C3\u03B5\u03C5\u03C2.gr",
            "\u03BF\u03B4\u03C5\u03C3\u03C3\u03B5\u03C5\u03C3.gr",
            // Supplementary-plane case pairs (Deseret Long I U+10400/U+10428 and Long E U+10401/U+10429)
            "\uD801\uDC00",
            "\uD801\uDC28",
            "\uD801\uDC01",
            "\uD801\uDC29",
            "a\uD801\uDC00.com",
            "A\uD801\uDC28.com",
        )
        for (a in samples) {
            for (b in samples) {
                val expected = a.lowercase(Locale.ROOT).compareTo(b.lowercase(Locale.ROOT)).sign
                val actual = compareIgnoreCaseRoot(a, b).sign
                assertEquals("Mismatch comparing '$a' vs '$b'", expected, actual)
            }
        }
    }

    @Test
    fun `site domain sort matches Locale ROOT ordering for internationalized hosts`() {
        val items = listOf(
            mask("dottedI", email = "a@fastmail.com", forDomain = "\u0130zmir.com"),
            mask("plainI", email = "b@fastmail.com", forDomain = "izmir.com"),
            mask("sigmaFinal", email = "c@fastmail.com", forDomain = "\u0391\u03A3~.gr"),
            mask("sigmaMedial", email = "d@fastmail.com", forDomain = "\u0391\u03A3a.gr"),
            mask("deseretUpper", email = "e@fastmail.com", forDomain = "\uD801\uDC00.example"),
            mask("deseretLower", email = "f@fastmail.com", forDomain = "\uD801\uDC28.example"),
        )
        val expectedAsc = items.sortedWith(
            compareBy<MaskedEmail> { it.siteHost!!.lowercase(Locale.ROOT) }
                .thenBy { it.email.lowercase(Locale.ROOT) }
                .thenBy { it.id },
        )
        val actualAsc = items.sortedWith(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.ASCENDING).comparator())
        assertEquals(expectedAsc.map { it.id }, actualAsc.map { it.id })
    }
}
