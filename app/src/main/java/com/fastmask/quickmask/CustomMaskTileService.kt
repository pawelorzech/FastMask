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

/**
 * Quick Settings tile that collapses the shade and launches [com.fastmask.MainActivity]
 * with a one-time nonce-verified `OPEN_CREATE` handoff so the user lands directly on
 * the expanded custom mask form (gated behind [com.fastmask.ui.lock.AppLockGate] and
 * `Session.ACCOUNT`).
 */
@AndroidEntryPoint
class CustomMaskTileService : TileService() {

    @Inject
    lateinit var nonceStore: QuickMaskNonceStore

    override fun onClick() {
        super.onClick()
        unlockAndRun {
            openCustomCreateAndCollapse()
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        updateTileState()
    }

    private fun updateTileState() {
        val tile = qsTile ?: return
        tile.label = getString(R.string.custom_mask_tile_label)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_custom_mask)
        tile.state = Tile.STATE_ACTIVE
        tile.updateTile()
    }

    internal fun buildLaunchWrapper(): PendingIntentActivityWrapper {
        val intent = createOpenCreateLaunchIntent(this, nonceStore.issue())
        return PendingIntentActivityWrapper(
            this,
            QuickMaskSlot.CUSTOM_TILE_HAND_OFF.openRequestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT,
            false,
        )
    }

    private fun openCustomCreateAndCollapse() {
        TileServiceCompat.startActivityAndCollapse(this, buildLaunchWrapper())
    }
}
