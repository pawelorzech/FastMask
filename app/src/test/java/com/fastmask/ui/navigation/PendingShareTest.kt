package com.fastmask.ui.navigation

import android.content.Intent
import android.os.Bundle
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
    private fun shareIntent(text: String = "https://github.com") = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)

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
        pending.onRouted(
            com.fastmask.domain.share.ShareRoute
                .OpenCreate(null),
        )
        val state = Bundle()
        pending.save(state)

        val recreated = PendingShare()
        recreated.onCreate(shareIntent(), state)

        assertNull(recreated.request)
    }
}
