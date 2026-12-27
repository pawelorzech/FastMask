package com.fastmask.domain.share

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Share routing — the decision that made the share target dead outside a cold
 * start.
 *
 * ## What was actually observed (emulator-5554, Pixel 9a / Android 16, debug
 * build of this worktree)
 *
 * Two runs, identical intent, identical delivery mode. `am start … -a SEND
 * --activity-single-top` answered *"Warning: Activity not started, intent has
 * been delivered to currently running top-most instance"* in BOTH, and the
 * ActivityRecord id was unchanged in both — so both went through
 * `onNewIntent`, not through a fresh `onCreate`.
 *
 * - **Run A** — process launched SIGNED OUT (welcome), demo entered without
 *   leaving, sitting on the mask list. Share arrives → the app stays on the
 *   list (`Masked`, `8 ACTIVE · 10 TOTAL`). A second share, with a DIFFERENT
 *   link, does the same. No create screen, no message.
 * - **Run B** — same install, same persisted state, but the process launched
 *   already signed in. Share arrives → `New mask` / `Configure a new masked
 *   address`, domain prefilled.
 *
 * The single difference between the runs is the value `startDestination` was
 * given once in `onCreate`. That is the whole bug, and it is why nothing in
 * this file knows what a start destination is: [ShareRouter.route] is fed the
 * LIVE session state.
 *
 * Sharing from the Settings screen routed correctly in run B, and the same link
 * shared twice in a row routed twice — so "the wrong screen" and "Compose
 * structural equality" were NOT what the user hit. They are covered here
 * anyway: both are one careless refactor away from becoming true, and the
 * second one is why [ShareRequest] carries a delivery id at all.
 */
class ShareRouterTest {

    private val github = SharePrefill(forDomain = "https://www.github.com")

    private fun request(prefill: SharePrefill? = github, deliveryId: Long = 1) =
        ShareRequest(prefill = prefill, deliveryId = deliveryId)

    // --- the reproduced failure ----------------------------------------------

    @Test
    fun `a share reaching a running app on the mask list opens the create screen`() {
        // Run A above: this returned nothing at all, because the app had been
        // launched signed out and the launch-time destination was still WELCOME.
        val route = ShareRouter.route(request(), signedIn = true, locked = false)

        assertEquals(ShareRoute.OpenCreate(github), route)
    }

    // --- two shares in a row -------------------------------------------------

    @Test
    fun `the same link shared twice produces two distinct requests`() {
        // The trap: a payload-only data class is `equals` to its predecessor, so
        // a Compose `mutableStateOf` holding it reports "no change" and the
        // effect that navigates never re-runs.
        val inbox = ShareInbox()

        val first = inbox.offer(github)
        val second = inbox.offer(github)

        assertNotEquals(
            "two deliveries of the same link are structurally equal — a state " +
                "holder using structuralEqualityPolicy() would swallow the second",
            first,
            second,
        )
        assertTrue("delivery ids must increase: $first then $second", second.deliveryId > first.deliveryId)
    }

    @Test
    fun `both deliveries of the same link route to the create screen`() {
        val inbox = ShareInbox()

        val first = ShareRouter.route(inbox.offer(github), signedIn = true, locked = false)
        val second = ShareRouter.route(inbox.offer(github), signedIn = true, locked = false)

        assertEquals(ShareRoute.OpenCreate(github), first)
        assertEquals(ShareRoute.OpenCreate(github), second)
    }

    @Test
    fun `delivery ids are never reused`() {
        val inbox = ShareInbox()
        val ids = (1..50).map { inbox.offer(github).deliveryId }

        assertEquals("duplicate delivery ids: $ids", ids.size, ids.toSet().size)
    }

    @Test
    fun `an empty share still gets its own delivery id`() {
        // Text with no link is a real share too — two of them in a row must not
        // collapse into one for the same equality reason.
        val inbox = ShareInbox()

        assertNotEquals(inbox.offer(null), inbox.offer(null))
    }

    // --- the biometric gate --------------------------------------------------

    @Test
    fun `a share arriving behind the app lock waits for the unlock`() {
        val route = ShareRouter.route(request(), signedIn = true, locked = true)

        assertEquals(
            "the lock gate must not be a way into the create screen",
            ShareRoute.WaitForUnlock,
            route,
        )
    }

    @Test
    fun `the app lock is checked before the session`() {
        // Ordering matters: answering "signed out" while locked would tell an
        // onlooker something about the account state through the gate.
        assertEquals(
            ShareRoute.WaitForUnlock,
            ShareRouter.route(request(), signedIn = false, locked = true),
        )
    }

