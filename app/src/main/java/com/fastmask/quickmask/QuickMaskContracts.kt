package com.fastmask.quickmask

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import com.fastmask.MainActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * QuickMaskActivity is not exported, so nothing outside this package can start
 * it at all; this action is the second lock on the same door. Any launch that
 * does not carry it is treated as "just open the app", never as consent to
 * create a mask on the user's Fastmail account.
 */
internal const val ACTION_QUICK_MASK: String = "com.fastmask.action.QUICK_MASK"

/** The failure notification's Retry: same as [ACTION_QUICK_MASK], and dismisses that notification. */
internal const val ACTION_QUICK_MASK_RETRY: String = "com.fastmask.action.QUICK_MASK_RETRY"

/** Launcher shortcut action to open the expanded custom mask creation form behind App Lock. */
internal const val ACTION_CUSTOM_MASK: String = "com.fastmask.action.CUSTOM_MASK"

/**
 * Slots are separate because `notify` replaces whatever already sits under an
 * id: a failed create must not wipe a "Mask created" notification (and its
 * Undo, the only way back from a mask created by accident), nor a success erase
 * an error the user has not read yet.
 *
 * Request codes are separate because FLAG_UPDATE_CURRENT rewrites the
 * PendingIntent registered under a (requestCode, intent) pair; two live
 * notifications sharing a code would overwrite each other's target.
 *
 * "Mask created" is not a slot: every mask gets its own notification and Undo,
 * see [createdNotificationId].
 */
internal sealed interface QuickMaskSlot {
    val notificationId: Int

    sealed interface OpensApp : QuickMaskSlot {
        val openRequestCode: Int
    }

    /** The tile's hand-off to the app; id reserved (formerly the shared "created" slot), never posted. */
    data object TILE_HAND_OFF : OpensApp {
        override val notificationId = 7_301
        override val openRequestCode = 7_302
    }

    data object FAILURE : OpensApp {
        override val notificationId = 7_304
        override val openRequestCode = 7_303
        const val retryRequestCode = 7_310
    }

    /**
     * Result of "Undo". Its own id, because reusing a created notification's id
     * would resurrect one the user just dismissed, and [FAILURE] may carry an
     * error they have not read yet.
     */
    data object UNDO_RESULT : OpensApp {
        override val notificationId = 7_305
        override val openRequestCode = 7_306
    }

    /** Opens the app from a created-mask notification: same target for every mask. */
    data object CREATED_OPEN : OpensApp {
        override val notificationId = 7_307
        override val openRequestCode = 7_308
    }

    /** Silent ongoing progress notification while background Quick Mask creation is in flight. */
    data object CREATING : QuickMaskSlot {
        override val notificationId = 7_309
    }

    /** The Custom mask tile's hand-off to the app; id reserved, never posted as a notification. */
    data object CUSTOM_TILE_HAND_OFF : OpensApp {
        override val notificationId = 7_311
        override val openRequestCode = 7_312
    }

    companion object {
        val all: List<QuickMaskSlot> = listOf(
            TILE_HAND_OFF,
            FAILURE,
            UNDO_RESULT,
            CREATED_OPEN,
            CREATING,
            CUSTOM_TILE_HAND_OFF,
        )
    }
}

/** First id handed to per-mask notifications; far above the fixed 73xx ids above. */
internal const val CREATED_ID_BASE: Int = 100_000

/**
 * Stable per-mask notification id, derived from the mask id so that the Undo
 * receiver (possibly in a recreated process) can cancel exactly this mask's
 * notification. Never collides with the fixed slots; two masks could in theory
 * hash alike, which costs one replaced notification, not a wrong undo (the
 * Undo target travels in the intent, not in this id).
 */
internal fun createdNotificationId(maskId: String): Int =
    CREATED_ID_BASE + (maskId.hashCode() and 0x3FFF_FFFF) % 1_000_000_000

/** Distinct per mask so FLAG_UPDATE_CURRENT never rewrites another mask's Undo target. */
internal fun undoRequestCode(maskId: String): Int = createdNotificationId(maskId)

