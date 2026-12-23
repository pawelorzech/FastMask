package com.fastmask.quickmask

import android.content.Intent
import android.os.Bundle
import com.fastmask.domain.model.Session
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One verified pending Quick Mask handoff waiting behind [com.fastmask.ui.lock.AppLockGate].
 *
 * [deliveryId] makes each delivery structurally distinct so `StateFlow` structural equality
 * always emits and re-triggers routing when a new handoff arrives.
 */
internal data class PendingQuickMaskRequest(
    val nonce: String,
    val deliveryId: Long,
    val action: PendingQuickMaskAction = PendingQuickMaskAction.CREATE_MASK,
    val maskId: String? = null,
)

/**
 * Explicit routing outcomes for a [PendingQuickMaskRequest].
 */
internal sealed interface PendingQuickMaskRoute {
    data class Execute(val nonce: String) : PendingQuickMaskRoute

    /** Verified custom-create deep-link from Quick Settings tile, launcher shortcut, or widget. */
    data class OpenCreate(val nonce: String) : PendingQuickMaskRoute

    /** Verified detail deep-link from a Quick Mask notification or widget row. */
    data class OpenDetail(val maskId: String, val nonce: String) : PendingQuickMaskRoute

    /** Verified re-authentication request from the widget auth error banner. */
    data class Reauthenticate(val nonce: String) : PendingQuickMaskRoute

    /** Verified settings deep-link from the home screen widget. */
    data class OpenSettings(val nonce: String) : PendingQuickMaskRoute

    /** Verified modal sign-in handoff from the widget, Quick Mask, or auth-failure notification. */
    data class OpenSignIn(val nonce: String) : PendingQuickMaskRoute

    /** Held behind the biometric gate until [com.fastmask.ui.lock.AppLockGate] unlocks. */
    data object WaitForUnlock : PendingQuickMaskRoute

    /** Session is signed out or in demo mode — clear and ignore without creating a mask. */
    data class Drop(val nonce: String) : PendingQuickMaskRoute

    data object Idle : PendingQuickMaskRoute
}

internal object QuickMaskPendingRouter {

    fun route(
        request: PendingQuickMaskRequest?,
        session: Session,
        locked: Boolean,
    ): PendingQuickMaskRoute = when {
        request == null -> PendingQuickMaskRoute.Idle
        locked -> PendingQuickMaskRoute.WaitForUnlock
        request.action == PendingQuickMaskAction.OPEN_SIGN_IN ->
            PendingQuickMaskRoute.OpenSignIn(nonce = request.nonce)
        session != Session.ACCOUNT -> PendingQuickMaskRoute.Drop(request.nonce)
        request.action == PendingQuickMaskAction.OPEN_CREATE ->
            PendingQuickMaskRoute.OpenCreate(nonce = request.nonce)
        request.action == PendingQuickMaskAction.OPEN_DETAIL -> {
            val maskId = request.maskId
            if (maskId.isNullOrBlank()) {
                PendingQuickMaskRoute.Drop(request.nonce)
            } else {
                PendingQuickMaskRoute.OpenDetail(maskId = maskId, nonce = request.nonce)
            }
        }
        request.action == PendingQuickMaskAction.REAUTHENTICATE ->
            PendingQuickMaskRoute.Reauthenticate(request.nonce)
        request.action == PendingQuickMaskAction.OPEN_SETTINGS ->
            PendingQuickMaskRoute.OpenSettings(nonce = request.nonce)
        else -> PendingQuickMaskRoute.Execute(request.nonce)
    }

