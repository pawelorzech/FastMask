package com.fastmask.quickmask

import android.content.Intent
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fastmask.domain.model.Session
import java.util.concurrent.atomic.AtomicLong

/**
 * One verified pending Quick Mask handoff waiting behind [com.fastmask.ui.lock.AppLockGate].
 *
 * [deliveryId] makes each delivery structurally distinct so Compose's `mutableStateOf`
 * always re-triggers [RoutePendingQuickMask] when a new handoff arrives.
 */
internal data class PendingQuickMaskRequest(
    val nonce: String,
    val deliveryId: Long,
)

/**
 * Explicit routing outcomes for a [PendingQuickMaskRequest].
 */
internal sealed interface PendingQuickMaskRoute {
    data class Execute(
        val nonce: String,
    ) : PendingQuickMaskRoute

    /** Held behind the biometric gate until [com.fastmask.ui.lock.AppLockGate] unlocks. */
    data object WaitForUnlock : PendingQuickMaskRoute

    /** Session is signed out or in demo mode — clear and ignore without creating a mask. */
    data class Drop(
        val nonce: String,
    ) : PendingQuickMaskRoute

    data object Idle : PendingQuickMaskRoute
}

internal object QuickMaskPendingRouter {
    fun route(
        request: PendingQuickMaskRequest?,
        session: Session,
        locked: Boolean,
    ): PendingQuickMaskRoute =
        when {
            request == null -> PendingQuickMaskRoute.Idle
            locked -> PendingQuickMaskRoute.WaitForUnlock
            session != Session.ACCOUNT -> PendingQuickMaskRoute.Drop(request.nonce)
            else -> PendingQuickMaskRoute.Execute(request.nonce)
        }

    fun consumes(route: PendingQuickMaskRoute): Boolean =
        when (route) {
            is PendingQuickMaskRoute.Execute -> true
            PendingQuickMaskRoute.WaitForUnlock -> false
            is PendingQuickMaskRoute.Drop -> true
            PendingQuickMaskRoute.Idle -> true
        }
}

/**
 * Tracks a pending Quick Mask handoff across `onCreate`, `onNewIntent`, and
 * `onSaveInstanceState`, modeled on [com.fastmask.ui.navigation.PendingShare].
 *
 * A rotation before unlock preserves the pending request; a rotation after
 * consumption (or a crafted external intent without a valid in-process nonce)
 * never replays or forges mask creation.
 */
class PendingQuickMask internal constructor(
    private val nonceStore: QuickMaskNonceStore,
) {
    constructor() : this(QuickMaskHandoffNonces)

    internal var request by mutableStateOf<PendingQuickMaskRequest?>(null)
        private set

    private var consumed = false
    private val nextDeliveryId = AtomicLong(0)

    fun onCreate(
        intent: Intent?,
        savedInstanceState: Bundle?,
    ) {
        consumed = savedInstanceState?.getBoolean(KEY_CONSUMED) ?: false
        if (consumed) {
            request = null
            return
        }
        val restoredNonce = savedInstanceState?.getString(KEY_PENDING_NONCE)
        val nonce =
            when {
                nonceStore.contains(restoredNonce) -> restoredNonce
                else -> validNonceFromIntent(intent)
            }
        request = nonce?.let { offer(it) }
    }

    /**
     * True when [intent] carried a valid in-process pending Quick Mask handoff
     * and replaced the current pending request.
     */
    fun onNewIntent(intent: Intent): Boolean {
        val nonce = validNonceFromIntent(intent) ?: return false
        consumed = false
        request = offer(nonce)
        return true
    }

    fun save(outState: Bundle) {
        outState.putBoolean(KEY_CONSUMED, consumed)
        val pendingNonce = if (consumed) null else request?.nonce
        if (pendingNonce != null) {
            outState.putString(KEY_PENDING_NONCE, pendingNonce)
        }
    }

    internal fun onRouted(route: PendingQuickMaskRoute) {
        if (route is PendingQuickMaskRoute.Drop) {
            nonceStore.consume(route.nonce)
        }
        if (QuickMaskPendingRouter.consumes(route)) {
            consumed = true
            request = null
        }
    }

    private fun validNonceFromIntent(intent: Intent?): String? {
        val nonce = extractPendingQuickMaskNonce(intent) ?: return null
        return nonce.takeIf { nonceStore.contains(it) }
    }

    private fun offer(nonce: String): PendingQuickMaskRequest =
        PendingQuickMaskRequest(
            nonce = nonce,
            deliveryId = nextDeliveryId.incrementAndGet(),
        )

    private companion object {
        const val KEY_CONSUMED = "fastmask_quick_mask_consumed"
        const val KEY_PENDING_NONCE = "fastmask_quick_mask_pending_nonce"
    }
}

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
) {
    LaunchedEffect(pending.request, session, locked) {
        val route =
            QuickMaskPendingRouter.route(
                request = pending.request,
                session = session,
                locked = locked,
            )
        if (route is PendingQuickMaskRoute.Execute) {
            onResume(route.nonce)
        }
        pending.onRouted(route)
    }
}