private const val LABEL_REQUEST_CODE_BASE: Int = 1_100_000_000
private const val OPEN_DETAIL_REQUEST_CODE_BASE: Int = 1_600_000_000
private const val PER_MASK_REQUEST_CODE_SPAN: Int = 500_000_000

/** Distinct per mask and non-overlapping with [undoRequestCode] and [openDetailRequestCode]. */
internal fun labelRequestCode(maskId: String): Int =
    LABEL_REQUEST_CODE_BASE + (maskId.hashCode() and 0x3FFF_FFFF) % PER_MASK_REQUEST_CODE_SPAN

/** Distinct per mask and non-overlapping with [undoRequestCode] and [labelRequestCode]. */
internal fun openDetailRequestCode(maskId: String): Int =
    OPEN_DETAIL_REQUEST_CODE_BASE + (maskId.hashCode() and 0x3FFF_FFFF) % PER_MASK_REQUEST_CODE_SPAN

/** Flags for every PendingIntent here: immutable, so the system cannot rewrite where it goes. */
internal const val QUICK_MASK_PENDING_FLAGS: Int =
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

/**
 * Flags used ONLY on the explicit [QuickMaskLabelReceiver] PendingIntent:
 * `RemoteInput` requires `FLAG_MUTABLE` on Android 12+ so SystemUI can attach
 * the user's inline reply bundle.
 */
internal val QUICK_MASK_LABEL_PENDING_FLAGS: Int
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    } else {
        PendingIntent.FLAG_UPDATE_CURRENT
    }

internal const val EXTRA_QUICK_MASK_ID: String = "quick_mask_id"
internal const val EXTRA_QUICK_MASK_COPIED: String = "com.fastmask.extra.QUICK_MASK_COPIED"
internal const val KEY_QUICK_MASK_LABEL_TEXT: String = "com.fastmask.extra.QUICK_MASK_LABEL_TEXT"

internal const val EXTRA_PENDING_ACTION: String = "com.fastmask.extra.PENDING_ACTION"
internal const val EXTRA_QUICK_MASK_NONCE: String = "com.fastmask.extra.QUICK_MASK_NONCE"

/**
 * Typed pending action attached to [MainActivity] handoff intents when Quick Mask
 * actions must wait behind [com.fastmask.ui.lock.AppLockGate].
 */
internal enum class PendingQuickMaskAction(val wireValue: String) {
    CREATE_MASK("create_mask"),
    OPEN_CREATE("open_create"),
    OPEN_DETAIL("open_detail"),
    REAUTHENTICATE("reauthenticate"),
    OPEN_SETTINGS("open_settings"),
    OPEN_SIGN_IN("open_sign_in");

    companion object {
        fun fromWireValue(value: String?): PendingQuickMaskAction? =
            entries.firstOrNull { it.wireValue == value }
    }
}

internal sealed interface PendingQuickMaskPayload {
    val nonce: String

    data class CreateMask(override val nonce: String) : PendingQuickMaskPayload
    data class OpenCreate(override val nonce: String) : PendingQuickMaskPayload
    data class OpenDetail(val maskId: String, override val nonce: String) : PendingQuickMaskPayload
    data class Reauthenticate(override val nonce: String) : PendingQuickMaskPayload
    data class OpenSettings(override val nonce: String) : PendingQuickMaskPayload
    data class OpenSignIn(override val nonce: String) : PendingQuickMaskPayload
}

/**
 * Bounded, one-time, expiring nonce store for Quick Mask handoffs.
 *
 * [MainActivity] stays `android:exported="true"`, so any app on the device can
 * send it an intent carrying [EXTRA_PENDING_ACTION]. Requiring a random nonce
 * issued by this app and consumed at most once prevents external apps from
 * forging mask creation or replaying an old intent, while persisting issued
 * nonces in app-private [SharedPreferences] lets notification `OPEN_DETAIL`
 * deep links survive Android process death until consumed or expired.
 */
