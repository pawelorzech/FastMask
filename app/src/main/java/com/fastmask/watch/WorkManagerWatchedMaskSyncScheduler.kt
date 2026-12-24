package com.fastmask.watch

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import com.fastmask.core.IoDispatcher
import com.fastmask.domain.model.WatchInterval
import com.fastmask.domain.repository.WatchedMaskSyncScheduler
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WorkManagerWatchedMaskSyncScheduler internal constructor(
    private val workManagerProvider: () -> WorkManager,
    private val ioDispatcher: CoroutineDispatcher,
) : WatchedMaskSyncScheduler {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(
        workManagerProvider = { WorkManager.getInstance(context) },
        ioDispatcher = ioDispatcher,
    )

    override suspend fun schedule(interval: WatchInterval) {
        withContext(ioDispatcher) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<WatchedMaskSyncWorker>(
                interval.minutes,
                TimeUnit.MINUTES,
            )
                .setConstraints(constraints)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    TimeUnit.MILLISECONDS,
                )
                .build()
            workManagerProvider().enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }
    }

    override suspend fun cancel() {
        withContext(ioDispatcher) {
            workManagerProvider().cancelUniqueWork(WORK_NAME)
        }
    }

    companion object {
        const val WORK_NAME: String = "watched_mask_delta_sync"
    }
}
