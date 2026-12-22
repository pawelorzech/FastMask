package com.fastmask.quickmask

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The quick-create tile copies a masked address and then has to tell the user
 * about it. Posting a notification is the nice way; when the platform will not
 * let us, the caller owes the user a Toast instead. Getting this predicate
 * wrong either drops the message silently or — on Android 13+ without the
 * runtime permission — throws from `notify`.
 */
class QuickMaskPolicyTest {

    private val preTiramisu = 32
    private val tiramisu = QuickMaskPolicy.NOTIFICATION_PERMISSION_SDK
    private val current = 36


    @Test
    fun `below Android 13 the runtime permission is irrelevant`() {
        // checkSelfPermission answers DENIED there for every app: the permission
        // simply does not exist, so honouring it would kill all notifications.
        assertTrue(
            QuickMaskPolicy.canPostNotification(
                sdkInt = preTiramisu,
                notificationsEnabled = true,
                postPermissionGranted = false,
            )
        )
    }

    @Test
    fun `from Android 13 a denied permission means no notify call`() {
        assertFalse(
            QuickMaskPolicy.canPostNotification(
                sdkInt = tiramisu,
                notificationsEnabled = true,
                postPermissionGranted = false,
            )
        )
        assertFalse(
            QuickMaskPolicy.canPostNotification(
                sdkInt = current,
                notificationsEnabled = true,
                postPermissionGranted = false,
            )
        )
    }

    @Test
    fun `from Android 13 a granted permission allows the notification`() {
        assertTrue(
            QuickMaskPolicy.canPostNotification(
                sdkInt = current,
                notificationsEnabled = true,
                postPermissionGranted = true,
            )
        )
    }

    @Test
    fun `notifications switched off for the app beat everything else`() {
        // The user can kill the app's notifications on any version; a granted
        // POST_NOTIFICATIONS does not resurrect them.
        assertFalse(
            QuickMaskPolicy.canPostNotification(
                sdkInt = preTiramisu,
                notificationsEnabled = false,
                postPermissionGranted = true,
            )
        )
        assertFalse(
            QuickMaskPolicy.canPostNotification(
                sdkInt = current,
                notificationsEnabled = false,
                postPermissionGranted = true,
            )
        )
    }

    // --- what may create a mask ---------------------------------------------
    //
    // QuickMaskActivity only creates for OUR OWN action (the second lock behind
    // the unexported manifest entry), so the one thing worth pinning is that the
    // static shortcut still carries that action.

    @Test
    fun `the shortcut action is the one declared in shortcuts xml`() {
        // The static shortcut carries this literal; a rename on one side only
        // would silently downgrade the shortcut to "just open the app".
        assertTrue(
            "shortcuts.xml does not declare $ACTION_QUICK_MASK",
            java.io.File("src/main/res/xml/shortcuts.xml").readText()
                .contains("android:action=\"$ACTION_QUICK_MASK\""),
        )
    }

    // --- per-mask notifications ---------------------------------------------

    @Test
    fun `created notification ids are stable per mask and clear of the fixed slots`() {
        val fixed = QuickMaskSlot.all.map { it.notificationId }.toSet()
        val ids = listOf("m1", "m2", "mask-3", "Mf4a9c2", "").map { createdNotificationId(it) }

        assertEquals(createdNotificationId("m1"), createdNotificationId("m1"))
        assertEquals("ids collide: $ids", ids.size, ids.toSet().size)
        assertTrue(ids.all { it >= CREATED_ID_BASE && it !in fixed })
        assertTrue(ids.all { it >= 0 })
    }

    @Test
    fun `undo request codes differ per mask and never hit a fixed code`() {
        val fixedCodes = QuickMaskSlot.all.mapNotNull { (it as? QuickMaskSlot.OpensApp)?.openRequestCode }
        val codes = listOf("m1", "m2", "m3").map { undoRequestCode(it) }

        assertEquals(codes.size, codes.toSet().size)
        assertTrue(codes.none { it in fixedCodes })
    }

    // --- the slot table ------------------------------------------------------
    //
    // `notify` replaces whatever sits under the same id, and FLAG_UPDATE_CURRENT
    // rewrites the PendingIntent under the same request code. Success, failure
    // and the undo result must never share either, or one erases the other —
    // the "Mask created" notification and its Undo action included.