@Singleton
class QuickMaskNonceStore internal constructor(
    private val prefs: SharedPreferences?,
    private val maxEntries: Int = MAX_PENDING_NONCES,
    private val ttlMs: Long = NONCE_TTL_MS,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    internal constructor(
        maxEntries: Int = MAX_PENDING_NONCES,
        ttlMs: Long = NONCE_TTL_MS,
        nowMs: () -> Long = { System.currentTimeMillis() },
    ) : this(
        prefs = null,
        maxEntries = maxEntries,
        ttlMs = ttlMs,
        nowMs = nowMs,
    )

    private val lock = Any()
    private val nonces = LinkedHashMap<String, Long>(maxEntries)
    private var loaded = prefs == null

    fun issue(): String = synchronized(lock) {
        ensureLoadedLocked()
        val now = nowMs()
        val removed = pruneExpiredLocked(now)
        val nonce = UUID.randomUUID().toString()
        nonces[nonce] = now
        while (nonces.size > maxEntries) {
            val eldest = nonces.keys.iterator()
            val evicted = eldest.next()
            eldest.remove()
            removed.add(evicted)
        }
        prefs?.edit()?.apply {
            for (key in removed) remove(key)
            putLong(nonce, now)
            apply()
        }
        nonce
    }

    fun contains(nonce: String?): Boolean {
        if (nonce.isNullOrBlank()) return false
        return synchronized(lock) {
            ensureLoadedLocked()
            val removed = pruneExpiredLocked(nowMs())
            persistRemovalsLocked(removed)
            nonces.containsKey(nonce)
        }
    }

    fun consume(nonce: String?): Boolean {
        if (nonce.isNullOrBlank()) return false
        return synchronized(lock) {
            ensureLoadedLocked()
            val removed = pruneExpiredLocked(nowMs())
            val existed = nonces.remove(nonce) != null
            if (existed) removed.add(nonce)
            persistRemovalsLocked(removed)
            existed
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val stored = prefs?.all ?: return
        val entries = stored.entries
            .mapNotNull { (key, value) ->
                val issuedAt = value as? Long ?: return@mapNotNull null
                key to issuedAt
            }
            .sortedBy { it.second }
        for ((key, issuedAt) in entries) {
            nonces[key] = issuedAt
        }
        val evicted = mutableListOf<String>()
        while (nonces.size > maxEntries) {
            val eldest = nonces.keys.iterator()
            val key = eldest.next()
            eldest.remove()
            evicted.add(key)
        }
        persistRemovalsLocked(evicted)
    }

    private fun pruneExpiredLocked(now: Long): MutableList<String> {
        val removed = mutableListOf<String>()
        val iterator = nonces.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (now - entry.value >= ttlMs) {
                removed.add(entry.key)
                iterator.remove()
            }
        }
        return removed
    }

    private fun persistRemovalsLocked(removed: List<String>) {
        if (removed.isEmpty()) return
        prefs?.edit()?.apply {
            for (key in removed) remove(key)
            apply()
        }
    }

    internal companion object {
        const val MAX_PENDING_NONCES = 32
        const val NONCE_TTL_MS = 24L * 60L * 60L * 1_000L
        private const val PREFS_NAME = "quick_mask_handoff_nonces"
    }
}

internal val QuickMaskHandoffNonces = QuickMaskNonceStore()

internal fun createAppLaunchIntent(context: Context): Intent {
    val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        ?: Intent(context, MainActivity::class.java)
    return launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/**
 * Explicit [MainActivity] launch intent carrying a verified pending Quick Mask
 * action. The nonce is also encoded in the data URI so [Intent.filterEquals]
 * distinguishes pending handoff PendingIntents from plain app-open intents.
 */
internal fun createPendingQuickMaskLaunchIntent(context: Context, nonce: String): Intent =
    createAppLaunchIntent(context)
        .setData(
            Uri.Builder()
                .scheme("fastmask")
                .authority("quickmask-pending")
                .appendPath(nonce)
                .build()
        )
        .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.CREATE_MASK.wireValue)
        .putExtra(EXTRA_QUICK_MASK_NONCE, nonce)

internal fun createAppPendingIntent(context: Context, requestCode: Int): PendingIntent =
    PendingIntent.getActivity(
        context,
        requestCode,
        createAppLaunchIntent(context),
        QUICK_MASK_PENDING_FLAGS,
    )

internal fun createAppPendingIntent(context: Context, slot: QuickMaskSlot.OpensApp): PendingIntent =
    createAppPendingIntent(context, slot.openRequestCode)