    @Test
    fun `a held share is not consumed by the lock`() {
        // Clearing it here is what would turn the gate into a share shredder.
        assertFalse(
            "a share waiting behind the lock must survive the wait",
            ShareRouter.consumes(ShareRoute.WaitForUnlock),
        )
    }

    @Test
    fun `the same share routes to the create screen once the gate comes down`() {
        val pending = request()

        assertEquals(ShareRoute.WaitForUnlock, ShareRouter.route(pending, signedIn = true, locked = true))
        assertEquals(
            ShareRoute.OpenCreate(github),
            ShareRouter.route(pending, signedIn = true, locked = false),
        )
    }

    // --- no session ----------------------------------------------------------

    @Test
    fun `a signed out share waits for sign in instead of opening a form that cannot be submitted`() {
        val route = ShareRouter.route(request(), signedIn = false, locked = false)

        assertFalse(
            "a create form with no session behind it cannot be saved: $route",
            route is ShareRoute.OpenCreate,
        )
        assertEquals(ShareRoute.WaitForSignIn, route)
        assertFalse(
            "a share waiting for sign-in must survive until sign-in, dismissal, or expiry",
            ShareRouter.consumes(route),
        )
    }

    @Test
    fun `a held signed out share routes to OpenCreate or OpenDetail once signedIn becomes true`() = runTest {
        val urlReq = request()
        assertEquals(ShareRoute.WaitForSignIn, ShareRouter.route(urlReq, signedIn = false, locked = false))
        assertEquals(
            ShareRoute.OpenCreate(github),
            ShareRouter.resolve(
                request = urlReq,
                signedIn = true,
                locked = false,
                loadCachedMasks = { emptyList() },
                refreshMasks = { Result.success(emptyList()) },
            ),
        )

        val cached = listOf(
            com.fastmask.testutil.mask(id = "mask-42").copy(email = "quiet.harbor942@fastmail.com"),
        )
        val raw = "quiet.harbor942@fastmail.com"
        val emailReq = ShareInbox().offer(prefill = SharedLinkParser.parse(raw), rawText = raw)
        assertEquals(ShareRoute.WaitForSignIn, ShareRouter.route(emailReq, signedIn = false, locked = false))
        assertEquals(
            ShareRoute.OpenDetail("mask-42"),
            ShareRouter.resolve(
                request = emailReq,
                signedIn = true,
                locked = false,
                loadCachedMasks = { cached },
                refreshMasks = { Result.success(cached) },
            ),
        )
    }

    @Test
    fun `an expired share returns Expired even after sign-in without touching cache or network`() = runTest {
        val raw = "quiet.harbor942@fastmail.com"
        val req = ShareInbox().offer(prefill = SharedLinkParser.parse(raw), rawText = raw)
        var cacheReads = 0
        var refreshCalls = 0

        assertEquals(
            ShareRoute.Expired,
            ShareRouter.route(req, signedIn = false, locked = false, expired = true),
        )
        assertEquals(
            ShareRoute.Expired,
            ShareRouter.resolve(
                request = req,
                signedIn = true,
                locked = false,
                expired = true,
                loadCachedMasks = {
                    cacheReads++
                    emptyList()
                },
                refreshMasks = {
                    refreshCalls++
                    Result.success(emptyList())
                },
            ),
        )
        assertEquals(0, cacheReads)
        assertEquals(0, refreshCalls)
        // Lock still takes precedence over expiry so no state leaks through the lock gate.
        assertEquals(
            ShareRoute.WaitForUnlock,
            ShareRouter.route(req, signedIn = false, locked = true, expired = true),
        )
    }

    // --- text with no link ---------------------------------------------------

    @Test
    fun `shared text with no link opens an empty create form`() {
        // Today's behaviour, and worth keeping: the user asked for a mask, the
        // link just was not there to find.
        val route = ShareRouter.route(request(prefill = null), signedIn = true, locked = false)

        assertEquals(ShareRoute.OpenCreate(null), route)
    }

    // --- nothing pending -----------------------------------------------------

    @Test
    fun `no pending share is idle`() {
        assertEquals(ShareRoute.Idle, ShareRouter.route(null, signedIn = true, locked = false))
        assertEquals(ShareRoute.Idle, ShareRouter.route(null, signedIn = false, locked = true))
    }

