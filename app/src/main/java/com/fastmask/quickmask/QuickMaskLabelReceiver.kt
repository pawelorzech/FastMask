package com.fastmask.quickmask

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class QuickMaskLabelReceiver : BroadcastReceiver() {

    @Inject
    lateinit var runner: QuickMaskRunner

    override fun onReceive(context: Context, intent: Intent) {
        val pendingResult = goAsync()
        val dispatched = dispatch(intent, runner) { pendingResult.finish() }
        if (!dispatched) {
            pendingResult.finish()
        }
    }

    internal companion object {
        /** Execution window `BroadcastReceiver.goAsync()` grants before the system raises an ANR. */
        const val GO_ASYNC_BUDGET_MS = 10_000L

        /** Headroom left for `PendingResult.finish()` and scheduling once the update is abandoned. */
        const val FINISH_MARGIN_MS = 2_000L

        const val LABEL_TIMEOUT_MS = GO_ASYNC_BUDGET_MS - FINISH_MARGIN_MS

        internal fun dispatch(
            intent: Intent,
            runner: QuickMaskRunner,
            onComplete: () -> Unit,
        ): Boolean {
            val id = intent.getStringExtra(EXTRA_QUICK_MASK_ID)?.takeIf { it.isNotBlank() }
                ?: return false
            val generation = extractAccountGeneration(intent) ?: return false
            val processNonce = extractProcessNonce(intent) ?: return false
            if (processNonce != runner.processNonce) return false
            val copied = intent.getBooleanExtra(EXTRA_QUICK_MASK_COPIED, false)
            val rawInput = RemoteInput.getResultsFromIntent(intent)
                ?.getCharSequence(KEY_QUICK_MASK_LABEL_TEXT)
            runner.label(
                id = id,
                rawInput = rawInput,
                copied = copied,
                expectedGeneration = generation,
                expectedProcessNonce = processNonce,
            ).invokeOnCompletion { onComplete() }
            return true
        }
    }
}
