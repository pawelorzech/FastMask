package com.fastmask.watch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.fastmask.core.ApplicationScope
import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.WatchedMaskAlertNotifier
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

@AndroidEntryPoint
class WatchedMaskDisableReceiver : BroadcastReceiver() {

    @Inject
    lateinit var maskedEmailRepository: MaskedEmailRepository

    @Inject
    lateinit var alertNotifier: WatchedMaskAlertNotifier

    @Inject
    @ApplicationScope
    lateinit var appScope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        val maskId = intent.getStringExtra(EXTRA_WATCH_MASK_ID)?.takeIf { it.isNotBlank() } ?: return
        alertNotifier.cancelAlert(maskId)
        val pendingResult = goAsync()
        appScope.launch {
            try {
                withTimeoutOrNull(DISABLE_TIMEOUT_MS) {
                    runSuspendCatching {
                        maskedEmailRepository.updateMaskedEmail(
                            id = maskId,
                            params = UpdateMaskedEmailParams(state = EmailState.DISABLED),
                        )
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private companion object {
        const val DISABLE_TIMEOUT_MS = 8_000L
    }
}
