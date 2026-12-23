package com.fastmask.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.fastmask.domain.model.Session
import com.fastmask.quickmask.PendingQuickMask
import com.fastmask.quickmask.PendingQuickMaskRoute
import com.fastmask.quickmask.QuickMaskPendingRouter

/**
 * Must be composed only inside the unlocked branch of [com.fastmask.MainActivity]'s
 * `AnimatedContent` so pending Quick Mask requests wait behind [com.fastmask.ui.lock.AppLockGate].
 */
@Composable
fun RoutePendingQuickMask(
    pending: PendingQuickMask,
    session: Session,
    locked: Boolean,
    onResume: (String) -> Boolean,
    onOpenCreate: () -> Unit = {},
    onOpenDetail: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSignIn: () -> Unit = {},
    onReauthenticate: () -> Unit = {},
) {
    val request by pending.requestFlow.collectAsState()
    LaunchedEffect(request, session, locked) {
        val route = QuickMaskPendingRouter.route(
            request = request,
            session = session,
            locked = locked,
        )
        when (route) {
            is PendingQuickMaskRoute.Execute -> onResume(route.nonce)
            is PendingQuickMaskRoute.OpenCreate -> {
                if (pending.consumeNonce(route.nonce)) {
                    onOpenCreate()
                }
            }
            is PendingQuickMaskRoute.OpenDetail -> {
                if (pending.consumeNonce(route.nonce)) {
                    onOpenDetail(route.maskId)
                }
            }
            is PendingQuickMaskRoute.Reauthenticate -> {
                if (pending.consumeNonce(route.nonce)) {
                    onReauthenticate()
                }
            }
            is PendingQuickMaskRoute.OpenSettings -> {
                if (pending.consumeNonce(route.nonce)) {
                    onOpenSettings()
                }
            }
            is PendingQuickMaskRoute.OpenSignIn -> {
                if (pending.consumeNonce(route.nonce)) {
                    onOpenSignIn()
                }
            }
            is PendingQuickMaskRoute.Drop,
            PendingQuickMaskRoute.WaitForUnlock,
            PendingQuickMaskRoute.Idle -> Unit
        }
        pending.onRouted(route)
    }
}
