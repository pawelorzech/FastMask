package com.fastmask.ui.common

import androidx.annotation.StringRes
import com.fastmask.R
import com.fastmask.domain.model.AppLockTimeout

@get:StringRes
val AppLockTimeout.labelRes: Int
    get() = when (this) {
        AppLockTimeout.IMMEDIATE -> R.string.app_lock_timeout_immediate
        AppLockTimeout.ONE_MINUTE -> R.string.app_lock_timeout_1m
        AppLockTimeout.TWO_MINUTES -> R.string.app_lock_timeout_2m
        AppLockTimeout.FIVE_MINUTES -> R.string.app_lock_timeout_5m
        AppLockTimeout.TEN_MINUTES -> R.string.app_lock_timeout_10m
        AppLockTimeout.ONE_HOUR -> R.string.app_lock_timeout_1h
    }
