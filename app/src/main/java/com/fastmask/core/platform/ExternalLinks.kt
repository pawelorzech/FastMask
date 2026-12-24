package com.fastmask.core.platform

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.fastmask.domain.model.SiteLinkResolver

/**
 * Catches [ActivityNotFoundException] instead of guarding with `resolveActivity`:
 * on Android 11+ package-visibility filtering makes that answer null for working
 * `mailto:` / `https:` handlers, and a silent no-op is never acceptable on a
 * support or legal link.
 */
fun openExternalIntent(context: Context, intent: Intent): Boolean =
    try {
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    }

/**
 * Builds an [Intent.ACTION_VIEW] intent only for validated `http` or `https` URLs,
 * ensuring invalid or non-web URI schemes are never passed to [openExternalIntent].
 */
fun webUrlIntent(rawUrl: String): Intent? {
    val validUrl = SiteLinkResolver.resolveWebUrl(rawUrl) ?: return null
    return Intent(Intent.ACTION_VIEW, Uri.parse(validUrl))
}

/**
 * Builds a system share chooser wrapping [Intent.ACTION_SEND] with only the masked
 * email address as plain text so descriptions, notes, and URLs are never leaked.
 */
fun shareEmailAddressIntent(emailAddress: String, chooserTitle: String? = null): Intent {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, emailAddress)
    }
    return Intent.createChooser(send, chooserTitle)
}
