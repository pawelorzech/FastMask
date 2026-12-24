package com.fastmask.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SiteLinkResolverTest {

    @Test
    fun `resolveWebUrl accepts http and https origins and full urls`() {
        assertEquals("https://example.com", SiteLinkResolver.resolveWebUrl("https://example.com"))
        assertEquals("http://example.com", SiteLinkResolver.resolveWebUrl("http://example.com"))
        assertEquals(
            "https://www.figma.com/login?next=%2Ffiles#top",
            SiteLinkResolver.resolveWebUrl("  https://www.figma.com/login?next=%2Ffiles#top  "),
        )
        assertEquals(
            "http://example.com:8080/account",
            SiteLinkResolver.resolveWebUrl("HTTP://example.com:8080/account"),
        )
        assertEquals(
            "https://xn--kda4b0koi.example:8443/path",
            SiteLinkResolver.resolveWebUrl("https://żółć.example:8443/path"),
        )
    }

    @Test
    fun `resolveWebUrl rejects empty strings, bare hosts, non-web schemes, and userInfo`() {
        assertNull(SiteLinkResolver.resolveWebUrl(null))
        assertNull(SiteLinkResolver.resolveWebUrl(""))
        assertNull(SiteLinkResolver.resolveWebUrl("   "))
        assertNull(SiteLinkResolver.resolveWebUrl("example.com"))
        assertNull(SiteLinkResolver.resolveWebUrl("javascript:alert(1)"))
        assertNull(SiteLinkResolver.resolveWebUrl("javascript://%0aalert(1)"))
        assertNull(SiteLinkResolver.resolveWebUrl("file:///etc/passwd"))
        assertNull(SiteLinkResolver.resolveWebUrl("file:/etc/passwd"))
        assertNull(SiteLinkResolver.resolveWebUrl("content://com.example/item/1"))
        assertNull(SiteLinkResolver.resolveWebUrl("intent:#Intent;scheme=https;end"))
        assertNull(SiteLinkResolver.resolveWebUrl("intent://scan/#Intent;end"))
        assertNull(SiteLinkResolver.resolveWebUrl("mailto:user@example.com"))
        assertNull(SiteLinkResolver.resolveWebUrl("ftp://example.com"))
        assertNull(SiteLinkResolver.resolveWebUrl("https://user@example.com/login"))
        assertNull(SiteLinkResolver.resolveWebUrl("https://user:pass@example.com"))
        assertNull(SiteLinkResolver.resolveWebUrl("https://"))
        assertNull(SiteLinkResolver.resolveWebUrl("https://exa mple.com"))
    }

    @Test
    fun `resolveDomainUrl normalizes bare domains via MaskedEmailMetadata and rejects unsafe schemes`() {
        assertEquals("https://example.com", SiteLinkResolver.resolveDomainUrl("example.com"))
        assertEquals("https://www.example.com:8443", SiteLinkResolver.resolveDomainUrl("https://WWW.Example.com:8443/path"))
        assertEquals("http://example.com", SiteLinkResolver.resolveDomainUrl("http://example.com/login"))
        assertEquals("https://example.com:8080", SiteLinkResolver.resolveDomainUrl("example.com:8080"))
        assertEquals("https://xn--kda4b0koi.example", SiteLinkResolver.resolveDomainUrl("żółć.example"))

        assertNull(SiteLinkResolver.resolveDomainUrl(null))
        assertNull(SiteLinkResolver.resolveDomainUrl(""))
        assertNull(SiteLinkResolver.resolveDomainUrl("   "))
        assertNull(SiteLinkResolver.resolveDomainUrl("javascript:alert(1)"))
        assertNull(SiteLinkResolver.resolveDomainUrl("javascript:123"))
        assertNull(SiteLinkResolver.resolveDomainUrl("file:///etc/passwd"))
        assertNull(SiteLinkResolver.resolveDomainUrl("file:/etc/passwd"))
        assertNull(SiteLinkResolver.resolveDomainUrl("content://com.example/1"))
        assertNull(SiteLinkResolver.resolveDomainUrl("intent:#Intent;scheme=https;end"))
        assertNull(SiteLinkResolver.resolveDomainUrl("intent://scan/#Intent;end"))
        assertNull(SiteLinkResolver.resolveDomainUrl("mailto:user@example.com"))
        assertNull(SiteLinkResolver.resolveDomainUrl("https://user:pass@example.com"))
        assertNull(SiteLinkResolver.resolveDomainUrl("not a host"))
    }

    @Test
    fun `resolvePrimaryUrl prefers valid url and falls back to normalized forDomain`() {
        assertEquals(
            "https://www.figma.com/login",
            SiteLinkResolver.resolvePrimaryUrl(
                url = "https://www.figma.com/login",
                forDomain = "figma.com",
            ),
        )
        assertEquals(
            "https://figma.com",
            SiteLinkResolver.resolvePrimaryUrl(
                url = "javascript:alert(1)",
                forDomain = "figma.com",
            ),
        )
        assertEquals(
            "https://figma.com",
            SiteLinkResolver.resolvePrimaryUrl(
                url = null,
                forDomain = "figma.com",
            ),
        )
        val distinctPrimary = SiteLinkResolver.resolvePrimaryUrl(
            url = "https://other.example/login",
            forDomain = "bank.example",
        )
        assertEquals("https://other.example/login", distinctPrimary)
        assertEquals("other.example", SiteLinkResolver.displayHost(distinctPrimary!!))

        assertNull(
            SiteLinkResolver.resolvePrimaryUrl(
                url = "file:///etc/passwd",
                forDomain = "https://user:pass@example.com",
            ),
        )
    }

    @Test
    fun `displayHost strips www prefix and lowercases host for valid web urls`() {
        assertEquals("figma.com", SiteLinkResolver.displayHost("https://www.figma.com/login"))
        assertEquals("other.example", SiteLinkResolver.displayHost("https://WWW.Other.Example/login"))
        assertEquals("example.com", SiteLinkResolver.displayHost("http://example.com:8080/a"))
        assertNull(SiteLinkResolver.displayHost("javascript:alert(1)"))
    }
}
