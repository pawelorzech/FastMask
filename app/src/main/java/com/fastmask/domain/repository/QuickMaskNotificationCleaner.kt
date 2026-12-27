package com.fastmask.domain.repository

/**
 * Cancels all active Quick Mask notifications (created-mask, progress, failure,
 * and undo-result slots) when the active account signs out, switches, or enters demo mode.
 */
fun interface QuickMaskNotificationCleaner {
    fun cancelAll()
}
