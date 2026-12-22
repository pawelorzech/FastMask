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
    val isPinned: Boolean = false,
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

internal val WIDGET_MASK_RECENCY_COMPARATOR: Comparator<MaskedEmail> = Comparator { a, b ->
    val aActivity = a.lastActivityAt?.toEpochMilli() ?: Long.MIN_VALUE
    val bActivity = b.lastActivityAt?.toEpochMilli() ?: Long.MIN_VALUE
    val activityCmp = bActivity.compareTo(aActivity)
    if (activityCmp != 0) return@Comparator activityCmp

    val aCreated = a.createdAt?.toEpochMilli() ?: Long.MIN_VALUE
    val bCreated = b.createdAt?.toEpochMilli() ?: Long.MIN_VALUE
    val createdCmp = bCreated.compareTo(aCreated)
    if (createdCmp != 0) return@Comparator createdCmp

    a.id.compareTo(b.id)
}

internal fun compareWidgetMaskPriority(
    a: MaskedEmail,
    b: MaskedEmail,
    pinnedIds: Set<String>,
): Int {
    if (pinnedIds.isNotEmpty()) {
        val aPinned = a.id in pinnedIds
        val bPinned = b.id in pinnedIds
        if (aPinned != bPinned) return if (aPinned) -1 else 1
    }
    return WIDGET_MASK_RECENCY_COMPARATOR.compare(a, b)
}

internal fun selectTopActiveMasks(
    cachedMasks: List<MaskedEmail>?,
    maxItems: Int = MAX_WIDGET_MASKS,
    pinnedIds: Set<String> = emptySet(),
): List<MaskedEmail> {
    if (maxItems <= 0 || cachedMasks.isNullOrEmpty()) return emptyList()
    val top = ArrayList<MaskedEmail>(minOf(maxItems, cachedMasks.size))
    for (mask in cachedMasks) {
        if (!mask.isActive) continue
        if (top.size == maxItems && compareWidgetMaskPriority(mask, top[maxItems - 1], pinnedIds) >= 0) {
            continue
        }
        var insertIndex = top.size
        if (insertIndex == maxItems) {
            insertIndex = maxItems - 1
            top[insertIndex] = mask
        } else {
            top.add(mask)
        }
        while (
            insertIndex > 0 &&
            compareWidgetMaskPriority(top[insertIndex], top[insertIndex - 1], pinnedIds) < 0
        ) {
            val prev = top[insertIndex - 1]
            top[insertIndex - 1] = top[insertIndex]
            top[insertIndex] = prev
            insertIndex--
        }
    }
    return top
}

internal fun findShownWidgetMask(
    locked: Boolean,
    session: Session,
    optedIn: Boolean,
    cachedMasks: List<MaskedEmail>?,
    maskId: String,
    pinnedIds: Set<String> = emptySet(),
    maxItems: Int = MAX_WIDGET_MASKS,
): FastMaskWidgetMaskItem? {
    if (!widgetMayShowAddresses(locked, session, optedIn) || maxItems <= 0 || cachedMasks.isNullOrEmpty()) {
        return null
    }
    val target = cachedMasks.firstOrNull { it.isActive && it.id == maskId } ?: return null
    var aheadCount = 0
    for (mask in cachedMasks) {
        if (mask === target || !mask.isActive) continue
        if (compareWidgetMaskPriority(mask, target, pinnedIds) < 0) {
            aheadCount++
            if (aheadCount >= maxItems) return null
        }
    }
    return target.toWidgetMaskItem(isPinned = target.id in pinnedIds)
}

internal fun mapToWidgetState(
    locked: Boolean,
    session: Session,
    optedIn: Boolean,
    cachedMasks: List<MaskedEmail>?,
    pinnedIds: Set<String> = emptySet(),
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
            val active = selectTopActiveMasks(cachedMasks, maxItems, pinnedIds).map {
                it.toWidgetMaskItem(isPinned = it.id in pinnedIds)
            }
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

private fun MaskedEmail.toWidgetMaskItem(isPinned: Boolean = false): FastMaskWidgetMaskItem =
    FastMaskWidgetMaskItem(
        id = id,
        label = widgetDisplayLabel(),
        email = email,
        isPinned = isPinned,
    )

internal fun MaskedEmail.widgetDisplayLabel(): String =
    siteHost?.takeIf { it.isNotBlank() }
        ?: description?.trim()?.takeIf { it.isNotBlank() }
        ?: localPart.takeIf { it.isNotBlank() }
        ?: email
