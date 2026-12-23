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

/** The active account changed or signed out before an account-bound operation could execute. */
class StaleAccountException :
    Exception("Account switched or signed out before operation could execute")

/**
 * The server explicitly rejected the request without committing it (such as a JMAP
 * `notCreated` or method-level error).
 */
open class RequestRejectedException(
    message: String = "Request rejected",
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Local pre-request validation rejected the request before it was sent to the server
 * (such as an invalid web origin or untrusted session URL). Extends
 * [IllegalArgumentException] for caller compatibility while remaining distinct from
 * `kotlinx.serialization.SerializationException` and other response-decoding errors.
 */
class InvalidRequestException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

/**
 * Returns `true` only when [this] represents a definitive rejection where the server
 * did not commit a create/mutation (auth rejection, rate limit, explicit JMAP
 * rejection, missing scope, or verified local pre-request validation failure).
 * Transport timeouts, 5xx server errors, and response-decoding failures (including
 * `kotlinx.serialization.SerializationException`, which extends
 * [IllegalArgumentException]) return `false` because the server may have already
 * committed the change.
 */
fun Throwable.isDefinitiveRejection(): Boolean = when (this) {
    is AuthRejectedException,
    is RateLimitedException,
    is RequestRejectedException,
    is MaskedEmailScopeMissingException,
    is InvalidRequestException,
    -> true
    else -> false
}
