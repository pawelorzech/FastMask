package com.fastmask.quickmask

import android.annotation.SuppressLint
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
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
            updateTileState(creating = true)
            runner.createFromTile { pendingQuickMaskNonce ->
                openAppAndCollapse(pendingQuickMaskNonce)
                true
            }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        updateTileState(creating = runner.isCreating.value)
        listeningJob?.cancel()
        listeningJob = serviceScope.launch {
            runner.isCreating.drop(1).collect { creating ->
                updateTileState(creating = creating)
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

    private fun updateTileState(creating: Boolean) {
        val tile = qsTile ?: return
        tile.label = getString(R.string.quick_mask_tile_label)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_quick_mask)
        tile.state = if (creating) Tile.STATE_UNAVAILABLE else Tile.STATE_ACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (creating) getString(R.string.quick_mask_creating_subtitle) else null
        }
        tile.updateTile()
    }

    /**
     * Both branches use `startActivityAndCollapse`, because collapsing the
     * shade is the point: a plain `startActivity` on API 26–33 leaves
     * MainActivity running UNDER the still-expanded Quick Settings panel, which
     * the user reads as "the tile did nothing".
     *
     * The `UnsupportedOperationException` that made the Intent overload look
     * unusable is gated on `START_ACTIVITY_NEEDS_PENDING_INTENT`, a compat
     * change `@EnabledSince(targetSdkVersion = UPSIDE_DOWN_CAKE)` that the
     * platform only evaluates on API 34+. Below 34 the deprecated overload is
     * both safe and the only one that exists; on 34+ we hand the platform an
     * immutable PendingIntent instead.
     *
     * Lint's StartActivityAndCollapseDeprecated is version-blind — it flags the
     * call even inside an `SDK_INT < 34` branch, where the PendingIntent
     * overload does not exist to migrate to (it would be a NoSuchMethodError).
     * Suppressed here only, and only for that branch.
     */
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openAppAndCollapse(pendingQuickMaskNonce: String?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = if (pendingQuickMaskNonce != null) {
                createPendingQuickMaskPendingIntent(
                    this,
                    QuickMaskSlot.TILE_HAND_OFF,
                    pendingQuickMaskNonce,
                )
            } else {
                createAppPendingIntent(this, QuickMaskSlot.TILE_HAND_OFF)
            }
            startActivityAndCollapse(pendingIntent)
        } else {
            val intent = if (pendingQuickMaskNonce != null) {
                createPendingQuickMaskLaunchIntent(this, pendingQuickMaskNonce)
            } else {
                createAppLaunchIntent(this)
            }
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
