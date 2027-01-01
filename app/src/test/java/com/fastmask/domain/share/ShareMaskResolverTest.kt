package com.fastmask.domain.share

import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.MaskedEmailMetadata
import com.fastmask.testutil.mask
import java.net.URI
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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

    // --- canonical-host pre-indexing ----------------------------------------

    @Test
    fun `indexMasksByHost and indexed findMasksForDomain match linear scan across variants and invalid inputs`() {
        val cached = listOf(
            maskWith(id = "m-https-www", forDomain = "https://www.figma.com"),
            maskWith(id = "m-http", forDomain = "http://figma.com"),
            maskWith(id = "m-bare", forDomain = "FIGMA.COM"),
            maskWith(id = "m-other", forDomain = "https://github.com"),
            maskWith(id = "m-none", forDomain = null),
            maskWith(id = "m-blank", forDomain = "   "),
            maskWith(id = "m-invalid", forDomain = "https://user@figma.com"),
        )
        val indexed = ShareMaskResolver.indexMasksByHost(cached)

        val queries = listOf(
            "figma.com",
            "www.figma.com",
            "http://figma.com/login",
            "https://WWW.FIGMA.COM/pricing",
            "github.com",
            "unknown.example",
            "",
            "   ",
            null,
            "https://user@figma.com",
        )
        for (query in queries) {
            assertEquals(
                "Indexed lookup should match linear scan for query '$query'",
                ShareMaskResolver.findMasksForDomain(query, cached),
                ShareMaskResolver.findMasksForDomain(query, indexed),
            )
        }
    }

    @Test
    fun `indexMasksByHost preserves state priority ordering`() {
        val cached = listOf(
            maskWith(id = "m-deleted", forDomain = "https://figma.com", state = EmailState.DELETED),
            maskWith(id = "m-disabled", forDomain = "https://www.figma.com", state = EmailState.DISABLED),
            maskWith(id = "m-pending", forDomain = "http://figma.com", state = EmailState.PENDING),
            maskWith(id = "m-enabled-1", forDomain = "https://figma.com", state = EmailState.ENABLED),
            maskWith(id = "m-enabled-2", forDomain = "FIGMA.COM", state = EmailState.ENABLED),
        )

        val indexed = ShareMaskResolver.indexMasksByHost(cached)
        val matched = ShareMaskResolver.findMasksForDomain("figma.com", indexed)

        assertEquals(
            listOf("m-enabled-1", "m-enabled-2", "m-pending", "m-disabled", "m-deleted"),
            matched.map { it.id },
        )
    }

    @Test
    fun `indexed lookups stay fast across 1000 masks and 15 keystrokes`() {
        val states = EmailState.entries
        val cached = (0 until 1_000).map { i ->
            maskWith(
                id = "m-$i",
                forDomain = if (i % 200 == 0) "https://www.example.com" else "https://site$i.example",
                state = states[i % states.size],
            )
        }

        val indexed = ShareMaskResolver.indexMasksByHost(cached)
        val target = "www.example.com" // 15 characters -> 15 keystrokes
        val startNanos = System.nanoTime()
        var lastResult: List<MaskedEmail> = emptyList()
        for (len in 1..target.length) {
            lastResult = ShareMaskResolver.findMasksForDomain(target.substring(0, len), indexed)
        }
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000

        assertEquals(ShareMaskResolver.findMasksForDomain(target, cached), lastResult)
        assertEquals(5, lastResult.size)
        assertTrue("Expected 15 indexed lookups over 1000 masks under 500ms, took ${elapsedMs}ms", elapsedMs < 500)
    }

    @Test
    fun `canonicalHost and cached MaskedEmail canonicalHost match baseline normalizeForDomain pipeline across variants`() {
        fun baselineCanonicalHost(raw: String?): String? {
            val value = raw?.takeIf { it.isNotBlank() } ?: return null
            val normalizedOrigin = MaskedEmailMetadata.normalizeForDomain(value)
                ?.takeIf { it.isNotBlank() }
                ?: return null
            return runCatching { URI(normalizedOrigin).host }.getOrNull()
                ?.lowercase(Locale.ROOT)
                ?.removePrefix("www.")
                ?.takeIf { it.isNotEmpty() }
        }

        val inputs = listOf(
            null,
            "",
            "   ",
            "example.com",
            "www.example.com",
            "WWW.EXAMPLE.COM",
            "www.",
            "https://www.",
            "http://example.com",
            "HTTPS://WWW.Example.COM:8443/path/to/page?q=a|b{c}^d#frag|1",
            "http://shop.example.org:8080/items/{id}^1?sort=asc|desc",
            "example.com:8080/login",
            "https://example.com:",
            "żółć.example",
            "https://WWW.ŻÓŁĆ.example:8443/path/{1}?q=a|b^c",
            "https://münchen.de/test",
            "https://[::1]:8080/status",
            "https://[2001:db8::1]",
            "ftp://example.com/file",
            "mailto:user@example.com",
            "https://user@example.com",
            "https://user:pass@example.com/login",
            "not a host",
            "https://exa mple.com/a",
            "https://example.com\\path",
            "https://my_site.example.com",
        )

        for (raw in inputs) {
            val expected = baselineCanonicalHost(raw)
            assertEquals("ShareMaskResolver.canonicalHost mismatch for '$raw'", expected, ShareMaskResolver.canonicalHost(raw))
            assertEquals("MaskedEmailMetadata.canonicalHost mismatch for '$raw'", expected, MaskedEmailMetadata.canonicalHost(raw))
            val emailMask = maskWith(id = "m", forDomain = raw)
            assertEquals("MaskedEmail.canonicalHost mismatch for '$raw'", expected, emailMask.canonicalHost)
        }
    }

    @Test
    fun `MaskedEmail caches canonicalHost lazily per instance and recomputes on copy`() {
        val original = maskWith(id = "m-1", forDomain = "https://WWW.Example.COM:8443/account")
        val first = original.canonicalHost
        val second = original.canonicalHost
        assertEquals("example.com", first)
        assertSame("Expected repeated canonicalHost reads to return the same cached instance", first, second)

        val indexed = ShareMaskResolver.indexMasksByHost(listOf(original))
        assertEquals(listOf(original), indexed["example.com"])

        val copied = original.copy(forDomain = "https://www.github.com")
        assertEquals("github.com", copied.canonicalHost)
    }
}
