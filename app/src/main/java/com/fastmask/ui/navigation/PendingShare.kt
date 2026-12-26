package com.fastmask.ui.navigation

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavController
import com.fastmask.R
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.share.ShareInbox
import com.fastmask.domain.share.ShareIntentPolicy
import com.fastmask.domain.share.ShareRequest
import com.fastmask.domain.share.ShareRoute
import com.fastmask.domain.share.ShareRouter
import com.fastmask.domain.share.SharedLinkParser

/**
 * Text delivered into the app (`ACTION_SEND` or read-only `ACTION_PROCESS_TEXT`)
 * that has not been routed yet. A rotation re-runs onCreate with the same intent,
 * so whether the launch intent's share was already routed is kept in the instance
 * state, or every rotation would reopen a screen the user had filled in or dismissed.
 */
class PendingShare {
    var request by mutableStateOf<ShareRequest?>(null)
        private set

    private var consumed = false
    private val inbox = ShareInbox()

    fun onCreate(intent: Intent?, savedInstanceState: Bundle?) {
        consumed = savedInstanceState?.getBoolean(KEY_CONSUMED) ?: false
        request = if (consumed) null else fromIntent(intent)
    }

    /** True when [intent] carried a share and replaced the pending one. */
    fun onNewIntent(intent: Intent): Boolean {
        val share = fromIntent(intent) ?: return false
        consumed = false
        request = share
        return true
    }

    fun save(outState: Bundle) {
        outState.putBoolean(KEY_CONSUMED, consumed)
    }

    internal fun onRouted(route: ShareRoute) {
        if (ShareRouter.consumes(route)) {
            consumed = true
            request = null
        }
    }

    private fun fromIntent(intent: Intent?): ShareRequest? {
        val action = intent?.action
        val isSend = action == Intent.ACTION_SEND
        val isProcessText = action == Intent.ACTION_PROCESS_TEXT
        // getCharSequenceExtra, not getStringExtra: EXTRA_TEXT and EXTRA_PROCESS_TEXT
        // are CharSequence extras and a Spanned from the sending app makes
        // getStringExtra return null.
        val text: CharSequence? = when {
            isSend -> intent?.getCharSequenceExtra(Intent.EXTRA_TEXT)
            isProcessText -> intent?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)
            else -> null
        }
        val sharedText: String = ShareIntentPolicy.sharedText(
            isSend = isSend,
            type = intent?.type,
            text = text,
            isProcessText = isProcessText,
        ) ?: return null
        return inbox.offer(
            prefill = SharedLinkParser.parse(sharedText),
            rawText = sharedText,
        )
    }

    private companion object {
        const val KEY_CONSUMED = "fastmask_share_consumed"
    }
}

/** Must be composed only behind the app lock: a share waits there and must never become a way past it. */
@Composable
fun RoutePendingShare(
    pending: PendingShare,
    signedIn: Boolean,
    locked: Boolean,
    navController: NavController,
    useWorkspace: Boolean = false,
    loadCachedMasks: suspend () -> List<MaskedEmail> = { emptyList() },
    refreshMasks: suspend () -> Result<List<MaskedEmail>> = { Result.success(emptyList()) },
) {
    val context = LocalContext.current
    val currentUseWorkspace by rememberUpdatedState(useWorkspace)
    val currentLoadCachedMasks by rememberUpdatedState(loadCachedMasks)
    val currentRefreshMasks by rememberUpdatedState(refreshMasks)
    LaunchedEffect(pending.request, signedIn, locked) {
        val route = ShareRouter.resolve(
            request = pending.request,
            signedIn = signedIn,
            locked = locked,
            loadCachedMasks = { currentLoadCachedMasks() },
            refreshMasks = { currentRefreshMasks() },
        )
        when (route) {
            is ShareRoute.OpenCreate ->
                navController.openMaskCreate(
                    prefill = route.prefill,
                    useWorkspace = currentUseWorkspace,
                )
            is ShareRoute.OpenDetail ->
                navController.openMaskDetail(
                    maskId = route.emailId,
                    useWorkspace = currentUseWorkspace,
                )
            // Dropped, but never in silence: replaying the text after an external
            // sign-in round trip would be a surprise nobody can connect to anything
            // they did. A Toast because there is no SnackbarHost above the NavHost.
            ShareRoute.RejectSignedOut ->
                Toast.makeText(context, R.string.share_requires_sign_in, Toast.LENGTH_LONG).show()
            ShareRoute.WaitForUnlock -> Unit
            ShareRoute.Idle -> Unit
        }
        pending.onRouted(route)
    }
}
