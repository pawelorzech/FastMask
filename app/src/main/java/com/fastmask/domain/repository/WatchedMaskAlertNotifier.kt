package com.fastmask.domain.repository

import com.fastmask.domain.model.MaskedEmail

interface WatchedMaskAlertNotifier {
    fun showActivityAlert(
        mask: MaskedEmail,
        appLockEnabled: Boolean,
        accountOwner: String? = null,
    ): Boolean

    fun showDisablePending(maskId: String)

    fun showDisableFailure(
        maskId: String,
        accountOwner: String,
        unconfirmed: Boolean,
    )

    fun showDisableRequiresUnlock(maskId: String)

    fun cancelAlert(maskId: String)

    fun cancelAllAlerts()
}
