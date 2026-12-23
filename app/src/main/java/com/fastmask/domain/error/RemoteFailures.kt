package com.fastmask.domain.error

import com.fastmask.domain.auth.MaskedEmailScopeMissingException

/** The server refused the credential (HTTP 401/403): signing in again is the only fix. */
class AuthRejectedException(cause: Throwable? = null) :
    Exception("Authentication rejected", cause)

/** Fastmail asked the client to slow down (HTTP 429 or a JMAP `rateLimit` error). */
class RateLimitedException(message: String = "Rate limited", cause: Throwable? = null) :
    Exception(message, cause)

/** Fastmail failed on its side (HTTP 5xx); repeating the request may succeed. */
class ServerErrorException(cause: Throwable? = null) :
    Exception("Server error", cause)

/**
 * The server explicitly rejected the request without committing it (such as a JMAP
 * `notCreated` or method-level error).
 */
open class RequestRejectedException(
    message: String = "Request rejected",
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Returns `true` only when [this] represents a definitive rejection where the server
 * did not commit a create/mutation (auth rejection, rate limit, explicit JMAP
 * rejection, missing scope, or local validation failure). Transport timeouts, 5xx
 * server errors, and response-decoding failures return `false` because the server may
 * have already committed the change.
 */
fun Throwable.isDefinitiveRejection(): Boolean = when (this) {
    is AuthRejectedException,
    is RateLimitedException,
    is RequestRejectedException,
    is MaskedEmailScopeMissingException,
    is IllegalArgumentException,
    -> true
    else -> false
}
