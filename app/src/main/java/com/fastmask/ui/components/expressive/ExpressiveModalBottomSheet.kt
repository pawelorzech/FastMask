package com.fastmask.ui.components.expressive

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import com.fastmask.ui.adaptive.computeVerticalHingeSheetPlacement
import com.fastmask.ui.adaptive.currentFastMaskAdaptiveInfo
import com.fastmask.ui.theme.LocalReducedMotion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield

private class PendingPostDismissAction {
    var action: (() -> Unit)? = null

    fun take(): (() -> Unit)? {
        val current = action
        action = null
        return current
    }

    fun clear() {
        action = null
    }
}

/**
 * Scope for [ExpressiveModalBottomSheet] content. Extends [ColumnScope] and exposes
 * [requestDismiss] and [requestDismissAndRun] so action buttons animate
 * [androidx.compose.material3.SheetState.hide] before notifying the caller's dismiss callback
 * or running a follow-up action.
 */
class ExpressiveModalBottomSheetScope internal constructor(
    private val columnScope: ColumnScope,
    val requestDismiss: () -> Unit,
    private val requestDismissThen: (() -> Unit) -> Unit,
    private val activeSnapshot: Boolean,
    private val isActiveProvider: () -> Boolean,
) : ColumnScope by columnScope {
    /**
     * `true` only while this sheet is actively owned (`visible` and not dismissing/hiding).
     * Outgoing controls and callbacks should gate on this so retained content cannot trigger
     * actions while sliding out.
     */
    val isActive: Boolean
        get() = activeSnapshot && isActiveProvider()

    /**
     * Requests animated sheet dismissal and queues [action] to run once after
     * [androidx.compose.material3.SheetState.hide] finishes settling. Ignored if the sheet is
     * not active, busy, or already dismissing. Any queued [action] is cleared if the sheet
     * reopens mid-exit, closes via scrim tap or back press, or leaves composition.
     */
    fun requestDismissAndRun(action: () -> Unit) {
        requestDismissThen(action)
    }
}

/**
 * Visibility-driven [ModalBottomSheet] host that keeps the sheet mounted until
 * [androidx.compose.material3.SheetState.hide] finishes settling to [SheetValue.Hidden].
 *
 * Handles:
 * - Programmatic close (`visible` flipping `true -> false`) with animated `hide()`.
 * - Action-button close via [ExpressiveModalBottomSheetScope.requestDismiss] and
 *   [ExpressiveModalBottomSheetScope.requestDismissAndRun] with double-dismiss protection.
 * - Mid-exit reopen (`visible` flipping back to `true` while hiding) by cancelling hide and calling `show()`.
 * - Busy guards via [dismissEnabled], while allowing programmatic close without leaving the sheet stuck open.
 * - System reduced motion via [LocalReducedMotion] for immediate settlement without broken state.
 */