    @Test
    fun `every route that finished with the share says so`() {
        // consumes() drives "clear the pending value". Only the held route
        // answers false; a new branch defaulting to false would silently replay
        // shares forever.
        listOf(
            ShareRoute.OpenCreate(github),
            ShareRoute.OpenCreate(null),
            ShareRoute.OpenDetail("mask-1"),
            ShareRoute.Expired,
            ShareRoute.Idle,
        ).forEach { route ->
            assertTrue("$route leaves the share pending forever", ShareRouter.consumes(route))
        }
    }

    // --- masked email resolution ---------------------------------------------

    @Test
    fun `a shared masked email address in cache routes directly to OpenDetail`() {
        val cached = listOf(
            com.fastmask.testutil.mask(id = "mask-42").copy(email = "quiet.harbor942@fastmail.com"),
        )
        val raw = "Unsubscribe quiet.harbor942@fastmail.com."
        val req = ShareInbox().offer(prefill = SharedLinkParser.parse(raw), rawText = raw)

        val route = ShareRouter.route(req, signedIn = true, locked = false, cachedMasks = cached)

        assertEquals(ShareRoute.OpenDetail("mask-42"), route)
    }

    @Test
    fun `a shared email address not in cache falls back to OpenCreate`() {
        val cached = listOf(
            com.fastmask.testutil.mask(id = "mask-42").copy(email = "quiet.harbor942@fastmail.com"),
        )
        val raw = "someone.else@example.com"
        val prefill = SharedLinkParser.parse(raw)
        val req = ShareInbox().offer(prefill = prefill, rawText = raw)

        val route = ShareRouter.route(req, signedIn = true, locked = false, cachedMasks = cached)

        assertEquals(ShareRoute.OpenCreate(prefill), route)
    }

    @Test
    fun `a matched masked email share still waits behind the lock and rejects when signed out`() {
        val cached = listOf(
            com.fastmask.testutil.mask(id = "mask-42").copy(email = "quiet.harbor942@fastmail.com"),
        )
        val raw = "quiet.harbor942@fastmail.com"
        val req = ShareInbox().offer(prefill = SharedLinkParser.parse(raw), rawText = raw)

        assertEquals(
            ShareRoute.WaitForUnlock,
            ShareRouter.route(req, signedIn = true, locked = true, cachedMasks = cached),
        )
        assertEquals(
            ShareRoute.WaitForSignIn,
            ShareRouter.route(req, signedIn = false, locked = false, cachedMasks = cached),
        )
    }

    // --- on-demand bounded refresh fallback ----------------------------------

    @Test
    fun `resolve refreshes on cold cache and opens detail when shared masked email exists on server`() = runTest {
        val remoteMask = com.fastmask.testutil.mask(id = "mask-cold").copy(email = "quiet.harbor942@fastmail.com")
        val raw = "quiet.harbor942@fastmail.com"
        val req = ShareInbox().offer(prefill = SharedLinkParser.parse(raw), rawText = raw)
        var cacheReads = 0
        var refreshCalls = 0

        val route = ShareRouter.resolve(
            request = req,
            signedIn = true,
            locked = false,
            loadCachedMasks = {
                cacheReads++
                emptyList()
            },
            refreshMasks = {
                refreshCalls++
                Result.success(listOf(remoteMask))
            },
        )

        assertEquals(ShareRoute.OpenDetail("mask-cold"), route)
        assertEquals(1, cacheReads)
        assertEquals(1, refreshCalls)
    }

    @Test
    fun `resolve refreshes on stale cache miss and opens detail when shared masked email arrives`() = runTest {
        val staleMask = com.fastmask.testutil.mask(id = "mask-old").copy(email = "older.mask@fastmail.com")
        val newMask = com.fastmask.testutil.mask(id = "mask-new").copy(email = "fresh.mask@fastmail.com")
        val raw = "Contact: fresh.mask@fastmail.com"
        val req = ShareInbox().offer(prefill = SharedLinkParser.parse(raw), rawText = raw)
        var refreshCalls = 0

        val route = ShareRouter.resolve(
            request = req,
            signedIn = true,
            locked = false,
            loadCachedMasks = { listOf(staleMask) },
            refreshMasks = {
                refreshCalls++
                Result.success(listOf(staleMask, newMask))
            },
        )

        assertEquals(ShareRoute.OpenDetail("mask-new"), route)
        assertEquals(1, refreshCalls)
    }

