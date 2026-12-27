package com.fastmask.search

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.fastmask.MainActivity
import com.fastmask.quickmask.PendingQuickMaskPayload
import com.fastmask.quickmask.QuickMaskNonceStore
import com.fastmask.quickmask.extractPendingQuickMaskPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SearchOpenMaskActivityTest {

    @Test
    fun `resolveLaunchIntent issues one-time nonce and targets MainActivity open detail`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val nonceStore = QuickMaskNonceStore()
        val incoming = SearchOpenMaskActivity.intent(context, "mask-42")

        assertEquals(Intent.ACTION_VIEW, incoming.action)
        assertEquals("fastmask://search-mask/mask-42", incoming.dataString)

        val resolved = SearchOpenMaskActivity.resolveLaunchIntent(context, incoming, nonceStore)
        assertEquals(MainActivity::class.java.name, resolved.component?.className)

        val payload = extractPendingQuickMaskPayload(resolved) as? PendingQuickMaskPayload.OpenDetail
        assertNotNull(payload)
        assertEquals("mask-42", payload?.maskId)
        assertTrue(nonceStore.consume(payload!!.nonce))
    }

    @Test
    fun `resolveLaunchIntent falls back to root app launch when mask id is blank`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val nonceStore = QuickMaskNonceStore()
        val incoming = Intent(context, SearchOpenMaskActivity::class.java)

        val resolved = SearchOpenMaskActivity.resolveLaunchIntent(context, incoming, nonceStore)
        assertEquals(MainActivity::class.java.name, resolved.component?.className)
        assertNull(extractPendingQuickMaskPayload(resolved))
    }
}
