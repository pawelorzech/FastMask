package com.fastmask.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.fastmask.domain.model.AutoBackupFrequency
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class WorkManagerAutoBackupSchedulerTest {

    private lateinit var context: Context
    private lateinit var workManager: WorkManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val config = Configuration.Builder()
            .setExecutor(SynchronousExecutor())
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
        workManager = WorkManager.getInstance(context)
    }

    @Test
    fun scheduleEnqueuesUniquePeriodicWorkWithBatteryAndStorageConstraints() {
        val scheduler = WorkManagerAutoBackupScheduler(context)

        scheduler.schedule(AutoBackupFrequency.EVERY_TWO_DAYS)

        val infos = workManager.getWorkInfosForUniqueWork(WorkManagerAutoBackupScheduler.WORK_NAME).get()
        assertEquals(1, infos.size)
        val info = infos.single()
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertTrue(info.constraints.requiresBatteryNotLow())
        assertTrue(info.constraints.requiresStorageNotLow())
        assertEquals(TimeUnit.DAYS.toMillis(2), info.periodicityInfo?.repeatIntervalMillis)

        scheduler.schedule(AutoBackupFrequency.WEEKLY)
        val updated = workManager.getWorkInfosForUniqueWork(WorkManagerAutoBackupScheduler.WORK_NAME).get().single()
        assertEquals(TimeUnit.DAYS.toMillis(7), updated.periodicityInfo?.repeatIntervalMillis)

        scheduler.cancel()
        val cancelled = workManager.getWorkInfosForUniqueWork(WorkManagerAutoBackupScheduler.WORK_NAME).get().single()
        assertEquals(WorkInfo.State.CANCELLED, cancelled.state)
    }
}
