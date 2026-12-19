package com.fastmask.domain.model

import com.fastmask.ui.components.expressive.maskAvatarInitial
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The app stores a mask's domain as an origin ("https://www.allegro.pl"). Shown raw, every
 * site-bound mask got the avatar initial "H" and a row line starting with "https://".
 */
class MaskedEmailSiteHostTest {
    private fun mask(forDomain: String?) =
        MaskedEmail(
            id = "m1",
            email = "warm.silk862@fastmail.com",
            state = EmailState.ENABLED,
            forDomain = forDomain,
            description = null,
            createdBy = null,
            url = null,
            emailPrefix = null,
            createdAt = null,
            lastMessageAt = null,
        )

    @Test
    fun `origin is shown as a bare host`() {
        assertEquals("allegro.pl", mask("https://www.allegro.pl").siteHost)
        assertEquals("stripe.com", mask("https://stripe.com").siteHost)
        assertEquals("billing.example.com:8443", mask("http://billing.example.com:8443").siteHost)
    }

    @Test
    fun `a bare host stays as it is`() {
        assertEquals("amazon.com", mask("amazon.com").siteHost)
    }

    @Test
    fun `blank or missing domain has no host`() {
        assertNull(mask(null).siteHost)
        assertNull(mask("   ").siteHost)
    }

    @Test
    fun `avatar initial comes from the site, not from the scheme`() {
        assertEquals("A", maskAvatarInitial(mask("https://www.allegro.pl").avatarSeed))
        assertEquals("S", maskAvatarInitial(mask("https://stripe.com").avatarSeed))
        assertEquals("W", maskAvatarInitial(mask(null).avatarSeed))
    }
}
