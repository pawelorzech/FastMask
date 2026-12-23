package com.fastmask.watch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.fastmask.core.ApplicationScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class WatchedMaskDisableReceiver : BroadcastReceiver() {

    @Inject
    lateinit var disableHandler: WatchedMaskDisableHandler

    @Inject
    @ApplicationScope
    lateinit var appScope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        dispatch(intent)
    }

    internal fun dispatch(intent: Intent) {
        val maskId = intent.getStringExtra(EXTRA_WATCH_MASK_ID)?.takeIf { it.isNotBlank() } ?: return
        val accountOwner = intent.getStringExtra(EXTRA_WATCH_OWNER)?.takeIf { it.isNotBlank() } ?: return
        val nonce = intent.getStringExtra(EXTRA_WATCH_DISABLE_NONCE)?.takeIf { it.isNotBlank() } ?: return
        val pendingResult = goAsync()
        appScope.launch {
            try {
                disableHandler.handleDisable(
                    maskId = maskId,
                    accountOwner = accountOwner,
                    nonce = nonce,
                )
            } finally {
                pendingResult?.finish()
            }
        }
    }
}