internal fun extractPendingQuickMaskPayload(intent: Intent?): PendingQuickMaskPayload? {
    if (intent == null) return null
    val nonce = intent.getStringExtra(EXTRA_QUICK_MASK_NONCE)?.takeIf { it.isNotBlank() } ?: return null
    return when (PendingQuickMaskAction.fromWireValue(intent.getStringExtra(EXTRA_PENDING_ACTION))) {
        PendingQuickMaskAction.CREATE_MASK -> PendingQuickMaskPayload.CreateMask(nonce = nonce)
        PendingQuickMaskAction.OPEN_CREATE -> PendingQuickMaskPayload.OpenCreate(nonce = nonce)
        PendingQuickMaskAction.OPEN_DETAIL -> {
            val maskId = intent.getStringExtra(EXTRA_QUICK_MASK_ID)?.takeIf { it.isNotBlank() } ?: return null
            PendingQuickMaskPayload.OpenDetail(maskId = maskId, nonce = nonce)
        }
        PendingQuickMaskAction.REAUTHENTICATE -> PendingQuickMaskPayload.Reauthenticate(nonce = nonce)
        PendingQuickMaskAction.OPEN_SETTINGS -> PendingQuickMaskPayload.OpenSettings(nonce = nonce)
        PendingQuickMaskAction.OPEN_SIGN_IN -> PendingQuickMaskPayload.OpenSignIn(nonce = nonce)
        null -> null
    }
}

/**
 * Explicit [MainActivity] launch intent carrying a verified one-time nonce to
 * open `NavRoutes.emailDetail` for [maskId] after [com.fastmask.ui.lock.AppLockGate]
 * unlocks. If the process restarted and the nonce expired, [MainActivity] ignores
 * the extra and opens the root mask list safely.
 */
internal fun createOpenDetailLaunchIntent(
    context: Context,
    maskId: String,
    nonce: String,
): Intent =
    createAppLaunchIntent(context)
        .setData(
            Uri.Builder()
                .scheme("fastmask")
                .authority("quickmask-detail")
                .appendPath(maskId)
                .appendPath(nonce)
                .build()
        )
        .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.OPEN_DETAIL.wireValue)
        .putExtra(EXTRA_QUICK_MASK_ID, maskId)
        .putExtra(EXTRA_QUICK_MASK_NONCE, nonce)

/**
 * Explicit [MainActivity] launch intent carrying a verified one-time nonce to
 * open the sign-in flow after [com.fastmask.ui.lock.AppLockGate] unlocks.
 */
internal fun createReauthenticateLaunchIntent(
    context: Context,
    nonce: String,
): Intent =
    createAppLaunchIntent(context)
        .setData(
            Uri.Builder()
                .scheme("fastmask")
                .authority("quickmask-reauth")
                .appendPath(nonce)
                .build()
        )
        .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.REAUTHENTICATE.wireValue)
        .putExtra(EXTRA_QUICK_MASK_NONCE, nonce)

internal fun createOpenDetailPendingIntent(
    context: Context,
    maskId: String,
    nonce: String,
): PendingIntent =
    PendingIntent.getActivity(
        context,
        openDetailRequestCode(maskId),
        createOpenDetailLaunchIntent(context, maskId, nonce),
        QUICK_MASK_PENDING_FLAGS,
    )

/**
 * Explicit [MainActivity] launch intent carrying a verified one-time nonce to
 * open `NavRoutes.createEmail(expandCustom = true)` after
 * [com.fastmask.ui.lock.AppLockGate] unlocks.
 */
internal fun createOpenCreateLaunchIntent(
    context: Context,
    nonce: String,
): Intent =
    createAppLaunchIntent(context)
        .setData(
            Uri.Builder()
                .scheme("fastmask")
                .authority("quickmask-create")
                .appendPath(nonce)
                .build()
        )
        .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.OPEN_CREATE.wireValue)
        .putExtra(EXTRA_QUICK_MASK_NONCE, nonce)

/**
 * Explicit [MainActivity] launch intent carrying a verified one-time nonce to
 * open `NavRoutes.SETTINGS` after [com.fastmask.ui.lock.AppLockGate] unlocks.
 */
