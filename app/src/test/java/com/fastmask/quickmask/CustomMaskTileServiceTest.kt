package com.fastmask.quickmask

import android.app.Application
import android.app.PendingIntent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CustomMaskTileServiceTest {

    @Test
    fun `CustomMaskTileService builds an immutable OPEN_CREATE PendingIntent with a valid nonce`() {
        val store = QuickMaskNonceStore()
        val service = Robolectric.buildService(CustomMaskTileService::class.java).get()
        service.nonceStore = store

        val wrapper = service.buildLaunchWrapper()
        assertFalse("PendingIntentActivityWrapper must be immutable", wrapper.isMutable)
        assertEquals(QuickMaskSlot.CUSTOM_TILE_HAND_OFF.openRequestCode, wrapper.requestCode)
        assertNotEquals(QuickMaskSlot.TILE_HAND_OFF.openRequestCode, wrapper.requestCode)

        val pendingIntent = requireNotNull(wrapper.pendingIntent)
        val shadowPi = shadowOf(pendingIntent)
        assertTrue(shadowPi.flags and PendingIntent.FLAG_IMMUTABLE != 0)
        assertTrue(shadowPi.flags and PendingIntent.FLAG_UPDATE_CURRENT != 0)

        val payload = extractPendingQuickMaskPayload(shadowPi.savedIntent) as PendingQuickMaskPayload.OpenCreate
        assertTrue("Tile handoff nonce must be registered in QuickMaskNonceStore", store.contains(payload.nonce))
    }

    @Test
    fun `QuickMaskSlot ids and request codes are unique across all slots`() {
        val notificationIds = QuickMaskSlot.all.map { it.notificationId }
        assertEquals(notificationIds.size, notificationIds.toSet().size)

        val requestCodes = QuickMaskSlot.all
            .filterIsInstance<QuickMaskSlot.OpensApp>()
            .map { it.openRequestCode }
        assertEquals(requestCodes.size, requestCodes.toSet().size)
    }
}
