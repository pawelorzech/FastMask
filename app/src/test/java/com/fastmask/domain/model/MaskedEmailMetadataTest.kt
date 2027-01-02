package com.fastmask.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MaskedEmailMetadataTest {

    @Test
    fun `an IDN host is converted to punycode instead of refused`() {
        assertEquals("https://xn--kda4b0koi.example", MaskedEmailMetadata.normalizeForDomain("żółć.example"))
        assertEquals("https://xn--kda4b0koi.example:8443", MaskedEmailMetadata.normalizeForDomain("https://żółć.example:8443/path"))
    }

    @Test
    fun `bare host becomes an https origin`() {
        assertEquals("https://example.com", MaskedEmailMetadata.normalizeForDomain("example.com"))
    }

    @Test
    fun `page url is reduced to its origin`() {
        assertEquals(
            "https://www.example.com:8443",
            MaskedEmailMetadata.normalizeForDomain("https://WWW.Example.com:8443/account/new?q=1#form"),
        )
    }

    @Test
    fun `explicit http origin is preserved`() {
        assertEquals("http://example.com", MaskedEmailMetadata.normalizeForDomain("http://example.com/path"))
    }

    @Test
    fun `empty string remains an explicit clear operation`() {
        assertEquals("", MaskedEmailMetadata.normalizeForDomain("  "))
    }

    @Test
    fun `unescaped characters in path query and fragment still normalize to origin`() {
        assertEquals(
            "https://example.com",
            MaskedEmailMetadata.normalizeForDomain("https://example.com/search?filter=a|b&meta={1}^2#section|3"),
        )
        assertEquals(
            "http://example.com:8080",
            MaskedEmailMetadata.normalizeForDomain("http://example.com:8080/items/{id}^1?sort=asc|desc"),
        )
        assertEquals(
            "https://example.com",
            MaskedEmailMetadata.normalizeForDomain("example.com/path/{a}?q=x|y^z"),
        )
        assertEquals(
            "https://example.com",
            MaskedEmailMetadata.normalizeForDomain("https://example.com?q=a|b{c}^d"),
        )
        assertEquals(
            "https://example.com",
            MaskedEmailMetadata.normalizeForDomain("https://example.com#frag{a|b}^c"),
        )
        assertEquals(
            "https://xn--kda4b0koi.example:8443",
            MaskedEmailMetadata.normalizeForDomain("https://żółć.example:8443/path/{1}?q=a|b^c"),
        )
    }

    @Test
    fun `non web schemes and malformed hosts are rejected`() {
        assertNull(MaskedEmailMetadata.normalizeForDomain("mailto:user@example.com"))
        assertNull(MaskedEmailMetadata.normalizeForDomain("ftp://example.com/path?a=1|2"))
        assertNull(MaskedEmailMetadata.normalizeForDomain("not a host"))
        assertNull(MaskedEmailMetadata.normalizeForDomain("https://exa mple.com/a?x=1|2"))
        assertNull(MaskedEmailMetadata.normalizeForDomain("https://example.com\\path"))
        assertNull(MaskedEmailMetadata.normalizeForDomain("https://user@example.com"))
        assertNull(MaskedEmailMetadata.normalizeForDomain("https://user@example.com/a?x=1|2"))
    }

    @Test
    fun `canonicalHost extracts lowercase host without www in a single pass`() {
        assertEquals("example.com", MaskedEmailMetadata.canonicalHost("https://WWW.Example.com:8443/account?q=1|2#frag"))
        assertEquals("example.com", MaskedEmailMetadata.canonicalHost("http://example.com/path"))
        assertEquals("xn--kda4b0koi.example", MaskedEmailMetadata.canonicalHost("https://www.żółć.example:8443/path"))
        assertNull(MaskedEmailMetadata.canonicalHost(null))
        assertNull(MaskedEmailMetadata.canonicalHost("   "))
        assertNull(MaskedEmailMetadata.canonicalHost("www."))
        assertNull(MaskedEmailMetadata.canonicalHost("ftp://example.com"))
        assertNull(MaskedEmailMetadata.canonicalHost("https://user@example.com"))
    }
}
