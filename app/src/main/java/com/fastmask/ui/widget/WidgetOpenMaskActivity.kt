package com.fastmask.ui.widget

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
import com.fastmask.quickmask.createReauthenticateLaunchIntent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Invisible, unexported hop from the widget into the app, a row's detail screen, or sign-in.
 * The one-time nonce is issued at tap time from the store [com.fastmask.MainActivity] validates
 * against, and an activity started by the tap may start the next one (a broadcast callback may not reliably).
 */
@AndroidEntryPoint
class WidgetOpenMaskActivity : ComponentActivity() {

    @Inject
    lateinit var nonceStore: QuickMaskNonceStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val openSignIn = intent?.getBooleanExtra(EXTRA_WIDGET_SIGN_IN, false) == true
        val maskId = intent?.getStringExtra(EXTRA_QUICK_MASK_ID)?.takeIf { it.isNotBlank() }
        val next = when {
            openSignIn -> createReauthenticateLaunchIntent(this, nonceStore.issue())
            maskId == null -> createAppLaunchIntent(this)
            else -> createOpenDetailLaunchIntent(this, maskId, nonceStore.issue())
        }
        openExternalIntent(this, next)
        finish()
    }

    internal companion object {
        private const val EXTRA_WIDGET_SIGN_IN = "widget_sign_in"

        /** The data URI keeps one row's intent distinct from another's. */
        fun intent(context: Context, maskId: String?): Intent =
            Intent(context, WidgetOpenMaskActivity::class.java)
                .setData(Uri.Builder().scheme("fastmask").authority("widget-mask").appendPath(maskId.orEmpty()).build())
                .putExtra(EXTRA_QUICK_MASK_ID, maskId)

        fun signInIntent(context: Context): Intent =
            Intent(context, WidgetOpenMaskActivity::class.java)
                .setData(Uri.Builder().scheme("fastmask").authority("widget-sign-in").build())
                .putExtra(EXTRA_WIDGET_SIGN_IN, true)
    }
}