internal fun createOpenSettingsLaunchIntent(
    context: Context,
    nonce: String,
): Intent =
    createAppLaunchIntent(context)
        .setData(
            Uri.Builder()
                .scheme("fastmask")
                .authority("quickmask-settings")
                .appendPath(nonce)
                .build()
        )
        .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.OPEN_SETTINGS.wireValue)
        .putExtra(EXTRA_QUICK_MASK_NONCE, nonce)

/**
 * Explicit [MainActivity] launch intent carrying a verified one-time nonce to
 * open `NavRoutes.login(modal = true)` after [com.fastmask.ui.lock.AppLockGate]
 * unlocks.
 */
internal fun createOpenSignInLaunchIntent(
    context: Context,
    nonce: String,
): Intent =
    createAppLaunchIntent(context)
        .setData(
            Uri.Builder()
                .scheme("fastmask")
                .authority("quickmask-sign-in")
                .appendPath(nonce)
                .build()
        )
        .putExtra(EXTRA_PENDING_ACTION, PendingQuickMaskAction.OPEN_SIGN_IN.wireValue)
        .putExtra(EXTRA_QUICK_MASK_NONCE, nonce)

internal fun createOpenSignInPendingIntent(
    context: Context,
    requestCode: Int,
    nonce: String,
): PendingIntent =
    PendingIntent.getActivity(
        context,
        requestCode,
        createOpenSignInLaunchIntent(context, nonce),
        QUICK_MASK_PENDING_FLAGS,
    )

internal fun createOpenSignInPendingIntent(
    context: Context,
    slot: QuickMaskSlot.OpensApp,
    nonce: String,
): PendingIntent =
    createOpenSignInPendingIntent(context, slot.openRequestCode, nonce)

/**
 * Explicit broadcast PendingIntent for inline notification labeling.
 * Uses [QUICK_MASK_LABEL_PENDING_FLAGS] (`FLAG_MUTABLE` on Android 12+) only
 * because `RemoteInput` requires mutability; [QuickMaskLabelReceiver] stays
 * `android:exported="false"`.
 */
internal fun createLabelPendingIntent(
    context: Context,
    maskId: String,
    copied: Boolean,
): PendingIntent =
    PendingIntent.getBroadcast(
        context,
        labelRequestCode(maskId),
        Intent(context, QuickMaskLabelReceiver::class.java)
            .setData(Uri.Builder().scheme("fastmask").authority("quickmask-label").appendPath(maskId).build())
            .putExtra(EXTRA_QUICK_MASK_ID, maskId)
            .putExtra(EXTRA_QUICK_MASK_COPIED, copied),
        QUICK_MASK_LABEL_PENDING_FLAGS,
    )

/**
 * The mask id is also encoded in the data URI: Intent.filterEquals ignores
 * extras, so without it two masks' Undo intents would be the same PendingIntent
 * whenever their request codes happen to match.
 */
internal fun createUndoPendingIntent(context: Context, maskId: String): PendingIntent =
    PendingIntent.getBroadcast(
        context,
        undoRequestCode(maskId),
        Intent(context, QuickMaskUndoReceiver::class.java)
            .setData(Uri.Builder().scheme("fastmask").authority("quickmask-undo").appendPath(maskId).build())
            .putExtra(EXTRA_QUICK_MASK_ID, maskId),
        QUICK_MASK_PENDING_FLAGS,
    )

/**
 * Explicit immutable activity PendingIntent for retrying a failed Quick Mask
 * creation from the failure notification. An activity, not a broadcast: a retry
 * that has to hand off to the app (App Lock, signed out, demo) may only start it
 * from a foreground component (Android 12+ notification trampoline ban).
 * [QuickMaskActivity] stays `android:exported="false"`.
 */
internal fun createRetryPendingIntent(context: Context): PendingIntent =
    PendingIntent.getActivity(
        context,
        QuickMaskSlot.FAILURE.retryRequestCode,
        Intent(context, QuickMaskActivity::class.java)
            .setAction(ACTION_QUICK_MASK_RETRY)
            .setData(Uri.Builder().scheme("fastmask").authority("quickmask-retry").build()),
        QUICK_MASK_PENDING_FLAGS,
    )
