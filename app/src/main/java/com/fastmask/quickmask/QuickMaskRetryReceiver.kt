package com.fastmask.quickmask

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class QuickMaskRetryReceiver : BroadcastReceiver() {

    @Inject
    lateinit var runner: QuickMaskRunner

    override fun onReceive(context: Context, intent: Intent) {
        val pendingResult = goAsync()
        dispatch(runner) { pendingResult.finish() }
    }

    internal companion object {
        /** Execution window `BroadcastReceiver.goAsync()` grants before the system raises an ANR. */
        const val GO_ASYNC_BUDGET_MS = 10_000L

        /** Headroom left for `PendingResult.finish()` and scheduling once the retry is abandoned. */
        const val FINISH_MARGIN_MS = 2_000L

        // A dead network would otherwise hold the call for OkHttp's 30-second socket
        // timeouts and blow the goAsync window.
        const val RETRY_TIMEOUT_MS = GO_ASYNC_BUDGET_MS - FINISH_MARGIN_MS

        internal fun dispatch(
            runner: QuickMaskRunner,
            onComplete: () -> Unit,
        ) {
            runner.retry().invokeOnCompletion { onComplete() }
        }
    }
}
