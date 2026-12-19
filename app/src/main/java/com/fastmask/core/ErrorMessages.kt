package com.fastmask.core

import androidx.annotation.StringRes
import com.fastmask.R
import com.fastmask.domain.error.AuthRejectedException
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.error.ServerErrorException
import java.io.IOException

/**
 * Maps domain and transport failures to user-facing string resources.
 * Lives in `core` so non-UI components (such as Quick Mask) can resolve messages
 * without depending on `com.fastmask.ui.*`.
 */
object ErrorMessages {
    @StringRes
    fun messageRes(
        throwable: Throwable?,
        @StringRes fallback: Int,
    ): Int =
        when (throwable) {
            is IOException -> R.string.error_network
            is AuthRejectedException -> R.string.error_auth
            is RateLimitedException -> R.string.error_rate_limit
            is ServerErrorException -> R.string.error_server
            else -> fallback
        }

    /** Transient failures: trying the same thing again later can succeed. */
    fun isRetryable(throwable: Throwable?): Boolean = throwable is IOException || throwable is RateLimitedException || throwable is ServerErrorException
}
