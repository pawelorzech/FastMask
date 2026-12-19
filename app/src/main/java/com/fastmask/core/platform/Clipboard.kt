package com.fastmask.core.platform

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import com.fastmask.R

/**
 * The clip is flagged sensitive on Android 13+: a masked address is exactly
 * what this app exists to protect, so it must not show up in plaintext in the
 * system clipboard-preview overlay or be treated casually by clipboard history.
 *
 * Never throws (some OEM clipboard implementations do).
 */
fun copyToClipboard(
    context: Context,
    value: String,
): Boolean =
    runCatching {
        val cm =
            context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return@runCatching false
        val clip = ClipData.newPlainText(context.getString(R.string.app_name), value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras =
                PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
        }
        cm.setPrimaryClip(clip)
        true
    }.getOrDefault(false)
