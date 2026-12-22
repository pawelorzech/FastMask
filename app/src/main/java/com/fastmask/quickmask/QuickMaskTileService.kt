package com.fastmask.quickmask

import android.app.PendingIntent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import com.fastmask.R
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class QuickMaskTileService : TileService() {

    @Inject
    lateinit var runner: QuickMaskRunner

    override fun onClick() {
        super.onClick()
        unlockAndRun {
            runner.createFromTile { pendingQuickMaskNonce ->
                openAppAndCollapse(pendingQuickMaskNonce)
                true
            }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.label = getString(R.string.quick_mask_tile_label)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_quick_mask)
        tile.state = Tile.STATE_ACTIVE
        tile.updateTile()
    }

    /**
     * Delegates to [TileServiceCompat.startActivityAndCollapse] so the Quick
     * Settings panel collapses consistently across API 26–36 without a manual
     * SDK branch: on API 34+ it launches via the wrapper's immutable
     * [PendingIntent], and on API 26–33 it falls back to the platform `Intent`
     * overload so MainActivity is not hidden under an expanded shade.
     */
    private fun openAppAndCollapse(pendingQuickMaskNonce: String?) {
        val intent = if (pendingQuickMaskNonce != null) {
            createPendingQuickMaskLaunchIntent(this, pendingQuickMaskNonce)
        } else {
            createAppLaunchIntent(this)
        }
        val wrapper = PendingIntentActivityWrapper(
            this,
            QuickMaskSlot.TILE_HAND_OFF.openRequestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT,
            false,
        )
        TileServiceCompat.startActivityAndCollapse(this, wrapper)
    }
}
