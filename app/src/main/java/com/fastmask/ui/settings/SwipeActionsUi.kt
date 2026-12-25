package com.fastmask.ui.settings

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SwipeLeft
import androidx.compose.material.icons.outlined.SwipeRight
import androidx.compose.ui.graphics.vector.ImageVector
import com.fastmask.R
import com.fastmask.domain.model.RowTapAction
import com.fastmask.domain.model.SwipeAction

internal data class SwipeDirectionUi(
    @StringRes val startToEndTitle: Int,
    val startToEndIcon: ImageVector,
    @StringRes val endToStartTitle: Int,
    val endToStartIcon: ImageVector,
)

// The two settings are start/end based and the rows name a physical direction, which flips in RTL.
internal fun swipeDirectionUi(rtl: Boolean): SwipeDirectionUi = SwipeDirectionUi(
    startToEndTitle = if (rtl) R.string.settings_swipe_left else R.string.settings_swipe_right,
    startToEndIcon = if (rtl) Icons.Outlined.SwipeLeft else Icons.Outlined.SwipeRight,
    endToStartTitle = if (rtl) R.string.settings_swipe_right else R.string.settings_swipe_left,
    endToStartIcon = if (rtl) Icons.Outlined.SwipeRight else Icons.Outlined.SwipeLeft,
)

@get:StringRes
internal val RowTapAction.labelRes: Int
    get() = when (this) {
        RowTapAction.COPY_EMAIL -> R.string.row_action_copy_address
        RowTapAction.OPEN_DETAILS -> R.string.row_action_open_details
    }

@get:StringRes
internal val SwipeAction.labelRes: Int
    get() = when (this) {
        SwipeAction.TOGGLE_STATE -> R.string.swipe_action_toggle_state
        SwipeAction.PIN_UNPIN -> R.string.swipe_action_pin_unpin
        SwipeAction.COPY -> R.string.row_action_copy_address
        SwipeAction.ARCHIVE -> R.string.swipe_action_archive
        SwipeAction.NONE -> R.string.swipe_action_none
    }
