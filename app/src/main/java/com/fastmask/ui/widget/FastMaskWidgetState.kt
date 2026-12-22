package com.fastmask.ui.widget

import androidx.annotation.StringRes
import com.fastmask.R
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.ui.common.UiErrorAction
import com.fastmask.ui.common.UiErrors
import java.time.Instant

internal const val MAX_WIDGET_MASKS: Int = 5

internal data class FastMaskWidgetMaskItem(
    val id: String,
    val label: String,
    val email: String,
)

internal enum class WidgetRefreshErrorAction {
    RETRY,
    SIGN_IN,
}

internal data class WidgetRefreshError(
    @param:StringRes val messageRes: Int,
    val action: WidgetRefreshErrorAction,
)

internal data class WidgetRefreshStatus(
    val isRefreshing: Boolean = false,
    val error: WidgetRefreshError? = null,
)

internal fun classifyWidgetRefreshError(throwable: Throwable?): WidgetRefreshError {
    val uiError = UiErrors.of(throwable, fallback = R.string.error_load_emails, retryable = true)
    val action = when (uiError.action) {
        UiErrorAction.REAUTHENTICATE -> WidgetRefreshErrorAction.SIGN_IN
        UiErrorAction.RETRY,
        UiErrorAction.NONE -> WidgetRefreshErrorAction.RETRY
    }
    return WidgetRefreshError(
        messageRes = uiError.message,
        action = action,
    )
}

internal sealed interface FastMaskWidgetState {
    /** App Lock is enabled or unreadable: never expose addresses, domains, or notes. */
    data object Locked : FastMaskWidgetState

    /** User is signed out: zero cached addresses shown. */
    data object SignedOut : FastMaskWidgetState

    /** Demo mode: display Sign in prompt rather than demo fixtures. */
    data object Demo : FastMaskWidgetState

    /** Signed in and unlocked, address list not switched on: quick creation only, no address. */
    data object CreateOnly : FastMaskWidgetState

    /** Signed in and unlocked, with no active cached masks yet. */
    data class Empty(
        val cachedAt: Instant? = null,
        val refreshStatus: WidgetRefreshStatus = WidgetRefreshStatus(),
    ) : FastMaskWidgetState

    /** Signed in and unlocked, showing up to [MAX_WIDGET_MASKS] recent active masks. */
    data class Populated(
        val masks: List<FastMaskWidgetMaskItem>,
        val cachedAt: Instant? = null,
        val refreshStatus: WidgetRefreshStatus = WidgetRefreshStatus(),
    ) : FastMaskWidgetState
}

/** The mask a tap may act on: only one the current state actually shows. */
internal fun FastMaskWidgetState.shownMask(id: String): FastMaskWidgetMaskItem? =
    (this as? FastMaskWidgetState.Populated)?.masks?.firstOrNull { it.id == id }

/** The only condition under which an address may be drawn or copied from the widget. */
internal fun widgetMayShowAddresses(locked: Boolean, session: Session, optedIn: Boolean): Boolean =
    !locked && session == Session.ACCOUNT && optedIn

internal fun mapToWidgetState(
    locked: Boolean,
    session: Session,
    optedIn: Boolean,
    cachedMasks: List<MaskedEmail>?,
    maxItems: Int = MAX_WIDGET_MASKS,
    cachedAt: Instant? = null,
    refreshStatus: WidgetRefreshStatus = WidgetRefreshStatus(),
): FastMaskWidgetState {
    if (locked) return FastMaskWidgetState.Locked
    return when (session) {
        Session.SIGNED_OUT -> FastMaskWidgetState.SignedOut
        Session.DEMO -> FastMaskWidgetState.Demo
        Session.ACCOUNT -> {
            if (!widgetMayShowAddresses(locked, session, optedIn)) return FastMaskWidgetState.CreateOnly
            val active = cachedMasks
                .orEmpty()
                .asSequence()
                .filter { it.isActive }
                .sortedWith(
                    compareByDescending<MaskedEmail> { it.lastActivityAt?.toEpochMilli() ?: Long.MIN_VALUE }
                        .thenByDescending { it.createdAt?.toEpochMilli() ?: Long.MIN_VALUE }
                        .thenBy { it.id }
                )
                .take(maxItems)
                .map { mask ->
                    FastMaskWidgetMaskItem(
                        id = mask.id,
                        label = mask.widgetDisplayLabel(),
                        email = mask.email,
                    )
                }
                .toList()
            if (active.isEmpty()) {
                FastMaskWidgetState.Empty(
                    cachedAt = cachedAt,
                    refreshStatus = refreshStatus,
                )
            } else {
                FastMaskWidgetState.Populated(
                    masks = active,
                    cachedAt = cachedAt,
                    refreshStatus = refreshStatus,
                )
            }
        }
    }
}

internal fun MaskedEmail.widgetDisplayLabel(): String =
    siteHost?.takeIf { it.isNotBlank() }
        ?: description?.trim()?.takeIf { it.isNotBlank() }
        ?: localPart.takeIf { it.isNotBlank() }
        ?: email
