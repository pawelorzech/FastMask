package com.fastmask.quickmask

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.test.core.app.ApplicationProvider
import com.fastmask.domain.model.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PendingQuickMaskTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun pendingIntent(nonce: String): Intent =
        createPendingQuickMaskLaunchIntent(context, nonce)

    // --- nonce store --------------------------------------------------------

    @Test
    fun `nonce store issues one-time nonces and rejects replay or blank values`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()

        assertTrue(store.contains(nonce))
        assertTrue(store.consume(nonce))
        assertFalse("a consumed nonce must not validate again", store.contains(nonce))
        assertFalse("a consumed nonce must not be consumable twice", store.consume(nonce))
        assertFalse(store.consume(null))
        assertFalse(store.consume(""))
        assertFalse(store.consume("   "))
        assertFalse(store.consume("forged-external-nonce"))
    }

    @Test
    fun `nonce store evicts oldest entries when capacity is exceeded`() {
        val store = QuickMaskNonceStore(maxEntries = 2)
        val first = store.issue()
        val second = store.issue()
        val third = store.issue()

        assertFalse(store.contains(first))
        assertTrue(store.contains(second))
        assertTrue(store.contains(third))
    }

    @Test
    fun `persisted nonce store survives fresh instances, consumes once, and evicts oldest`() {
        val prefs = context.getSharedPreferences("test_quick_mask_nonces_persist", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        var now = 1_000L

        val firstProcess = QuickMaskNonceStore(prefs = prefs, maxEntries = 2, nowMs = { now })
        val oldest = firstProcess.issue()
        now += 10L
        val middle = firstProcess.issue()
        now += 10L
        val newest = firstProcess.issue()

        // Simulate Android process death by creating a brand-new store backed by the same SharedPreferences.
        val recreatedProcess = QuickMaskNonceStore(prefs = prefs, maxEntries = 2, nowMs = { now })
        assertFalse("evicted nonce must not survive persistence", recreatedProcess.contains(oldest))
        assertTrue("non-evicted nonce must survive process death", recreatedProcess.contains(middle))
        assertTrue("newest nonce must survive process death", recreatedProcess.contains(newest))

        // PendingQuickMask in the new process accepts the persisted OPEN_DETAIL intent.
        val detailIntent = createOpenDetailLaunchIntent(context, "mask-persisted", newest)
        val pending = PendingQuickMask(recreatedProcess)
        pending.onCreate(detailIntent, null)
        assertEquals("mask-persisted", pending.request?.maskId)
        assertEquals(newest, pending.request?.nonce)

        // One-time consumption removes the nonce from persistence so another fresh instance rejects replay.
        assertTrue(pending.consumeNonce(newest))
        assertFalse(pending.consumeNonce(newest))
        val afterConsumeProcess = QuickMaskNonceStore(prefs = prefs, maxEntries = 2, nowMs = { now })
        assertFalse("consumed nonce must not replay after another restart", afterConsumeProcess.contains(newest))
        assertTrue("unconsumed sibling nonce must remain valid", afterConsumeProcess.contains(middle))
    }

    @Test
    fun `persisted nonce store expires stale nonces after 24 hours and PendingQuickMask ignores them`() {
        val prefs = context.getSharedPreferences("test_quick_mask_nonces_expiry", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        var now = 10_000L

        val issuer = QuickMaskNonceStore(prefs = prefs, nowMs = { now })
        val nonce = issuer.issue()
        val detailIntent = createOpenDetailLaunchIntent(context, "mask-expired", nonce)

        // Still valid just before 24 hours.
        now += QuickMaskNonceStore.NONCE_TTL_MS - 1L
        val beforeExpiry = QuickMaskNonceStore(prefs = prefs, nowMs = { now })
        assertTrue(beforeExpiry.contains(nonce))

        // Expired at 24 hours: fresh store rejects it, removes it from prefs, and PendingQuickMask lands safely on idle.
        now += 1L
        val afterExpiry = QuickMaskNonceStore(prefs = prefs, nowMs = { now })
        assertFalse(afterExpiry.contains(nonce))
        assertFalse(afterExpiry.consume(nonce))
        assertFalse("expired nonce should be pruned from SharedPreferences", prefs.contains(nonce))

        val pending = PendingQuickMask(afterExpiry)
        pending.onCreate(detailIntent, null)
        assertNull("expired detail intent must be ignored safely", pending.request)
    }

    // --- intent & PendingIntent contracts -----------------------------------

    @Test
    fun `pending quick mask PendingIntent is immutable and distinct from plain app handoffs`() {
        val plain = createAppLaunchIntent(context)
        val pending = createPendingQuickMaskLaunchIntent(context, "nonce-1")

        assertFalse(
            "pending quick mask intent must not filterEqual a plain launch intent",
            plain.filterEquals(pending),
        )
        assertNull(extractPendingQuickMaskPayload(plain))
        assertEquals(
            PendingQuickMaskPayload.CreateMask(nonce = "nonce-1"),
            extractPendingQuickMaskPayload(pending),
        )

        val wrapper = PendingIntentActivityWrapper(
            context,
            QuickMaskSlot.TILE_HAND_OFF.openRequestCode,
            pending,
            PendingIntent.FLAG_UPDATE_CURRENT,
            false,
        )
        assertFalse("PendingIntentActivityWrapper must be immutable", wrapper.isMutable)
        assertEquals(
            PendingQuickMaskPayload.CreateMask(nonce = "nonce-1"),
            extractPendingQuickMaskPayload(wrapper.intent),
        )
        assertEquals(QuickMaskSlot.TILE_HAND_OFF.openRequestCode, wrapper.requestCode)

        val pendingPi = requireNotNull(wrapper.pendingIntent)
        val shadowPi = shadowOf(pendingPi)
        assertTrue(
            "PendingIntent must keep FLAG_IMMUTABLE",
            shadowPi.flags and PendingIntent.FLAG_IMMUTABLE != 0,
        )
        assertTrue(
            "PendingIntent must keep FLAG_UPDATE_CURRENT",
            shadowPi.flags and PendingIntent.FLAG_UPDATE_CURRENT != 0,
        )
        assertEquals(
            PendingQuickMaskPayload.CreateMask(nonce = "nonce-1"),
            extractPendingQuickMaskPayload(shadowPi.savedIntent),
        )
        assertFalse(
            "wrapper PendingIntent must not filterEqual a plain launch intent",
            plain.filterEquals(shadowPi.savedIntent),
        )
        assertEquals(QuickMaskSlot.TILE_HAND_OFF.openRequestCode, shadowPi.requestCode)
        assertNotEquals(
            QuickMaskSlot.CREATED_OPEN.openRequestCode,
            shadowPi.requestCode,
        )
        assertNotEquals(
            QuickMaskSlot.UNDO_RESULT.openRequestCode,
            shadowPi.requestCode,
        )
    }

    // --- PendingQuickMask lifecycle -----------------------------------------

    @Test
    fun `crafted external intent without a valid in-process nonce is ignored`() {
        val store = QuickMaskNonceStore()
        val pending = PendingQuickMask(store)

        val forgedWithFakeNonce = Intent(Intent.ACTION_MAIN)
            .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.CREATE_MASK.wireValue)
            .putExtra(EXTRA_QUICK_MASK_NONCE, "forged-nonce")
        pending.onCreate(forgedWithFakeNonce, null)
        assertNull(pending.request)

        val forgedWithoutNonce = Intent(Intent.ACTION_MAIN)
            .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.CREATE_MASK.wireValue)
        assertFalse(pending.onNewIntent(forgedWithoutNonce))
        assertNull(pending.request)
    }

    @Test
    fun `rotation before unlock preserves the pending quick mask request`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val launchIntent = pendingIntent(nonce)

        val first = PendingQuickMask(store)
        first.onCreate(launchIntent, null)
        assertEquals(nonce, first.request?.nonce)

        // Held behind AppLockGate: WaitForUnlock does not consume.
        first.onRouted(PendingQuickMaskRoute.WaitForUnlock)
        assertNotNull(first.request)

        val state = Bundle()
        first.save(state)

        val recreated = PendingQuickMask(store)
        recreated.onCreate(launchIntent, state)
        assertEquals(nonce, recreated.request?.nonce)
    }

    @Test
    fun `rotation after consumption does not replay the pending quick mask request`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val launchIntent = pendingIntent(nonce)

        val first = PendingQuickMask(store)
        first.onCreate(launchIntent, null)
        assertEquals(nonce, first.request?.nonce)

        assertTrue(store.consume(nonce))
        first.onRouted(PendingQuickMaskRoute.Execute(nonce))
        assertNull(first.request)

        val state = Bundle()
        first.save(state)

        val recreated = PendingQuickMask(store)
        recreated.onCreate(launchIntent, state)
        assertNull(recreated.request)
    }

    @Test
    fun `onNewIntent accepts a valid handoff and ignores plain or forged intents`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val pending = PendingQuickMask(store)
        pending.onCreate(Intent(Intent.ACTION_MAIN), null)
        assertNull(pending.request)

        assertTrue(pending.onNewIntent(pendingIntent(nonce)))
        val held = pending.request
        assertEquals(nonce, held?.nonce)

        // Plain intent must not clear or replace the held request.
        assertFalse(pending.onNewIntent(Intent(Intent.ACTION_MAIN)))
        assertEquals(held, pending.request)

        // Forged intent must not overwrite the held request.
        val forged = Intent(Intent.ACTION_MAIN)
            .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.CREATE_MASK.wireValue)
            .putExtra(EXTRA_QUICK_MASK_NONCE, "forged")
        assertFalse(pending.onNewIntent(forged))
        assertEquals(held, pending.request)
    }

    @Test
    fun `pending quick mask survives rotation via saved state even when activity intent is a share`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val shareIntent = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "https://example.com")

        val first = PendingQuickMask(store)
        first.onCreate(shareIntent, null)
        assertTrue(first.onNewIntent(pendingIntent(nonce)))

        val state = Bundle()
        first.save(state)

        // Activity kept the shareIntent so PendingShare would not be clobbered.
        val recreated = PendingQuickMask(store)
        recreated.onCreate(shareIntent, state)
        assertEquals(nonce, recreated.request?.nonce)
    }

    @Test
    fun `dropping a pending quick mask revokes its nonce and clears the request`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val pending = PendingQuickMask(store)
        pending.onCreate(pendingIntent(nonce), null)

        pending.onRouted(PendingQuickMaskRoute.Drop(nonce))

        assertNull(pending.request)
        assertFalse(store.contains(nonce))
    }

    // --- router decision table ----------------------------------------------

    @Test
    fun `router holds request while locked and rejects signed-out or demo sessions`() {
        val request = PendingQuickMaskRequest(nonce = "n1", deliveryId = 1L)

        assertEquals(
            PendingQuickMaskRoute.WaitForUnlock,
            QuickMaskPendingRouter.route(request, session = Session.ACCOUNT, locked = true),
        )
        assertFalse(QuickMaskPendingRouter.consumes(PendingQuickMaskRoute.WaitForUnlock))

        assertEquals(
            PendingQuickMaskRoute.Drop("n1"),
            QuickMaskPendingRouter.route(request, session = Session.SIGNED_OUT, locked = false),
        )
        assertTrue(QuickMaskPendingRouter.consumes(PendingQuickMaskRoute.Drop("n1")))

        assertEquals(
            PendingQuickMaskRoute.Drop("n1"),
            QuickMaskPendingRouter.route(request, session = Session.DEMO, locked = false),
        )

        assertEquals(
            PendingQuickMaskRoute.Execute("n1"),
            QuickMaskPendingRouter.route(request, session = Session.ACCOUNT, locked = false),
        )
        assertTrue(QuickMaskPendingRouter.consumes(PendingQuickMaskRoute.Execute("n1")))

        assertEquals(
            PendingQuickMaskRoute.Idle,
            QuickMaskPendingRouter.route(null, session = Session.ACCOUNT, locked = false),
        )
    }

    // --- Open detail deep-link handoff --------------------------------------

    @Test
    fun `open detail PendingIntent is immutable, per-mask, and carries a verified payload`() {
        val first = createOpenDetailPendingIntent(context, "mask-1", "nonce-a")
        val second = createOpenDetailPendingIntent(context, "mask-2", "nonce-b")

        val shadowFirst = shadowOf(first)
        val shadowSecond = shadowOf(second)

        assertTrue(shadowFirst.flags and PendingIntent.FLAG_IMMUTABLE != 0)
        assertEquals(openDetailRequestCode("mask-1"), shadowFirst.requestCode)
        assertNotEquals(openDetailRequestCode("mask-1"), openDetailRequestCode("mask-2"))
        assertNotEquals(openDetailRequestCode("mask-1"), undoRequestCode("mask-1"))
        assertNotEquals(openDetailRequestCode("mask-1"), labelRequestCode("mask-1"))
        assertFalse(shadowFirst.savedIntent.filterEquals(shadowSecond.savedIntent))
        assertFalse(shadowFirst.savedIntent.filterEquals(createAppLaunchIntent(context)))

        assertEquals(
            PendingQuickMaskPayload.OpenDetail(maskId = "mask-1", nonce = "nonce-a"),
            extractPendingQuickMaskPayload(shadowFirst.savedIntent),
        )
    }

    @Test
    fun `forged or expired open-detail intents do not schedule detail navigation`() {
        val store = QuickMaskNonceStore()
        val pending = PendingQuickMask(store)

        val forged = Intent(Intent.ACTION_MAIN)
            .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.OPEN_DETAIL.wireValue)
            .putExtra(EXTRA_QUICK_MASK_ID, "mask-secret")
            .putExtra(EXTRA_QUICK_MASK_NONCE, "forged-nonce")
        pending.onCreate(forged, null)
        assertNull(pending.request)
        assertFalse(pending.onNewIntent(forged))

        val missingNonce = Intent(Intent.ACTION_MAIN)
            .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.OPEN_DETAIL.wireValue)
            .putExtra(EXTRA_QUICK_MASK_ID, "mask-secret")
        assertFalse(pending.onNewIntent(missingNonce))
        assertNull(pending.request)

        // Simulate process restart: nonce was issued in a previous process's store.
        val previousProcessNonce = QuickMaskNonceStore().issue()
        val staleIntent = createOpenDetailLaunchIntent(context, "mask-stale", previousProcessNonce)
        pending.onCreate(staleIntent, null)
        assertNull("expired in-process nonce must fall back to root list", pending.request)
    }

    @Test
    fun `open-detail handoff waits behind lock, survives rotation, and routes to email detail`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val detailIntent = createOpenDetailLaunchIntent(context, "mask-99", nonce)

        val first = PendingQuickMask(store)
        first.onCreate(detailIntent, null)
        assertEquals(PendingQuickMaskAction.OPEN_DETAIL, first.request?.action)
        assertEquals("mask-99", first.request?.maskId)

        // Held behind AppLockGate while locked.
        assertEquals(
            PendingQuickMaskRoute.WaitForUnlock,
            QuickMaskPendingRouter.route(first.request, session = Session.ACCOUNT, locked = true),
        )
        first.onRouted(PendingQuickMaskRoute.WaitForUnlock)
        assertNotNull(first.request)

        // Survives rotation before unlock.
        val state = Bundle()
        first.save(state)
        val recreated = PendingQuickMask(store)
        recreated.onCreate(Intent(Intent.ACTION_MAIN), state)
        assertEquals(PendingQuickMaskAction.OPEN_DETAIL, recreated.request?.action)
        assertEquals("mask-99", recreated.request?.maskId)
        assertEquals(nonce, recreated.request?.nonce)

        // Drops in signed-out or demo sessions.
        assertEquals(
            PendingQuickMaskRoute.Drop(nonce),
            QuickMaskPendingRouter.route(recreated.request, session = Session.SIGNED_OUT, locked = false),
        )
        assertEquals(
            PendingQuickMaskRoute.Drop(nonce),
            QuickMaskPendingRouter.route(recreated.request, session = Session.DEMO, locked = false),
        )

        // Routes to OpenDetail once unlocked in Session.ACCOUNT and consumes nonce once.
        val route = QuickMaskPendingRouter.route(recreated.request, session = Session.ACCOUNT, locked = false)
        assertEquals(PendingQuickMaskRoute.OpenDetail(maskId = "mask-99", nonce = nonce), route)
        assertTrue(QuickMaskPendingRouter.consumes(route))
        assertTrue(recreated.consumeNonce(nonce))
        assertFalse("nonce must be one-time", recreated.consumeNonce(nonce))
        recreated.onRouted(route)
        assertNull(recreated.request)
    }

    // --- Open settings deep-link handoff ------------------------------------

    @Test
    fun `open-settings intent is distinct and carries a verified payload`() {
        val settingsIntent = createOpenSettingsLaunchIntent(context, "nonce-settings")
        val plain = createAppLaunchIntent(context)
        val detail = createOpenDetailLaunchIntent(context, "mask-1", "nonce-settings")

        assertFalse(settingsIntent.filterEquals(plain))
        assertFalse(settingsIntent.filterEquals(detail))
        assertEquals(
            PendingQuickMaskPayload.OpenSettings(nonce = "nonce-settings"),
            extractPendingQuickMaskPayload(settingsIntent),
        )
    }

    @Test
    fun `forged or missing nonce open-settings intents are ignored`() {
        val store = QuickMaskNonceStore()
        val pending = PendingQuickMask(store)

        val forged = Intent(Intent.ACTION_MAIN)
            .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.OPEN_SETTINGS.wireValue)
            .putExtra(EXTRA_QUICK_MASK_NONCE, "forged-nonce")
        pending.onCreate(forged, null)
        assertNull(pending.request)
        assertFalse(pending.onNewIntent(forged))

        val missingNonce = Intent(Intent.ACTION_MAIN)
            .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.OPEN_SETTINGS.wireValue)
        assertFalse(pending.onNewIntent(missingNonce))
        assertNull(pending.request)
    }

    @Test
    fun `open-settings handoff waits behind lock, survives rotation, drops when signed out or demo, and consumes once`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val settingsIntent = createOpenSettingsLaunchIntent(context, nonce)

        val first = PendingQuickMask(store)
        first.onCreate(settingsIntent, null)
        assertEquals(PendingQuickMaskAction.OPEN_SETTINGS, first.request?.action)
        assertNull(first.request?.maskId)

        // Held behind AppLockGate while locked.
        assertEquals(
            PendingQuickMaskRoute.WaitForUnlock,
            QuickMaskPendingRouter.route(first.request, session = Session.ACCOUNT, locked = true),
        )
        first.onRouted(PendingQuickMaskRoute.WaitForUnlock)
        assertNotNull(first.request)

        // Survives rotation before unlock.
        val state = Bundle()
        first.save(state)
        val recreated = PendingQuickMask(store)
        recreated.onCreate(Intent(Intent.ACTION_MAIN), state)
        assertEquals(PendingQuickMaskAction.OPEN_SETTINGS, recreated.request?.action)
        assertEquals(nonce, recreated.request?.nonce)

        // Drops in signed-out or demo sessions.
        assertEquals(
            PendingQuickMaskRoute.Drop(nonce),
            QuickMaskPendingRouter.route(recreated.request, session = Session.SIGNED_OUT, locked = false),
        )
        assertEquals(
            PendingQuickMaskRoute.Drop(nonce),
            QuickMaskPendingRouter.route(recreated.request, session = Session.DEMO, locked = false),
        )

        // Routes to OpenSettings once unlocked in Session.ACCOUNT and consumes nonce once.
        val route = QuickMaskPendingRouter.route(recreated.request, session = Session.ACCOUNT, locked = false)
        assertEquals(PendingQuickMaskRoute.OpenSettings(nonce = nonce), route)
        assertTrue(QuickMaskPendingRouter.consumes(route))
        assertTrue(recreated.consumeNonce(nonce))
        assertFalse("nonce must be one-time", recreated.consumeNonce(nonce))
        recreated.onRouted(route)
        assertNull(recreated.request)
    }

    @Test
    fun `widget hop resolves settings intent with a fresh one-time nonce`() {
        val store = QuickMaskNonceStore()
        val hopSettings = com.fastmask.ui.widget.WidgetOpenMaskActivity.settingsIntent(context)
        val hopApp = com.fastmask.ui.widget.WidgetOpenMaskActivity.intent(context, null)
        val hopMask = com.fastmask.ui.widget.WidgetOpenMaskActivity.intent(context, "mask-7")

        assertFalse(hopSettings.filterEquals(hopApp))
        assertFalse(hopSettings.filterEquals(hopMask))

        val launched = com.fastmask.ui.widget.WidgetOpenMaskActivity.resolveLaunchIntent(context, hopSettings, store)
        val payload = extractPendingQuickMaskPayload(launched) as PendingQuickMaskPayload.OpenSettings
        assertTrue(store.contains(payload.nonce))
    }

    // --- Open custom create deep-link handoff -------------------------------

    @Test
    fun `open-create intent is distinct and carries a verified payload`() {
        val createIntent = createOpenCreateLaunchIntent(context, "nonce-create")
        val plain = createAppLaunchIntent(context)
        val quickMask = createPendingQuickMaskLaunchIntent(context, "nonce-create")
        val settings = createOpenSettingsLaunchIntent(context, "nonce-create")

        assertFalse(createIntent.filterEquals(plain))
        assertFalse(createIntent.filterEquals(quickMask))
        assertFalse(createIntent.filterEquals(settings))
        assertEquals(
            PendingQuickMaskPayload.OpenCreate(nonce = "nonce-create"),
            extractPendingQuickMaskPayload(createIntent),
        )
    }

    @Test
    fun `forged or missing nonce open-create intents are ignored`() {
        val store = QuickMaskNonceStore()
        val pending = PendingQuickMask(store)

        val forged = Intent(Intent.ACTION_MAIN)
            .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.OPEN_CREATE.wireValue)
            .putExtra(EXTRA_QUICK_MASK_NONCE, "forged-nonce")
        pending.onCreate(forged, null)
        assertNull(pending.request)
        assertFalse(pending.onNewIntent(forged))

        val missingNonce = Intent(Intent.ACTION_MAIN)
            .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.OPEN_CREATE.wireValue)
        assertFalse(pending.onNewIntent(missingNonce))
        assertNull(pending.request)
    }

    @Test
    fun `open-create handoff waits behind lock, survives rotation before unlock, drops when signed out or demo, and does not replay after consumption`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val createIntent = createOpenCreateLaunchIntent(context, nonce)

        val first = PendingQuickMask(store)
        first.onCreate(createIntent, null)
        assertEquals(PendingQuickMaskAction.OPEN_CREATE, first.request?.action)
        assertNull(first.request?.maskId)

        // Held behind AppLockGate while locked.
        assertEquals(
            PendingQuickMaskRoute.WaitForUnlock,
            QuickMaskPendingRouter.route(first.request, session = Session.ACCOUNT, locked = true),
        )
        first.onRouted(PendingQuickMaskRoute.WaitForUnlock)
        assertNotNull(first.request)

        // Survives rotation before unlock.
        val beforeUnlockState = Bundle()
        first.save(beforeUnlockState)
        val recreatedBeforeUnlock = PendingQuickMask(store)
        recreatedBeforeUnlock.onCreate(Intent(Intent.ACTION_MAIN), beforeUnlockState)
        assertEquals(PendingQuickMaskAction.OPEN_CREATE, recreatedBeforeUnlock.request?.action)
        assertEquals(nonce, recreatedBeforeUnlock.request?.nonce)

        // Drops in signed-out or demo sessions.
        assertEquals(
            PendingQuickMaskRoute.Drop(nonce),
            QuickMaskPendingRouter.route(recreatedBeforeUnlock.request, session = Session.SIGNED_OUT, locked = false),
        )
        assertEquals(
            PendingQuickMaskRoute.Drop(nonce),
            QuickMaskPendingRouter.route(recreatedBeforeUnlock.request, session = Session.DEMO, locked = false),
        )

        // Routes to OpenCreate once unlocked in Session.ACCOUNT and consumes nonce once.
        val route = QuickMaskPendingRouter.route(recreatedBeforeUnlock.request, session = Session.ACCOUNT, locked = false)
        assertEquals(PendingQuickMaskRoute.OpenCreate(nonce = nonce), route)
        assertTrue(QuickMaskPendingRouter.consumes(route))
        assertTrue(recreatedBeforeUnlock.consumeNonce(nonce))
        assertFalse("nonce must be one-time", recreatedBeforeUnlock.consumeNonce(nonce))
        recreatedBeforeUnlock.onRouted(route)
        assertNull(recreatedBeforeUnlock.request)

        // Rotating after navigation does not replay a duplicate create screen.
        val afterConsumeState = Bundle()
        recreatedBeforeUnlock.save(afterConsumeState)
        val recreatedAfterConsume = PendingQuickMask(store)
        recreatedAfterConsume.onCreate(createIntent, afterConsumeState)
        assertNull(recreatedAfterConsume.request)
    }

    @Test
    fun `widget hop resolves createMaskIntent with a fresh one-time nonce`() {
        val store = QuickMaskNonceStore()
        val hopCreate = com.fastmask.ui.widget.WidgetOpenMaskActivity.createMaskIntent(context)
        val hopSettings = com.fastmask.ui.widget.WidgetOpenMaskActivity.settingsIntent(context)
        val hopApp = com.fastmask.ui.widget.WidgetOpenMaskActivity.intent(context, null)
        val hopMask = com.fastmask.ui.widget.WidgetOpenMaskActivity.intent(context, "mask-7")

        assertFalse(hopCreate.filterEquals(hopSettings))
        assertFalse(hopCreate.filterEquals(hopApp))
        assertFalse(hopCreate.filterEquals(hopMask))

        val launched = com.fastmask.ui.widget.WidgetOpenMaskActivity.resolveLaunchIntent(context, hopCreate, store)
        val payload = extractPendingQuickMaskPayload(launched) as PendingQuickMaskPayload.OpenCreate
        assertTrue(store.contains(payload.nonce))
    }

    // --- Open sign-in handoff -----------------------------------------------

    @Test
    fun `open-sign-in intent and PendingIntent are immutable, distinct, and carry a verified payload`() {
        val signInIntent = createOpenSignInLaunchIntent(context, "nonce-sign-in")
        val plain = createAppLaunchIntent(context)
        val settings = createOpenSettingsLaunchIntent(context, "nonce-sign-in")
        val detail = createOpenDetailLaunchIntent(context, "mask-1", "nonce-sign-in")

        assertFalse(signInIntent.filterEquals(plain))
        assertFalse(signInIntent.filterEquals(settings))
        assertFalse(signInIntent.filterEquals(detail))
        assertEquals(
            PendingQuickMaskPayload.OpenSignIn(nonce = "nonce-sign-in"),
            extractPendingQuickMaskPayload(signInIntent),
        )

        val pi = createOpenSignInPendingIntent(context, QuickMaskSlot.FAILURE, "nonce-sign-in")
        val shadowPi = shadowOf(pi)
        assertTrue(shadowPi.flags and PendingIntent.FLAG_IMMUTABLE != 0)
        assertTrue(shadowPi.flags and PendingIntent.FLAG_UPDATE_CURRENT != 0)
        assertEquals(QuickMaskSlot.FAILURE.openRequestCode, shadowPi.requestCode)
        assertEquals(
            PendingQuickMaskPayload.OpenSignIn(nonce = "nonce-sign-in"),
            extractPendingQuickMaskPayload(shadowPi.savedIntent),
        )
    }

    @Test
    fun `forged or missing nonce open-sign-in intents are ignored`() {
        val store = QuickMaskNonceStore()
        val pending = PendingQuickMask(store)

        val forged = Intent(Intent.ACTION_MAIN)
            .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.OPEN_SIGN_IN.wireValue)
            .putExtra(EXTRA_QUICK_MASK_NONCE, "forged-nonce")
        pending.onCreate(forged, null)
        assertNull(pending.request)
        assertFalse(pending.onNewIntent(forged))

        val missingNonce = Intent(Intent.ACTION_MAIN)
            .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.OPEN_SIGN_IN.wireValue)
        assertFalse(pending.onNewIntent(missingNonce))
        assertNull(pending.request)
    }

    @Test
    fun `open-sign-in handoff waits behind lock, survives rotation, routes across all sessions, and consumes once`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val signInIntent = createOpenSignInLaunchIntent(context, nonce)

        val first = PendingQuickMask(store)
        first.onCreate(signInIntent, null)
        assertEquals(PendingQuickMaskAction.OPEN_SIGN_IN, first.request?.action)
        assertNull(first.request?.maskId)

        // Held behind AppLockGate while locked across sessions.
        assertEquals(
            PendingQuickMaskRoute.WaitForUnlock,
            QuickMaskPendingRouter.route(first.request, session = Session.ACCOUNT, locked = true),
        )
        assertEquals(
            PendingQuickMaskRoute.WaitForUnlock,
            QuickMaskPendingRouter.route(first.request, session = Session.DEMO, locked = true),
        )
        first.onRouted(PendingQuickMaskRoute.WaitForUnlock)
        assertNotNull(first.request)

        // Survives rotation before unlock.
        val state = Bundle()
        first.save(state)
        val recreated = PendingQuickMask(store)
        recreated.onCreate(Intent(Intent.ACTION_MAIN), state)
        assertEquals(PendingQuickMaskAction.OPEN_SIGN_IN, recreated.request?.action)
        assertEquals(nonce, recreated.request?.nonce)

        // Routes to OpenSignIn across DEMO, ACCOUNT, and SIGNED_OUT once unlocked.
        for (session in listOf(Session.DEMO, Session.ACCOUNT, Session.SIGNED_OUT)) {
            val route = QuickMaskPendingRouter.route(recreated.request, session = session, locked = false)
            assertEquals("Expected OpenSignIn for $session", PendingQuickMaskRoute.OpenSignIn(nonce = nonce), route)
            assertTrue(QuickMaskPendingRouter.consumes(route))
        }

        // Consumes nonce once and clears pending request.
        val route = QuickMaskPendingRouter.route(recreated.request, session = Session.DEMO, locked = false)
        assertTrue(recreated.consumeNonce(nonce))
        assertFalse("nonce must be one-time", recreated.consumeNonce(nonce))
        recreated.onRouted(route)
        assertNull(recreated.request)
    }

    @Test
    fun `widget hop resolves sign-in intent with a fresh one-time nonce`() {
        val store = QuickMaskNonceStore()
        val hopSignIn = com.fastmask.ui.widget.WidgetOpenMaskActivity.signInIntent(context)
        val hopSettings = com.fastmask.ui.widget.WidgetOpenMaskActivity.settingsIntent(context)
        val hopApp = com.fastmask.ui.widget.WidgetOpenMaskActivity.intent(context, null)
        val hopMask = com.fastmask.ui.widget.WidgetOpenMaskActivity.intent(context, "mask-7")

        assertFalse(hopSignIn.filterEquals(hopApp))
        assertFalse(hopSignIn.filterEquals(hopSettings))
        assertFalse(hopSignIn.filterEquals(hopMask))

        val launched = com.fastmask.ui.widget.WidgetOpenMaskActivity.resolveLaunchIntent(context, hopSignIn, store)
        val payload = extractPendingQuickMaskPayload(launched) as PendingQuickMaskPayload.OpenSignIn
        assertTrue(store.contains(payload.nonce))
    }
}
