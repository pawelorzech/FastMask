package com.fastmask.quickmask

import android.app.PendingIntent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import com.fastmask.R
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

@AndroidEntryPoint
class QuickMaskTileService : TileService() {

    @Inject
    lateinit var runner: QuickMaskRunner

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listeningJob: Job? = null

    override fun onClick() {
        super.onClick()
        unlockAndRun {
            if (runner.isCreating.value) return@unlockAndRun
            updateTileState(QuickMaskTileState.CREATING)
            runner.createFromTile { target ->
                openAppAndCollapse(target)
                true
            }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        updateTileState(runner.tileState.value)
        listeningJob?.cancel()
        listeningJob = serviceScope.launch {
            runner.tileState.drop(1).collect { state ->
                updateTileState(state)
            }
        }
    }

    override fun onStopListening() {
        listeningJob?.cancel()
        listeningJob = null
        super.onStopListening()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun updateTileState(state: QuickMaskTileState) {
        val tile = qsTile ?: return
        tile.label = getString(R.string.quick_mask_tile_label)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_quick_mask)
        tile.state = if (state == QuickMaskTileState.CREATING) Tile.STATE_UNAVAILABLE else Tile.STATE_ACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when (state) {
                QuickMaskTileState.IDLE -> null
                QuickMaskTileState.CREATING -> getString(R.string.quick_mask_creating_subtitle)
                QuickMaskTileState.COPIED -> getString(R.string.quick_mask_copied_subtitle)
                QuickMaskTileState.CREATED -> getString(R.string.quick_mask_created_title)
            }
        }
        tile.updateTile()
    }

    /**
     * Delegates to [TileServiceCompat.startActivityAndCollapse] so the Quick
     * Settings panel collapses consistently across API 26–36 without a manual
     * SDK branch: on API 34+ it launches via the wrapper's immutable
     * [PendingIntent], and on API 26–33 it falls back to the platform `Intent`
     * overload so MainActivity is not hidden under an expanded shade.
     */
    private fun openAppAndCollapse(target: AppHandOffTarget) {
        val intent = when (target) {
            AppHandOffTarget.OpenApp -> createAppLaunchIntent(this)
            is AppHandOffTarget.CreateMask -> createPendingQuickMaskLaunchIntent(this, target.nonce)
            is AppHandOffTarget.OpenSignIn -> createOpenSignInLaunchIntent(this, target.nonce)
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
