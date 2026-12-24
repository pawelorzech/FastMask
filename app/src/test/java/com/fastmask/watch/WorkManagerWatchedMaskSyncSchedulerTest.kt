package com.fastmask.watch

import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.WorkManager
import com.fastmask.domain.model.WatchInterval
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

class WorkManagerWatchedMaskSyncSchedulerTest {

    @Test
    fun `schedule and cancel run on injected IO dispatcher instead of caller main thread`() = runTest {
        val mainExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "test-main-thread")
        }
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "test-io-thread")
        }
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()

        try {
            val providerThreads = mutableListOf<String>()
            val scheduleThread = AtomicReference<String>()
            val cancelThread = AtomicReference<String>()

            val workManager = mockk<WorkManager> {
                every {
                    enqueueUniquePeriodicWork(
                        WorkManagerWatchedMaskSyncScheduler.WORK_NAME,
                        ExistingPeriodicWorkPolicy.UPDATE,
                        any(),
                    )
                } answers {
                    scheduleThread.set(Thread.currentThread().name)
                    mockk(relaxed = true)
                }
                every {
                    cancelUniqueWork(WorkManagerWatchedMaskSyncScheduler.WORK_NAME)
                } answers {
                    cancelThread.set(Thread.currentThread().name)
                    mockk(relaxed = true)
                }
            }

            val scheduler = WorkManagerWatchedMaskSyncScheduler(
                workManagerProvider = {
                    providerThreads += Thread.currentThread().name
                    workManager
                },
                ioDispatcher = ioDispatcher,
            )

            val callerThread = withContext(mainDispatcher) {
                val mainName = Thread.currentThread().name
                scheduler.schedule(WatchInterval.THIRTY_MINUTES)
                scheduler.cancel()
                mainName
            }

            assertEquals("test-main-thread", callerThread)
            assertEquals(listOf("test-io-thread", "test-io-thread"), providerThreads)
            assertEquals("test-io-thread", scheduleThread.get())
            assertEquals("test-io-thread", cancelThread.get())
            assertNotEquals(callerThread, scheduleThread.get())
            assertNotEquals(callerThread, cancelThread.get())

            verify(exactly = 1) {
                workManager.enqueueUniquePeriodicWork(
                    WorkManagerWatchedMaskSyncScheduler.WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    any(),
                )
            }
            verify(exactly = 1) {
                workManager.cancelUniqueWork(WorkManagerWatchedMaskSyncScheduler.WORK_NAME)
            }
        } finally {
            mainDispatcher.close()
            ioDispatcher.close()
            mainExecutor.shutdownNow()
            ioExecutor.shutdownNow()
        }
    }
}
