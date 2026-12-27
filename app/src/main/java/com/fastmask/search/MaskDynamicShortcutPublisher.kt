package com.fastmask.search

import android.content.Context
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.fastmask.R
import com.fastmask.domain.model.MaskedEmail
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

interface MaskDynamicShortcutPublisher {
    suspend fun publish(masks: List<MaskedEmail>)
    suspend fun clear()
}

/**
 * Publishes top active masks as dynamic shortcuts via [ShortcutManagerCompat] (API 26+).
 * Static manifest shortcuts (`quick_mask` and `custom_mask` in `shortcuts.xml`) are never altered.
 */
@Singleton
class ShortcutManagerMaskPublisher @Inject constructor(
    @ApplicationContext private val context: Context,
) : MaskDynamicShortcutPublisher {

    override suspend fun publish(masks: List<MaskedEmail>) {
        if (masks.isEmpty()) {
            clear()
            return
        }
        val maxTotal = ShortcutManagerCompat.getMaxShortcutCountPerActivity(context)
        val staticCount = ShortcutManagerCompat.getShortcuts(
            context,
            ShortcutManagerCompat.FLAG_MATCH_MANIFEST,
        ).size
        val availableSlots = (maxTotal - staticCount).coerceIn(0, MAX_DYNAMIC_SHORTCUTS)
        if (availableSlots == 0) {
            clear()
            return
        }

        val icon = IconCompat.createWithResource(context, R.drawable.ic_shortcut_quick_mask)
        val shortcuts = masks
            .sortedWith(
                compareByDescending<MaskedEmail> { it.lastActivityAt?.toEpochMilli() ?: Long.MIN_VALUE }
                    .thenBy { it.id },
            )
            .take(availableSlots)
            .mapIndexed { rank, mask -> buildShortcut(mask, icon, rank) }

        ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
    }

    override suspend fun clear() {
        ShortcutManagerCompat.removeAllDynamicShortcuts(context)
    }

    private fun buildShortcut(
        mask: MaskedEmail,
        icon: IconCompat,
        rank: Int,
    ): ShortcutInfoCompat {
        val shortLabel = shortcutShortLabel(mask)
        val longLabel = shortcutLongLabel(mask, shortLabel)
        return ShortcutInfoCompat.Builder(context, "$SHORTCUT_ID_PREFIX${mask.id}")
            .setShortLabel(shortLabel)
            .setLongLabel(longLabel)
            .setIcon(icon)
            .setRank(rank)
            .setIntent(SearchOpenMaskActivity.intent(context, mask.id))
            .build()
    }

    internal companion object {
        internal const val SHORTCUT_ID_PREFIX = "mask_search_"
        internal const val MAX_DYNAMIC_SHORTCUTS = 10

        internal fun shortcutShortLabel(mask: MaskedEmail): String =
            mask.siteHost?.takeIf { it.isNotBlank() }
                ?: mask.description?.trim()?.takeIf { it.isNotBlank() }
                ?: mask.localPart.ifBlank { mask.email }

        internal fun shortcutLongLabel(mask: MaskedEmail, shortLabel: String): String =
            if (shortLabel.equals(mask.email, ignoreCase = true)) {
                mask.email
            } else {
                "$shortLabel — ${mask.email}"
            }
    }
}
