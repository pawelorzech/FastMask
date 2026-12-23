package com.fastmask.domain.repository

import com.fastmask.domain.model.MaskedEmail

interface WatchedMaskAlertNotifier {
    fun showActivityAlert(mask: MaskedEmail, appLockEnabled: Boolean): Boolean
    fun cancelAlert(maskId: String)
}
