package com.fastmask.quickmask

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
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

    private fun pendingIntent(nonce: String): Intent = createPendingQuickMaskLaunchIntent(context, nonce)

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

    // --- intent & PendingIntent contracts -----------------------------------

    @Test
    fun `pending quick mask PendingIntent is immutable and distinct from plain app handoffs`() {
        val plain = createAppLaunchIntent(context)
        val pending = createPendingQuickMaskLaunchIntent(context, "nonce-1")

        assertFalse(
            "pending quick mask intent must not filterEqual a plain launch intent",
            plain.filterEquals(pending),
        )
        assertNull(extractPendingQuickMaskNonce(plain))
        assertEquals("nonce-1", extractPendingQuickMaskNonce(pending))

        val pendingPi =
            createPendingQuickMaskPendingIntent(
                context,
                QuickMaskSlot.TILE_HAND_OFF,
                "nonce-1",
            )
        val shadowPi = shadowOf(pendingPi)
        assertTrue(
            "PendingIntent must keep FLAG_IMMUTABLE",
            shadowPi.flags and PendingIntent.FLAG_IMMUTABLE != 0,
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

        val forgedWithFakeNonce =
            Intent(Intent.ACTION_MAIN)
                .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.CREATE_MASK.wireValue)
                .putExtra(EXTRA_QUICK_MASK_NONCE, "forged-nonce")
        pending.onCreate(forgedWithFakeNonce, null)
        assertNull(pending.request)

        val forgedWithoutNonce =
            Intent(Intent.ACTION_MAIN)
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
        val forged =
            Intent(Intent.ACTION_MAIN)
                .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.CREATE_MASK.wireValue)
                .putExtra(EXTRA_QUICK_MASK_NONCE, "forged")
        assertFalse(pending.onNewIntent(forged))
        assertEquals(held, pending.request)
    }

    @Test
    fun `pending quick mask survives rotation via saved state even when activity intent is a share`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val shareIntent =
            Intent(Intent.ACTION_SEND)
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
}
