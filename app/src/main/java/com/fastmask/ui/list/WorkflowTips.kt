package com.fastmask.ui.list

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.outlined.DashboardCustomize
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.ui.graphics.vector.ImageVector
import com.fastmask.R

internal enum class WorkflowTip(
    val icon: ImageVector,
    @param:StringRes val titleRes: Int,
    @param:StringRes val bodyRes: Int,
    @param:StringRes val actionLabelRes: Int,
) {
    QUICK_ACCESS(
        icon = Icons.Outlined.DashboardCustomize,
        titleRes = R.string.list_tip_quick_access_title,
        bodyRes = R.string.list_tip_quick_access_body,
        actionLabelRes = R.string.list_tip_quick_access_action,
    ),
    SHARE_TO_FASTMASK(
        icon = Icons.Outlined.Share,
        titleRes = R.string.list_tip_share_title,
        bodyRes = R.string.list_tip_share_body,
        actionLabelRes = R.string.list_tip_share_action,
    ),
    SWIPE_ACTIONS(
        icon = Icons.Outlined.SwapHoriz,
        titleRes = R.string.list_tip_swipe_title,
        bodyRes = R.string.list_tip_swipe_body,
        actionLabelRes = R.string.list_tip_swipe_action,
    ),
    HYGIENE_AUDIT(
        icon = Icons.Filled.CleaningServices,
        titleRes = R.string.list_tip_hygiene_title,
        bodyRes = R.string.list_tip_hygiene_body,
        actionLabelRes = R.string.list_tip_hygiene_action,
    ),
    WATCH_ALERTS(
        icon = Icons.Outlined.Notifications,
        titleRes = R.string.list_tip_watch_title,
        bodyRes = R.string.list_tip_watch_body,
        actionLabelRes = R.string.list_tip_watch_action,
    ),
    QR_PRESENTATION(
        icon = Icons.Outlined.QrCode2,
        titleRes = R.string.list_tip_qr_title,
        bodyRes = R.string.list_tip_qr_body,
        actionLabelRes = R.string.list_tip_qr_action,
    ),
    ROTATE_MASK(
        icon = Icons.Filled.Autorenew,
        titleRes = R.string.list_tip_rotate_title,
        bodyRes = R.string.list_tip_rotate_body,
        actionLabelRes = R.string.list_tip_rotate_action,
    ),
    ;

    companion object {
        fun at(index: Int): WorkflowTip {
            val all = entries
            val safeIndex = ((index % all.size) + all.size) % all.size
            return all[safeIndex]
        }
    }
}