    @Test
    fun `resolve opens detail on warm cache hit with zero network calls`() = runTest {
        val cachedMask = com.fastmask.testutil.mask(id = "mask-warm").copy(email = "quiet.harbor942@fastmail.com")
        val raw = "quiet.harbor942@fastmail.com"
        val req = ShareInbox().offer(prefill = SharedLinkParser.parse(raw), rawText = raw)
        var refreshCalls = 0

        val route = ShareRouter.resolve(
            request = req,
            signedIn = true,
            locked = false,
            loadCachedMasks = { listOf(cachedMask) },
            refreshMasks = {
                refreshCalls++
                Result.success(listOf(cachedMask))
            },
        )

        assertEquals(ShareRoute.OpenDetail("mask-warm"), route)
        assertEquals(0, refreshCalls)
    }

    @Test
    fun `resolve opens create immediately for website URL or plain text with zero network calls`() = runTest {
        var refreshCalls = 0

        val urlRaw = "https://www.github.com/settings"
        val urlPrefill = SharedLinkParser.parse(urlRaw)
        val urlRoute = ShareRouter.resolve(
            request = ShareInbox().offer(prefill = urlPrefill, rawText = urlRaw),
            signedIn = true,
            locked = false,
            loadCachedMasks = { emptyList() },
            refreshMasks = {
                refreshCalls++
                Result.success(emptyList())
            },
        )
        assertEquals(ShareRoute.OpenCreate(urlPrefill), urlRoute)

        val textRaw = "just some highlighted notes"
        val textRoute = ShareRouter.resolve(
            request = ShareInbox().offer(prefill = SharedLinkParser.parse(textRaw), rawText = textRaw),
            signedIn = true,
            locked = false,
            loadCachedMasks = { emptyList() },
            refreshMasks = {
                refreshCalls++
                Result.success(emptyList())
            },
        )
        assertEquals(ShareRoute.OpenCreate(null), textRoute)
        assertEquals(0, refreshCalls)
    }

    @Test
    fun `resolve falls back to create when offline refresh fails or misses`() = runTest {
        val raw = "unknown.mask@fastmail.com"
        val prefill = SharedLinkParser.parse(raw)
        val req = ShareInbox().offer(prefill = prefill, rawText = raw)

        val failedRoute = ShareRouter.resolve(
            request = req,
            signedIn = true,
            locked = false,
            loadCachedMasks = { emptyList() },
            refreshMasks = { Result.failure(IOException("offline")) },
        )
        assertEquals(ShareRoute.OpenCreate(prefill), failedRoute)

        val missedRoute = ShareRouter.resolve(
            request = req,
            signedIn = true,
            locked = false,
            loadCachedMasks = { emptyList() },
            refreshMasks = {
                Result.success(listOf(com.fastmask.testutil.mask(id = "m1").copy(email = "other@fastmail.com")))
            },
        )
        assertEquals(ShareRoute.OpenCreate(prefill), missedRoute)
    }

    @Test
    fun `resolve falls back to create when refresh exceeds timeout`() = runTest {
        val raw = "slow.mask@fastmail.com"
        val prefill = SharedLinkParser.parse(raw)
        val req = ShareInbox().offer(prefill = prefill, rawText = raw)

        val route = ShareRouter.resolve(
            request = req,
            signedIn = true,
            locked = false,
            loadCachedMasks = { emptyList() },
            refreshMasks = {
                delay(10_000L)
                Result.success(listOf(com.fastmask.testutil.mask(id = "m-late").copy(email = raw)))
            },
            refreshTimeoutMs = 1_000L,
        )

        assertEquals(ShareRoute.OpenCreate(prefill), route)
    }

    @Test
    fun `resolve enforces lock and signed-out guards before cache read or refresh`() = runTest {
        val raw = "quiet.harbor942@fastmail.com"
        val req = ShareInbox().offer(prefill = SharedLinkParser.parse(raw), rawText = raw)
        var cacheReads = 0
        var refreshCalls = 0

        assertEquals(
            ShareRoute.WaitForUnlock,
            ShareRouter.resolve(
                request = req,
                signedIn = true,
                locked = true,
                loadCachedMasks = {
                    cacheReads++
                    emptyList()
                },
                refreshMasks = {
                    refreshCalls++
                    Result.success(emptyList())
                },
            ),
        )
        assertEquals(
            ShareRoute.WaitForSignIn,
            ShareRouter.resolve(
                request = req,
                signedIn = false,
                locked = false,
                loadCachedMasks = {
                    cacheReads++
                    emptyList()
                },
                refreshMasks = {
                    refreshCalls++
                    Result.success(emptyList())
                },
            ),
        )
        assertEquals(0, cacheReads)
        assertEquals(0, refreshCalls)
    }
}