@Composable
fun ExpressiveModalBottomSheet(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    dismissEnabled: Boolean = true,
    skipPartiallyExpanded: Boolean = false,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    onHidden: (() -> Unit)? = null,
    content: @Composable ExpressiveModalBottomSheetScope.() -> Unit,
) {
    var mounted by remember { mutableStateOf(visible) }
    var lastVisible by remember { mutableStateOf(visible) }
    var dismissRequested by remember { mutableStateOf(false) }
    val pendingPostDismiss = remember { PendingPostDismissAction() }

    DisposableEffect(Unit) {
        onDispose {
            pendingPostDismiss.clear()
        }
    }

    if (visible != lastVisible) {
        lastVisible = visible
        if (visible) {
            mounted = true
            dismissRequested = false
            pendingPostDismiss.clear()
        }
    }

    if (!mounted) return

    val reducedMotion = LocalReducedMotion.current
    val currentVisible by rememberUpdatedState(visible)
    val currentDismissEnabled by rememberUpdatedState(dismissEnabled)
    val currentOnDismissRequest by rememberUpdatedState(onDismissRequest)
    val currentOnHidden by rememberUpdatedState(onHidden)

    var allowProgrammaticHide by remember { mutableStateOf(false) }
    var wasHiding by remember { mutableStateOf(false) }
    var dismissNotified by remember { mutableStateOf(false) }
    var hiddenNotified by remember { mutableStateOf(false) }

    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        if (skipPartiallyExpanded) {
            setOf(SheetValue.Hidden, SheetValue.Expanded)
        } else {
            setOf(SheetValue.Hidden, SheetValue.PartiallyExpanded, SheetValue.Expanded)
        },
        confirmValueChange = { target ->
            target != SheetValue.Hidden || currentDismissEnabled || allowProgrammaticHide
        },
    )

    val shouldBeOpen = visible && !dismissRequested
    val isActive = mounted && shouldBeOpen && !dismissNotified && !hiddenNotified
    val isActiveProvider = remember {
        { mounted && currentVisible && !dismissRequested && !dismissNotified && !hiddenNotified }
    }

    LaunchedEffect(shouldBeOpen, reducedMotion) {
        if (shouldBeOpen) {
            allowProgrammaticHide = false
            dismissNotified = false
            hiddenNotified = false
            pendingPostDismiss.clear()
            if (wasHiding) {
                wasHiding = false
                sheetState.show()
            }
        } else {
            wasHiding = true
            allowProgrammaticHide = true
            while (!reducedMotion && sheetState.currentValue != SheetValue.Hidden) {
                try {
                    sheetState.hide()
                } catch (_: CancellationException) {
                    // Re-throw if this effect was cancelled (e.g. mid-exit reopen);
                    // otherwise a stray touch interrupted AnchoredDraggable's MutatorMutex
                    // during exit, so yield and finish hiding cleanly.
                    coroutineContext.ensureActive()
                    yield()
                }
            }
            val shouldNotifyDismiss = dismissRequested && !dismissNotified
            if (shouldNotifyDismiss) {
                dismissNotified = true
            }
            val shouldNotifyHidden = !hiddenNotified
            if (shouldNotifyHidden) {
                hiddenNotified = true
            }
            val postDismissAction = if (shouldNotifyDismiss && shouldNotifyHidden) {
                pendingPostDismiss.take()
            } else {
                pendingPostDismiss.clear()
                null
            }
            mounted = false
            if (shouldNotifyDismiss) {
                currentOnDismissRequest()
            }
            if (shouldNotifyHidden) {
                currentOnHidden?.invoke()
            }
            postDismissAction?.invoke()
        }
    }

    val requestDismiss = remember {
        {
            if (mounted && currentDismissEnabled && currentVisible && !dismissRequested && !dismissNotified && !hiddenNotified) {
                pendingPostDismiss.clear()
                dismissRequested = true
            }
        }
    }

    val requestDismissThen: (() -> Unit) -> Unit = remember {
        { action ->
            if (mounted && currentDismissEnabled && currentVisible && !dismissRequested && !dismissNotified && !hiddenNotified) {
                pendingPostDismiss.action = action
                dismissRequested = true
            }
        }
    }

    val posture = currentFastMaskAdaptiveInfo().posture
    val windowWidthPx = LocalWindowInfo.current.containerSize.width
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val sheetPlacement = remember(
        windowWidthPx,
        density,
        layoutDirection,
        posture.separatingVerticalHinges,
    ) {
        computeVerticalHingeSheetPlacement(
            windowWidthPx = windowWidthPx,
            density = density,
            layoutDirection = layoutDirection,
            separatingVerticalHinges = posture.separatingVerticalHinges,
            defaultMaxWidth = BottomSheetDefaults.SheetMaxWidth,
        )
    }

    ModalBottomSheet(
        onDismissRequest = {
            if (!currentDismissEnabled) return@ModalBottomSheet
            pendingPostDismiss.clear()
            val shouldNotifyDismiss = !dismissNotified
            if (shouldNotifyDismiss) {
                dismissNotified = true
            }
            val shouldNotifyHidden = !hiddenNotified
            if (shouldNotifyHidden) {
                hiddenNotified = true
            }
            mounted = false
            if (shouldNotifyDismiss) {
                currentOnDismissRequest()
            }
            if (shouldNotifyHidden) {
                currentOnHidden?.invoke()
            }
        },
        modifier = modifier
            .then(
                if (sheetPlacement.horizontalOffset != 0.dp) {
                    Modifier.absoluteOffset(x = sheetPlacement.horizontalOffset)
                } else {
                    Modifier
                },
            )
            .pointerInput(isActive) {
                if (!isActive) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                        }
                    }
                }
            },
        sheetState = sheetState,
        sheetMaxWidth = sheetPlacement.sheetMaxWidth,
        containerColor = containerColor,
        properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = dismissEnabled,
            shouldDismissOnClickOutside = dismissEnabled,
        ),
    ) {
        BackHandler(enabled = dismissEnabled && dismissRequested) {
            pendingPostDismiss.clear()
        }
        val scope = remember(this, requestDismiss, requestDismissThen, isActive, isActiveProvider) {
            ExpressiveModalBottomSheetScope(
                columnScope = this,
                requestDismiss = requestDismiss,
                requestDismissThen = requestDismissThen,
                activeSnapshot = isActive,
                isActiveProvider = isActiveProvider,
            )
        }
        scope.content()
    }
}

/**
 * Nullable-data overload of [ExpressiveModalBottomSheet] that retains the last non-null [data]
 * snapshot while the sheet slides out after [data] becomes `null`, clearing it once hidden.
 */
@Composable
fun <T : Any> ExpressiveModalBottomSheet(
    data: T?,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    dismissEnabled: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    onHidden: (() -> Unit)? = null,
    content: @Composable ExpressiveModalBottomSheetScope.(T) -> Unit,
) {
    var retainedData by remember { mutableStateOf(data) }
    if (data != null) {
        retainedData = data
    }

    ExpressiveModalBottomSheet(
        visible = data != null,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        dismissEnabled = dismissEnabled,
        containerColor = containerColor,
        onHidden = {
            retainedData = null
            onHidden?.invoke()
        },
    ) {
        val currentData = data ?: retainedData ?: return@ExpressiveModalBottomSheet
        content(currentData)
    }
}