    @Test
    fun `no two slots share a notification id or a request code`() {
        val ids = QuickMaskSlot.all.map { it.notificationId }
        val codes = QuickMaskSlot.all.flatMap {
            listOfNotNull(
                (it as? QuickMaskSlot.OpensApp)?.openRequestCode,
                (it as? QuickMaskSlot.FAILURE)?.retryRequestCode,
            )
        }

        val failureOpensApp: QuickMaskSlot.OpensApp = QuickMaskSlot.FAILURE
        assertTrue("FAILURE slot must be registered in QuickMaskSlot.all", failureOpensApp in QuickMaskSlot.all)
        assertTrue("CREATING slot must be registered in QuickMaskSlot.all", QuickMaskSlot.CREATING in QuickMaskSlot.all)
        assertEquals("notification ids collide: $ids", ids.size, ids.toSet().size)
        assertEquals("request codes collide: $codes", codes.size, codes.toSet().size)
        assertEquals(
            "ids and request codes are allocated from one block and must not overlap",
            ids.size + codes.size,
            (ids + codes).toSet().size,
        )
    }

    // --- Settings notification action & post-pin rationale -------------------

    @Test
    fun `settings notification action requests permission on API 33+ when unasked or rationale allowed`() {
        assertEquals(
            QuickMaskPolicy.SettingsNotificationAction.REQUEST_PERMISSION,
            QuickMaskPolicy.resolveSettingsNotificationAction(
                sdkInt = tiramisu,
                canPost = false,
                postPermissionGranted = false,
                alreadyAsked = false,
                shouldShowRationale = false,
            ),
        )
        assertEquals(
            QuickMaskPolicy.SettingsNotificationAction.REQUEST_PERMISSION,
            QuickMaskPolicy.resolveSettingsNotificationAction(
                sdkInt = current,
                canPost = false,
                postPermissionGranted = false,
                alreadyAsked = true,
                shouldShowRationale = true,
            ),
        )
    }

    @Test
    fun `settings notification action opens system settings when permanently denied, enabled, or below API 33`() {
        assertEquals(
            QuickMaskPolicy.SettingsNotificationAction.OPEN_SETTINGS,
            QuickMaskPolicy.resolveSettingsNotificationAction(
                sdkInt = current,
                canPost = false,
                postPermissionGranted = false,
                alreadyAsked = true,
                shouldShowRationale = false,
            ),
        )
        assertEquals(
            QuickMaskPolicy.SettingsNotificationAction.OPEN_SETTINGS,
            QuickMaskPolicy.resolveSettingsNotificationAction(
                sdkInt = current,
                canPost = true,
                postPermissionGranted = true,
                alreadyAsked = false,
                shouldShowRationale = false,
            ),
        )
        assertEquals(
            QuickMaskPolicy.SettingsNotificationAction.OPEN_SETTINGS,
            QuickMaskPolicy.resolveSettingsNotificationAction(
                sdkInt = current,
                canPost = false,
                postPermissionGranted = true,
                alreadyAsked = false,
                shouldShowRationale = false,
            ),
        )
        assertEquals(
            QuickMaskPolicy.SettingsNotificationAction.OPEN_SETTINGS,
            QuickMaskPolicy.resolveSettingsNotificationAction(
                sdkInt = preTiramisu,
                canPost = false,
                postPermissionGranted = false,
                alreadyAsked = false,
                shouldShowRationale = false,
            ),
        )
    }

    @Test
    fun `post-pin rationale is offered only on API 33+ for real accounts without POST_NOTIFICATIONS`() {
        assertTrue(
            QuickMaskPolicy.shouldOfferPostPinNotificationRationale(
                sdkInt = tiramisu,
                canPost = false,
                postPermissionGranted = false,
                demoMode = false,
            ),
        )
        assertFalse(
            QuickMaskPolicy.shouldOfferPostPinNotificationRationale(
                sdkInt = tiramisu,
                canPost = false,
                postPermissionGranted = false,
                demoMode = true,
            ),
        )
        assertFalse(
            QuickMaskPolicy.shouldOfferPostPinNotificationRationale(
                sdkInt = preTiramisu,
                canPost = false,
                postPermissionGranted = false,
                demoMode = false,
            ),
        )
        assertFalse(
            QuickMaskPolicy.shouldOfferPostPinNotificationRationale(
                sdkInt = current,
                canPost = true,
                postPermissionGranted = true,
                demoMode = false,
            ),
        )
    }
}
