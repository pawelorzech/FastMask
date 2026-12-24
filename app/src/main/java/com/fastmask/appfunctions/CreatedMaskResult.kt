package com.fastmask.appfunctions

import androidx.appfunctions.AppFunctionSerializable

/**
 * Structured status codes returned by [CreatedMaskResult.status].
 */
object CreatedMaskStatus {
    /** A new enabled masked email address was created on the user's Fastmail account. */
    const val CREATED: String = "created"

    /** FastMask app lock is enabled or could not be verified; ask the user to unlock FastMask. */
    const val LOCKED: String = "locked"

    /** FastMask is signed out or the session could not be verified; ask the user to sign in inside FastMask. */
    const val SIGNED_OUT: String = "signed_out"

    /** FastMask is running in demo mode; ask the user to sign in to a real Fastmail account inside FastMask. */
    const val DEMO_MODE: String = "demo_mode"

    /** The supplied `forDomain` could not be normalized into a valid HTTP(S) web origin. */
    const val INVALID_DOMAIN: String = "invalid_domain"

    /** Mask creation failed due to a network, server, or service error. */
    const val FAILED: String = "failed"
}

/**
 * Result of a create-only FastMask masked email AppFunction request.
 *
 * Contains only the structured outcome and, when created, the newly generated masked email
 * address and its metadata. Never includes the Fastmail API token or any other stored addresses.
 *
 * @property status Outcome status: `"created"` when a new mask was created, `"locked"` when
 *   FastMask app lock is armed and the user must unlock FastMask first, `"signed_out"` when no
 *   Fastmail account is signed in, `"demo_mode"` when FastMask is in demo mode,
 *   `"invalid_domain"` when `forDomain` is not a valid HTTP(S) domain or URL, or `"failed"` if
 *   creation did not succeed.
 * @property email The newly created masked email address, or `null` if no mask was created.
 * @property id The Fastmail identifier for the newly created masked email, or `null` if no mask
 *   was created.
 * @property forDomain The normalized HTTP(S) web origin associated with the new mask, if any.
 * @property description The optional description stored on the new mask, if any.
 */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class CreatedMaskResult(
    val status: String,
    val email: String? = null,
    val id: String? = null,
    val forDomain: String? = null,
    val description: String? = null,
)