    fun consumes(route: PendingQuickMaskRoute): Boolean = when (route) {
        is PendingQuickMaskRoute.Execute -> true
        is PendingQuickMaskRoute.OpenCreate -> true
        is PendingQuickMaskRoute.OpenDetail -> true
        is PendingQuickMaskRoute.Reauthenticate -> true
        is PendingQuickMaskRoute.OpenSettings -> true
        is PendingQuickMaskRoute.OpenSignIn -> true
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
 * never replays or forges mask creation or detail deep-links.
 */
class PendingQuickMask internal constructor(
    private val nonceStore: QuickMaskNonceStore,
) {
    constructor() : this(QuickMaskHandoffNonces)

    private val _requestFlow = MutableStateFlow<PendingQuickMaskRequest?>(null)
    internal val requestFlow: StateFlow<PendingQuickMaskRequest?> = _requestFlow.asStateFlow()

    internal val request: PendingQuickMaskRequest?
        get() = _requestFlow.value

    private var consumed = false
    private val nextDeliveryId = AtomicLong(0)

    fun onCreate(intent: Intent?, savedInstanceState: Bundle?) {
        consumed = savedInstanceState?.getBoolean(KEY_CONSUMED) ?: false
        if (consumed) {
            _requestFlow.value = null
            return
        }
        val payload = restoredPayload(savedInstanceState) ?: validPayloadFromIntent(intent)
        _requestFlow.value = payload?.let { offer(it) }
    }

    /**
     * True when [intent] carried a valid in-process pending Quick Mask handoff
     * and replaced the current pending request.
     */
    fun onNewIntent(intent: Intent): Boolean {
        val payload = validPayloadFromIntent(intent) ?: return false
        consumed = false
        _requestFlow.value = offer(payload)
        return true
    }

    fun save(outState: Bundle) {
        outState.putBoolean(KEY_CONSUMED, consumed)
        val pending = if (consumed) null else request
        if (pending != null) {
            outState.putString(KEY_PENDING_NONCE, pending.nonce)
            outState.putString(KEY_PENDING_ACTION, pending.action.wireValue)
            if (pending.maskId != null) {
                outState.putString(KEY_PENDING_MASK_ID, pending.maskId)
            }
        }
    }

    internal fun consumeNonce(nonce: String): Boolean = nonceStore.consume(nonce)

    internal fun onRouted(route: PendingQuickMaskRoute) {
        if (route is PendingQuickMaskRoute.Drop) {
            nonceStore.consume(route.nonce)
        }
        if (QuickMaskPendingRouter.consumes(route)) {
            consumed = true
            _requestFlow.value = null
        }
    }

    private fun restoredPayload(savedInstanceState: Bundle?): PendingQuickMaskPayload? {
        if (savedInstanceState == null) return null
        val nonce = savedInstanceState.getString(KEY_PENDING_NONCE)
            ?.takeIf { nonceStore.contains(it) }
            ?: return null
        val action = PendingQuickMaskAction.fromWireValue(
            savedInstanceState.getString(KEY_PENDING_ACTION),
        ) ?: PendingQuickMaskAction.CREATE_MASK
        return when (action) {
            PendingQuickMaskAction.CREATE_MASK -> PendingQuickMaskPayload.CreateMask(nonce = nonce)
            PendingQuickMaskAction.OPEN_CREATE -> PendingQuickMaskPayload.OpenCreate(nonce = nonce)
            PendingQuickMaskAction.OPEN_DETAIL -> {
                val maskId = savedInstanceState.getString(KEY_PENDING_MASK_ID)
                    ?.takeIf { it.isNotBlank() }
                    ?: return null
                PendingQuickMaskPayload.OpenDetail(maskId = maskId, nonce = nonce)
            }
            PendingQuickMaskAction.REAUTHENTICATE ->
                PendingQuickMaskPayload.Reauthenticate(nonce = nonce)
            PendingQuickMaskAction.OPEN_SETTINGS -> PendingQuickMaskPayload.OpenSettings(nonce = nonce)
            PendingQuickMaskAction.OPEN_SIGN_IN -> PendingQuickMaskPayload.OpenSignIn(nonce = nonce)
        }
    }

    private fun validPayloadFromIntent(intent: Intent?): PendingQuickMaskPayload? {
        val payload = extractPendingQuickMaskPayload(intent) ?: return null
        return payload.takeIf { nonceStore.contains(it.nonce) }
    }

    private fun offer(payload: PendingQuickMaskPayload): PendingQuickMaskRequest =
        when (payload) {
            is PendingQuickMaskPayload.CreateMask -> PendingQuickMaskRequest(
                nonce = payload.nonce,
                deliveryId = nextDeliveryId.incrementAndGet(),
                action = PendingQuickMaskAction.CREATE_MASK,
                maskId = null,
            )
            is PendingQuickMaskPayload.OpenCreate -> PendingQuickMaskRequest(
                nonce = payload.nonce,
                deliveryId = nextDeliveryId.incrementAndGet(),
                action = PendingQuickMaskAction.OPEN_CREATE,
                maskId = null,
            )
            is PendingQuickMaskPayload.OpenDetail -> PendingQuickMaskRequest(
                nonce = payload.nonce,
                deliveryId = nextDeliveryId.incrementAndGet(),
                action = PendingQuickMaskAction.OPEN_DETAIL,
                maskId = payload.maskId,
            )
            is PendingQuickMaskPayload.Reauthenticate -> PendingQuickMaskRequest(
                nonce = payload.nonce,
                deliveryId = nextDeliveryId.incrementAndGet(),
                action = PendingQuickMaskAction.REAUTHENTICATE,
                maskId = null,
            )
            is PendingQuickMaskPayload.OpenSettings -> PendingQuickMaskRequest(
                nonce = payload.nonce,
                deliveryId = nextDeliveryId.incrementAndGet(),
                action = PendingQuickMaskAction.OPEN_SETTINGS,
                maskId = null,
            )
            is PendingQuickMaskPayload.OpenSignIn -> PendingQuickMaskRequest(
                nonce = payload.nonce,
                deliveryId = nextDeliveryId.incrementAndGet(),
                action = PendingQuickMaskAction.OPEN_SIGN_IN,
                maskId = null,
            )
        }

    private companion object {
        const val KEY_CONSUMED = "fastmask_quick_mask_consumed"
        const val KEY_PENDING_NONCE = "fastmask_quick_mask_pending_nonce"
        const val KEY_PENDING_ACTION = "fastmask_quick_mask_pending_action"
        const val KEY_PENDING_MASK_ID = "fastmask_quick_mask_pending_mask_id"
    }
}
