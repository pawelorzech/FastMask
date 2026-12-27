package com.fastmask.ui.navigation

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.navigation.NavController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.share.ShareInbox
import com.fastmask.domain.share.ShareIntentPolicy
import com.fastmask.domain.share.ShareRequest
import com.fastmask.domain.share.ShareRoute
import com.fastmask.domain.share.ShareRouter
import com.fastmask.domain.share.SharedLinkParser
import com.fastmask.quickmask.QuickMaskProcessSession
import com.fastmask.ui.routes.NavRoutes
import kotlinx.coroutines.delay

/**
 * Text delivered into the app (`ACTION_SEND` or read-only `ACTION_PROCESS_TEXT`)
 * that has not been routed yet. A rotation re-runs onCreate with the same intent,
 * so whether the launch intent's share was already routed is kept in the instance
 * state, or every rotation would reopen a screen the user had filled in or dismissed.
 */
class PendingShare(
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val signedOutHoldTimeoutMs: Long = ShareRouter.DEFAULT_SIGNED_OUT_HOLD_TIMEOUT_MS,
    private val processNonce: String = QuickMaskProcessSession.nonce,
) {
    var request by mutableStateOf<ShareRequest?>(null)
        private set

    var holdExpiresAtMs by mutableStateOf<Long?>(null)
        private set

    private var consumed = false
    private val inbox = ShareInbox()

    fun onCreate(intent: Intent?, savedInstanceState: Bundle?) {
        consumed = savedInstanceState?.getBoolean(KEY_CONSUMED) ?: false
        val sameProcess = savedInstanceState?.getString(KEY_PROCESS_NONCE) == processNonce
        val savedDeadline = if (sameProcess && savedInstanceState?.containsKey(KEY_HOLD_EXPIRES_AT_MS) == true) {
            savedInstanceState.getLong(KEY_HOLD_EXPIRES_AT_MS)
        } else {
            null
        }
        if (consumed) {
            request = null
            holdExpiresAtMs = null
            return
        }
        val incoming = fromIntent(intent)
        if (incoming == null) {
            request = null
            holdExpiresAtMs = null
            return
        }
        if (savedDeadline != null && clock() >= savedDeadline) {
            consumed = true
            request = null
            holdExpiresAtMs = null
            return
        }
        request = incoming
        holdExpiresAtMs = savedDeadline
    }

    /** True when [intent] carried a share and replaced the pending one. */
    fun onNewIntent(intent: Intent): Boolean {
        val share = fromIntent(intent) ?: return false
        consumed = false
        holdExpiresAtMs = null
        request = share
        return true
    }

    fun save(outState: Bundle) {
        outState.putBoolean(KEY_CONSUMED, consumed)
        outState.putString(KEY_PROCESS_NONCE, processNonce)
        val deadline = holdExpiresAtMs
        if (deadline != null) {
            outState.putLong(KEY_HOLD_EXPIRES_AT_MS, deadline)
        } else {
            outState.remove(KEY_HOLD_EXPIRES_AT_MS)
        }
    }

    fun isExpired(): Boolean {
        val deadline = holdExpiresAtMs ?: return false
        return clock() >= deadline
    }

    fun remainingHoldMs(): Long? {
        val deadline = holdExpiresAtMs ?: return null
        return (deadline - clock()).coerceAtLeast(0L)
    }

    fun expireIfNeeded(): Boolean {
        if (!isExpired()) return false
        clearAndConsume()
        return true
    }

    fun dismiss() {
        clearAndConsume()
    }

    fun clearOnSignOut() {
        if (request != null || holdExpiresAtMs != null) {
            clearAndConsume()
        }
    }

    internal fun onRouted(route: ShareRoute) {
        when (route) {
            ShareRoute.WaitForSignIn -> {
                if (request != null && holdExpiresAtMs == null) {
                    holdExpiresAtMs = clock() + signedOutHoldTimeoutMs
                }
            }
            else -> {
                if (ShareRouter.consumes(route)) {
                    clearAndConsume()
                }
            }
        }
    }

    private fun clearAndConsume() {
        consumed = true
        request = null
        holdExpiresAtMs = null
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
        const val KEY_HOLD_EXPIRES_AT_MS = "fastmask_share_hold_expires_at_ms"
        const val KEY_PROCESS_NONCE = "fastmask_share_process_nonce"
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
    val currentUseWorkspace by rememberUpdatedState(useWorkspace)
    val currentLoadCachedMasks by rememberUpdatedState(loadCachedMasks)
    val currentRefreshMasks by rememberUpdatedState(refreshMasks)
    var wasSignedIn by remember { mutableStateOf(signedIn) }

    LaunchedEffect(signedIn) {
        if (wasSignedIn && !signedIn) {
            pending.clearOnSignOut()
        }
        wasSignedIn = signedIn
    }

    LaunchedEffect(pending.request, pending.holdExpiresAtMs, signedIn, locked) {
        if (signedIn || locked || pending.request == null) return@LaunchedEffect
        val remaining = pending.remainingHoldMs() ?: return@LaunchedEffect
        if (remaining > 0L) {
            delay(remaining)
        }
        pending.expireIfNeeded()
    }

    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = currentBackStackEntry?.destination?.route
    val awaitingPostLoginNavigation =
        signedIn &&
            pending.holdExpiresAtMs != null &&
            (currentRoute == NavRoutes.LOGIN || currentRoute == NavRoutes.WELCOME)

    LaunchedEffect(pending.request, signedIn, locked, awaitingPostLoginNavigation) {
        if (awaitingPostLoginNavigation) return@LaunchedEffect
        val route = ShareRouter.resolve(
            request = pending.request,
            signedIn = signedIn,
            locked = locked,
            loadCachedMasks = { currentLoadCachedMasks() },
            refreshMasks = { currentRefreshMasks() },
            expired = pending.isExpired(),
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
            ShareRoute.WaitForSignIn -> {
                if (currentRoute == NavRoutes.WELCOME) {
                    navController.navigate(NavRoutes.login(modal = false)) {
                        launchSingleTop = true
                    }
                }
            }
            ShareRoute.WaitForUnlock -> Unit
            ShareRoute.Expired -> Unit
            ShareRoute.Idle -> Unit
        }
        pending.onRouted(route)
    }
}
