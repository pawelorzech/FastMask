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
import com.fastmask.quickmask.createOpenCreateLaunchIntent
import com.fastmask.quickmask.createOpenDetailLaunchIntent
import com.fastmask.quickmask.createOpenSettingsLaunchIntent
import com.fastmask.quickmask.createOpenSignInLaunchIntent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Invisible, unexported hop from the widget into the app, custom mask creation, Settings, sign-in,
 * or a row's detail screen. The one-time nonce is issued at tap time from the store
 * [com.fastmask.MainActivity] validates against, and an activity started by the tap may start the
 * next one (a broadcast callback may not reliably).
 */
@AndroidEntryPoint
class WidgetOpenMaskActivity : ComponentActivity() {

    @Inject
    lateinit var nonceStore: QuickMaskNonceStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val next = resolveLaunchIntent(this, intent, nonceStore)
        openExternalIntent(this, next)
        finish()
    }

    internal companion object {
        private const val EXTRA_OPEN_SETTINGS = "open_settings"
        private const val EXTRA_OPEN_CREATE = "open_create"
        private const val EXTRA_OPEN_SIGN_IN = "open_sign_in"

        internal fun resolveLaunchIntent(
            context: Context,
            incoming: Intent?,
            nonceStore: QuickMaskNonceStore,
        ): Intent {
            if (incoming?.getBooleanExtra(EXTRA_OPEN_CREATE, false) == true) {
                return createOpenCreateLaunchIntent(context, nonceStore.issue())
            }
            if (incoming?.getBooleanExtra(EXTRA_OPEN_SETTINGS, false) == true) {
                return createOpenSettingsLaunchIntent(context, nonceStore.issue())
            }
            if (incoming?.getBooleanExtra(EXTRA_OPEN_SIGN_IN, false) == true) {
                return createOpenSignInLaunchIntent(context, nonceStore.issue())
            }
            val maskId = incoming?.getStringExtra(EXTRA_QUICK_MASK_ID)?.takeIf { it.isNotBlank() }
            return if (maskId == null) {
                createAppLaunchIntent(context)
            } else {
                createOpenDetailLaunchIntent(context, maskId, nonceStore.issue())
            }
        }

        /** The data URI keeps one row's intent distinct from another's. */
        fun intent(context: Context, maskId: String?): Intent =
            Intent(context, WidgetOpenMaskActivity::class.java)
                .setData(Uri.Builder().scheme("fastmask").authority("widget-mask").appendPath(maskId.orEmpty()).build())
                .putExtra(EXTRA_QUICK_MASK_ID, maskId)

        /** Distinct hop intent that issues a one-time nonce to open FastMask Settings. */
        fun settingsIntent(context: Context): Intent =
            Intent(context, WidgetOpenMaskActivity::class.java)
                .setData(Uri.Builder().scheme("fastmask").authority("widget-settings").build())
                .putExtra(EXTRA_OPEN_SETTINGS, true)

        /** Distinct hop intent that issues a one-time nonce to open the expanded custom mask form. */
        fun createMaskIntent(context: Context): Intent =
            Intent(context, WidgetOpenMaskActivity::class.java)
                .setData(Uri.Builder().scheme("fastmask").authority("widget-create").build())
                .putExtra(EXTRA_OPEN_CREATE, true)

        /** Distinct hop intent that issues a one-time nonce to open modal sign-in. */
        fun signInIntent(context: Context): Intent =
            Intent(context, WidgetOpenMaskActivity::class.java)
                .setData(Uri.Builder().scheme("fastmask").authority("widget-sign-in").build())
                .putExtra(EXTRA_OPEN_SIGN_IN, true)
    }
}
