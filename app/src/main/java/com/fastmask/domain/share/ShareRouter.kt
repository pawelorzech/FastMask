package com.fastmask.domain.share

import com.fastmask.domain.model.MaskedEmail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong

/**
 * One delivery of shared text into FastMask.
 *
 * [deliveryId] makes every delivery structurally distinct: Compose
 * `mutableStateOf` treats an equal value as "no change", so without it a second
 * share of the same link would not re-run the navigating effect.
 *
 * @param prefill null when the shared text carried no link: that is still a
 *   share, and it opens an EMPTY create form.
 * @param rawText optional original shared text, checked against cached masked
 *   email addresses before falling back to [prefill].
 */
data class ShareRequest(
    val prefill: SharePrefill?,
    val deliveryId: Long,
    val rawText: String? = null,
)

/**
 * What the app should do with a [ShareRequest].
 *
 * Every branch is explicit: a share must never fall through to "clear it and
 * say nothing".
 */
sealed interface ShareRoute {

    data class OpenCreate(val prefill: SharePrefill?) : ShareRoute

    data class OpenDetail(val emailId: String) : ShareRoute

    /**
     * The biometric app-lock gate is up. The share is HELD, not dropped, and
     * re-routed once the gate comes down. The gate is deliberate: a share must
     * never be a way past the lock.
     */
    data object WaitForUnlock : ShareRoute

    /**
     * No active session yet. The share is held in memory for a short window so
     * signing in immediately routes to the prefilled create or detail screen.
     */
    data object WaitForSignIn : ShareRoute

    /**
     * The signed-out share hold timed out before sign-in, so it is dropped
     * rather than surprising the user later.
     */
    data object Expired : ShareRoute

    data object Idle : ShareRoute
}

class ShareInbox {

    private val nextDeliveryId = AtomicLong(0)

    fun offer(prefill: SharePrefill?, rawText: String? = null): ShareRequest =
        ShareRequest(
            prefill = prefill,
            deliveryId = nextDeliveryId.incrementAndGet(),
            rawText = rawText,
        )
}

object ShareRouter {

    const val DEFAULT_REFRESH_TIMEOUT_MS = 3_000L
    const val DEFAULT_SIGNED_OUT_HOLD_TIMEOUT_MS = 5 * 60 * 1_000L

    // The routing input is the LIVE session state, never a launch-time snapshot.
    fun route(
        request: ShareRequest?,
        signedIn: Boolean,
        locked: Boolean,
        cachedMasks: List<MaskedEmail> = emptyList(),
        expired: Boolean = false,
    ): ShareRoute =
        when {
            request == null -> ShareRoute.Idle
            locked -> ShareRoute.WaitForUnlock
            expired -> ShareRoute.Expired
            !signedIn -> ShareRoute.WaitForSignIn
            else -> {
                val matched = ShareMaskResolver.findMaskByEmail(request.rawText, cachedMasks)
                if (matched != null) {
                    ShareRoute.OpenDetail(matched.id)
                } else {
                    ShareRoute.OpenCreate(request.prefill)
                }
            }
        }

    /**
     * Resolves an incoming [ShareRequest] checking the local cache first, and performing one
     * bounded network refresh via [refreshMasks] only when [request] contains a candidate email
     * address that missed the local cache.
     *
     * Biometric app-lock, expiry, and signed-out guards are enforced before any cache read or network call.
     */
    suspend fun resolve(
        request: ShareRequest?,
        signedIn: Boolean,
        locked: Boolean,
        loadCachedMasks: suspend () -> List<MaskedEmail>,
        refreshMasks: suspend () -> Result<List<MaskedEmail>>,
        refreshTimeoutMs: Long = DEFAULT_REFRESH_TIMEOUT_MS,
        expired: Boolean = false,
    ): ShareRoute {
        if (request == null) return ShareRoute.Idle
        if (locked) return ShareRoute.WaitForUnlock
        if (expired) return ShareRoute.Expired
        if (!signedIn) return ShareRoute.WaitForSignIn

        val cachedMasks = loadCachedMasks()
        val cachedMatch = ShareMaskResolver.findMaskByEmail(request.rawText, cachedMasks)
        if (cachedMatch != null) {
            return ShareRoute.OpenDetail(cachedMatch.id)
        }

        // Skip blocking network calls when shared text carries no candidate email address.
        if (ShareMaskResolver.extractEmails(request.rawText).isEmpty()) {
            return ShareRoute.OpenCreate(request.prefill)
        }

        val refreshedMasks = withTimeoutOrNull(refreshTimeoutMs) {
            try {
                refreshMasks().getOrNull()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            }
        }
        val refreshedMatch = refreshedMasks?.let {
            ShareMaskResolver.findMaskByEmail(request.rawText, it)
        }
        return if (refreshedMatch != null) {
            ShareRoute.OpenDetail(refreshedMatch.id)
        } else {
            ShareRoute.OpenCreate(request.prefill)
        }
    }

    /**
     * Held shares ([ShareRoute.WaitForUnlock] and [ShareRoute.WaitForSignIn])
     * must survive until unlocked or signed in (or until the signed-out hold
     * expires or is dismissed).
     */
    fun consumes(route: ShareRoute): Boolean =
        when (route) {
            is ShareRoute.OpenCreate -> true
            is ShareRoute.OpenDetail -> true
            ShareRoute.WaitForUnlock -> false
            ShareRoute.WaitForSignIn -> false
            ShareRoute.Expired -> true
            ShareRoute.Idle -> true
        }
}
