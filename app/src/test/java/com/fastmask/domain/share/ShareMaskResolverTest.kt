package com.fastmask.domain.share

import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.testutil.mask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareMaskResolverTest {

    private fun maskWith(
        id: String,
        email: String = "$id@fastmail.com",
        forDomain: String? = null,
        state: EmailState = EmailState.ENABLED,
    ): MaskedEmail = mask(id = id, state = state, forDomain = forDomain).copy(email = email)

    // --- email detection & matching -----------------------------------------

    @Test
    fun `extractEmails detects email inside plain text and strips trailing punctuation`() {
        val text = "Got spam at quiet.harbor942@fastmail.com. Please pause it!"
        assertEquals(listOf("quiet.harbor942@fastmail.com"), ShareMaskResolver.extractEmails(text))
    }

    @Test
    fun `extractEmails handles angle brackets, parentheses, quotes, and mailto links`() {
        assertEquals(
            listOf("quiet.harbor@fastmail.com"),
            ShareMaskResolver.extractEmails("From: <quiet.harbor@fastmail.com>,"),
        )
        assertEquals(
            listOf("user+tag@fastmail.com"),
            ShareMaskResolver.extractEmails("mailto:user+tag@fastmail.com?subject=Help"),
        )
        assertEquals(
            listOf("alpha@example.org"),
            ShareMaskResolver.extractEmails("(alpha@example.org);"),
        )
    }

    @Test
    fun `extractEmails ignores URL userinfo with scheme`() {
        assertEquals(
            emptyList<String>(),
            ShareMaskResolver.extractEmails("https://user:pass@example.com/login"),
        )
        assertEquals(
            emptyList<String>(),
            ShareMaskResolver.extractEmails("http://alice@example.com/path"),
        )
    }

    @Test
    fun `findMaskByEmail matches case-insensitively without stripping userinfo before @`() {
        val cached = listOf(
            maskWith(id = "m-1", email = "quiet.harbor942@fastmail.com", forDomain = "https://shop.example"),
            maskWith(id = "m-2", email = "other.mask@fastmail.com", forDomain = "https://fastmail.com"),
        )

        val matched = ShareMaskResolver.findMaskByEmail(
            text = "Sent to QUIET.HARBOR942@FASTMAIL.COM!",
            cachedMasks = cached,
        )

        assertEquals("m-1", matched?.id)
    }

    @Test
    fun `findMaskByEmail returns null when shared email is not in cache`() {
        val cached = listOf(maskWith(id = "m-1", email = "quiet.harbor942@fastmail.com"))

        assertNull(ShareMaskResolver.findMaskByEmail("unknown@fastmail.com", cached))
    }

    @Test
    fun `extractEmails remains linear on very large inputs`() {
        val largeText = "a".repeat(200_000) + " quiet.harbor942@fastmail.com " + "b".repeat(200_000)
        val startNanos = System.nanoTime()
        val found = ShareMaskResolver.extractEmails(largeText)
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000

        assertEquals(listOf("quiet.harbor942@fastmail.com"), found)
        assertTrue("Expected linear scan under 500ms, took ${elapsedMs}ms", elapsedMs < 500)
    }

    // --- normalized host matching & ordering --------------------------------

    @Test
    fun `findMasksForDomain matches across http, https, www, and uppercase variants`() {
        val cached = listOf(
            maskWith(id = "m-https-www", forDomain = "https://www.figma.com"),
            maskWith(id = "m-http", forDomain = "http://figma.com"),
            maskWith(id = "m-bare", forDomain = "FIGMA.COM"),
            maskWith(id = "m-other", forDomain = "https://github.com"),
            maskWith(id = "m-none", forDomain = null),
        )

        val queries = listOf(
            "figma.com",
            "www.figma.com",
            "http://figma.com/login",
            "https://WWW.FIGMA.COM/pricing",
        )
        for (query in queries) {
            val ids = ShareMaskResolver.findMasksForDomain(query, cached).map { it.id }
            assertEquals("Query '$query' should match all figma variants", listOf("m-https-www", "m-http", "m-bare"), ids)
        }
    }

    @Test
    fun `findMasksForDomain orders enabled masks before pending, disabled, and archived masks`() {
        val cached = listOf(
            maskWith(id = "m-deleted", forDomain = "https://figma.com", state = EmailState.DELETED),
            maskWith(id = "m-disabled", forDomain = "https://www.figma.com", state = EmailState.DISABLED),
            maskWith(id = "m-pending", forDomain = "http://figma.com", state = EmailState.PENDING),
            maskWith(id = "m-enabled", forDomain = "https://figma.com", state = EmailState.ENABLED),
        )

        val matched = ShareMaskResolver.findMasksForDomain("figma.com", cached)

        assertEquals(
            listOf("m-enabled", "m-pending", "m-disabled", "m-deleted"),
            matched.map { it.id },
        )
    }

    @Test
    fun `findMasksForDomain returns empty for blank or invalid inputs`() {
        val cached = listOf(maskWith(id = "m-1", forDomain = "https://figma.com"))

        assertTrue(ShareMaskResolver.findMasksForDomain("", cached).isEmpty())
        assertTrue(ShareMaskResolver.findMasksForDomain("   ", cached).isEmpty())
        assertTrue(ShareMaskResolver.findMasksForDomain(null, cached).isEmpty())
        assertTrue(ShareMaskResolver.findMasksForDomain("https://user@figma.com", cached).isEmpty())
    }
}
