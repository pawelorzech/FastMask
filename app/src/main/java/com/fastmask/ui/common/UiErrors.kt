package com.fastmask.ui.common

import androidx.annotation.StringRes
import com.fastmask.core.ErrorMessages
import com.fastmask.domain.error.AuthRejectedException

enum class UiErrorAction {
    RETRY,

    REAUTHENTICATE,

    NONE,
}

data class UiError(
    @StringRes val message: Int,
    val action: UiErrorAction,
)

/**
 * Raw `Throwable.message` values ("Unable to resolve host…", "HTTP 401") must never reach
 * the UI: they are English-only and technical.
 *
 * JMAP method-level errors (a `JmapException` from an HTTP-200 body) intentionally fall
 * through to the caller's fallback: Fastmail rejects an invalid/revoked Bearer token at
 * the transport layer (HTTP 401), reported as [AuthRejectedException].
 */
object UiErrors {
    /**
     * @param retryable whether the screen can repeat the failed operation. A refused
     *   token offers sign-in either way.
     */
    fun of(
        throwable: Throwable?,
        @StringRes fallback: Int,
        retryable: Boolean,
    ): UiError {
        val message = messageRes(throwable, fallback)
        val action =
            when {
                throwable is AuthRejectedException -> UiErrorAction.REAUTHENTICATE
                retryable -> UiErrorAction.RETRY
                else -> UiErrorAction.NONE
            }
        return UiError(message, action)
    }

    @StringRes
    fun messageRes(
        throwable: Throwable?,
        @StringRes fallback: Int,
    ): Int = ErrorMessages.messageRes(throwable, fallback)

    /** Transient failures: trying the same thing again later can succeed. */
    fun isRetryable(throwable: Throwable?): Boolean = ErrorMessages.isRetryable(throwable)
}
