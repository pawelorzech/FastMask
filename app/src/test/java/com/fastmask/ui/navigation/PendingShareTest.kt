package com.fastmask.ui.navigation

import android.content.Intent
import android.os.Bundle
import android.text.SpannableString
import com.fastmask.domain.share.ShareIntentPolicy
import com.fastmask.domain.share.SharePrefill
import com.fastmask.domain.share.ShareRoute
import com.fastmask.domain.share.ShareRouter
import com.fastmask.testutil.mask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PendingShareTest {

    private fun shareIntent(text: String = "https://github.com") =
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)

    private fun processTextIntent(text: CharSequence = "https://github.com") =
        Intent(Intent.ACTION_PROCESS_TEXT)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_PROCESS_TEXT, text)

    @Test
    fun `a share delivered to onNewIntent is reported so the Activity may adopt its intent`() {
        val pending = PendingShare()
        pending.onCreate(Intent(Intent.ACTION_MAIN), null)

        assertTrue(pending.onNewIntent(shareIntent()))
        assertNotNull(pending.request)
    }

    @Test
    fun `a non-share onNewIntent keeps the held share and is reported so the launch intent is not overwritten`() {
        val pending = PendingShare()
        pending.onCreate(shareIntent(), null)
        val held = pending.request
        assertNotNull(held)

        assertFalse(pending.onNewIntent(Intent(Intent.ACTION_MAIN)))

        assertEquals(held, pending.request)
    }

    @Test
    fun `a consumed share is not routed again after recreation`() {
        val pending = PendingShare()
        pending.onCreate(shareIntent(), null)
        pending.onRouted(ShareRoute.OpenCreate(null))
        val state = Bundle()
        pending.save(state)

        val recreated = PendingShare()
        recreated.onCreate(shareIntent(), state)

        assertNull(recreated.request)
    }

    @Test
    fun `ACTION_PROCESS_TEXT with a domain prefills CreateEmail`() {
        val pending = PendingShare()
        pending.onCreate(processTextIntent("example.com/signup"), null)

        val request = pending.request
        assertNotNull(request)
        assertEquals(
            ShareRoute.OpenCreate(SharePrefill(forDomain = "https://example.com")),
            ShareRouter.route(request, signedIn = true, locked = false),
        )
    }

    @Test
    fun `ACTION_PROCESS_TEXT with a cached masked email opens EmailDetail`() {
        val cached = listOf(mask(id = "mask-99").copy(email = "quiet.harbor942@fastmail.com"))
        val pending = PendingShare()
        pending.onCreate(processTextIntent("quiet.harbor942@fastmail.com"), null)

        assertEquals(
            ShareRoute.OpenDetail("mask-99"),
            ShareRouter.route(pending.request, signedIn = true, locked = false, cachedMasks = cached),
        )
    }

    @Test
    fun `ACTION_PROCESS_TEXT with plain text opens empty CreateEmail`() {
        val pending = PendingShare()
        pending.onCreate(processTextIntent("just some highlighted notes"), null)

        assertEquals(
            ShareRoute.OpenCreate(null),
            ShareRouter.route(pending.request, signedIn = true, locked = false),
        )
    }

    @Test
    fun `ACTION_PROCESS_TEXT reads Spanned EXTRA_PROCESS_TEXT safely`() {
        val spanned = SpannableString("https://fastmail.com/settings")
        val pending = PendingShare()
        pending.onCreate(processTextIntent(spanned), null)

        assertEquals("https://fastmail.com/settings", pending.request?.rawText)
        assertEquals(SharePrefill(forDomain = "https://fastmail.com"), pending.request?.prefill)
    }

    @Test
    fun `ACTION_PROCESS_TEXT truncates oversized payloads and ignores blank text`() {
        val huge = "x".repeat(50_000)
        val pendingHuge = PendingShare()
        pendingHuge.onCreate(processTextIntent(huge), null)
        assertEquals(ShareIntentPolicy.MAX_SHARED_TEXT_LENGTH, pendingHuge.request?.rawText?.length)

        val pendingBlank = PendingShare()
        pendingBlank.onCreate(processTextIntent("   \n\t "), null)
        assertNull(pendingBlank.request)
    }

    @Test
    fun `ACTION_PROCESS_TEXT delivered to onNewIntent replaces pending share`() {
        val pending = PendingShare()
        pending.onCreate(Intent(Intent.ACTION_MAIN), null)

        assertTrue(pending.onNewIntent(processTextIntent("github.com")))
        assertEquals(SharePrefill(forDomain = "https://github.com"), pending.request?.prefill)
    }

    @Test
    fun `ACTION_PROCESS_TEXT respects lock hold, signed-out rejection, and rotation consumption`() {
        val intent = processTextIntent("quiet.harbor942@fastmail.com")
        val cached = listOf(mask(id = "mask-99").copy(email = "quiet.harbor942@fastmail.com"))
        val pending = PendingShare()
        pending.onCreate(intent, null)

        // Held behind App Lock without consuming.
        val lockedRoute = ShareRouter.route(pending.request, signedIn = true, locked = true, cachedMasks = cached)
        assertEquals(ShareRoute.WaitForUnlock, lockedRoute)
        pending.onRouted(lockedRoute)
        assertNotNull(pending.request)

        // Routes once unlocked, then consumes so rotation does not replay it.
        val unlockedRoute = ShareRouter.route(pending.request, signedIn = true, locked = false, cachedMasks = cached)
        assertEquals(ShareRoute.OpenDetail("mask-99"), unlockedRoute)
        pending.onRouted(unlockedRoute)
        assertNull(pending.request)

        val state = Bundle()
        pending.save(state)
        val recreated = PendingShare()
        recreated.onCreate(intent, state)
        assertNull(recreated.request)

        // Signed-out request is rejected and consumed so it does not replay after later sign-in.
        val signedOutPending = PendingShare()
        signedOutPending.onCreate(intent, null)
        val rejected = ShareRouter.route(signedOutPending.request, signedIn = false, locked = false)
        assertEquals(ShareRoute.RejectSignedOut, rejected)
        signedOutPending.onRouted(rejected)
        assertNull(signedOutPending.request)
    }
}
