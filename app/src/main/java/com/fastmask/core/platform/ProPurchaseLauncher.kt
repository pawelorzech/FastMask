package com.fastmask.core.platform

import android.app.Activity
import com.fastmask.domain.repository.PurchaseLaunch

/**
 * Platform-bound entry point for launching the Play Billing purchase sheet.
 * Kept outside `domain` so `ProRepository` stays free of `android.app.Activity`.
 */
interface ProPurchaseLauncher {
    suspend fun purchase(activity: Activity): PurchaseLaunch
}
