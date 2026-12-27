package com.fastmask.search

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.fastmask.core.platform.openExternalIntent
import com.fastmask.quickmask.EXTRA_QUICK_MASK_ID
import com.fastmask.quickmask.QuickMaskNonceStore
import com.fastmask.quickmask.createAppLaunchIntent
import com.fastmask.quickmask.createOpenDetailLaunchIntent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Invisible, unexported hop from system search results and dynamic shortcuts into
 * [com.fastmask.MainActivity]'s mask detail screen. Issues a one-time nonce from
 * [QuickMaskNonceStore] at tap time so external apps cannot forge mask-detail launches,
 * and lets [com.fastmask.MainActivity] enforce biometric unlock when App Lock is active.
 */
@AndroidEntryPoint
class SearchOpenMaskActivity : ComponentActivity() {

    @Inject
    lateinit var nonceStore: QuickMaskNonceStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val next = resolveLaunchIntent(this, intent, nonceStore)
        openExternalIntent(this, next)
        finish()
    }

    internal companion object {
        internal fun resolveLaunchIntent(
            context: Context,
            incoming: Intent?,
            nonceStore: QuickMaskNonceStore,
        ): Intent {
            val maskId = incoming?.getStringExtra(EXTRA_QUICK_MASK_ID)?.takeIf { it.isNotBlank() }
            return if (maskId == null) {
                createAppLaunchIntent(context)
            } else {
                createOpenDetailLaunchIntent(context, maskId, nonceStore.issue())
            }
        }

        /** Dynamic shortcuts require a non-null action and distinct data URI per mask. */
        fun intent(context: Context, maskId: String): Intent =
            Intent(Intent.ACTION_VIEW, null, context, SearchOpenMaskActivity::class.java)
                .setData(
                    Uri.Builder()
                        .scheme("fastmask")
                        .authority("search-mask")
                        .appendPath(maskId)
                        .build(),
                )
                .putExtra(EXTRA_QUICK_MASK_ID, maskId)
    }
}
