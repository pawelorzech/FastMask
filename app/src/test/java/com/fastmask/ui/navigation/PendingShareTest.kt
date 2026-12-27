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

        // Signed-out request is held with expiry and routes once signedIn transitions to true.
        var nowMs = 1_000L
        val signedOutPending = PendingShare(
            clock = { nowMs },
            signedOutHoldTimeoutMs = 5_000L,
            processNonce = "proc-1",
        )
        signedOutPending.onCreate(intent, null)
        val waiting = ShareRouter.route(signedOutPending.request, signedIn = false, locked = false)
        assertEquals(ShareRoute.WaitForSignIn, waiting)
        signedOutPending.onRouted(waiting)
        assertNotNull(signedOutPending.request)
        assertEquals(6_000L, signedOutPending.holdExpiresAtMs)
        assertFalse(signedOutPending.isExpired())

        // Routing after sign-in within the hold window opens detail and consumes.
        nowMs = 4_000L
        val signedInRoute = ShareRouter.route(
            signedOutPending.request,
            signedIn = true,
            locked = false,
            cachedMasks = cached,
            expired = signedOutPending.isExpired(),
        )
        assertEquals(ShareRoute.OpenDetail("mask-99"), signedInRoute)
        signedOutPending.onRouted(signedInRoute)
        assertNull(signedOutPending.request)
        assertNull(signedOutPending.holdExpiresAtMs)
    }

    @Test
    fun `signed-out held share expires after timeout and does not survive recreation past deadline`() {
        var nowMs = 10_000L
        val intent = shareIntent("https://example.com/signup")
        val pending = PendingShare(
            clock = { nowMs },
            signedOutHoldTimeoutMs = 300_000L,
            processNonce = "proc-1",
        )
        pending.onCreate(intent, null)
        pending.onRouted(ShareRoute.WaitForSignIn)
        assertNotNull(pending.request)
        assertEquals(310_000L, pending.holdExpiresAtMs)

        // Rotation before deadline keeps the share with the SAME deadline.
        nowMs = 100_000L
        val state = Bundle()
        pending.save(state)
        val rotated = PendingShare(
            clock = { nowMs },
            signedOutHoldTimeoutMs = 300_000L,
            processNonce = "proc-1",
        )
        rotated.onCreate(intent, state)
        assertNotNull(rotated.request)
        assertEquals(310_000L, rotated.holdExpiresAtMs)
        assertEquals(210_000L, rotated.remainingHoldMs())

        // Advancing past deadline expires and clears the held share.
        nowMs = 310_000L
        assertTrue(rotated.isExpired())
        assertTrue(rotated.expireIfNeeded())
        assertNull(rotated.request)
        assertNull(rotated.holdExpiresAtMs)

        // Recreating from the saved state after the deadline also drops the stale share.
        val recreatedLate = PendingShare(
            clock = { nowMs },
            signedOutHoldTimeoutMs = 300_000L,
            processNonce = "proc-1",
        )
        recreatedLate.onCreate(intent, state)
        assertNull(recreatedLate.request)
    }

    @Test
    fun `signed-out held share is cleared on explicit dismiss and on sign-out`() {
        var nowMs = 1_000L
        val intent = shareIntent("https://github.com/signup")
        val pending = PendingShare(
            clock = { nowMs },
            signedOutHoldTimeoutMs = 300_000L,
            processNonce = "proc-1",
        )
        pending.onCreate(intent, null)
        pending.onRouted(ShareRoute.WaitForSignIn)
        assertNotNull(pending.request)

        pending.dismiss()
        assertNull(pending.request)
        assertNull(pending.holdExpiresAtMs)

        val state = Bundle()
        pending.save(state)
        val recreated = PendingShare(clock = { nowMs }, processNonce = "proc-1")
        recreated.onCreate(intent, state)
        assertNull(recreated.request)

        // Sign-out clears any pending share so it never replays later.
        val signOutPending = PendingShare(clock = { nowMs }, processNonce = "proc-1")
        signOutPending.onCreate(intent, null)
        signOutPending.onRouted(ShareRoute.WaitForSignIn)
        assertNotNull(signOutPending.request)
        signOutPending.clearOnSignOut()
        assertNull(signOutPending.request)
        assertNull(signOutPending.holdExpiresAtMs)
    }
}
