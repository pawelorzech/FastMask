package com.fastmask.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates FastMask's Baseline Profile (`baseline-prof.txt`) and Startup Profile
 * (`startup-prof.txt`) by tracing cold start through `EMAIL_LIST`, mask list scrolling,
 * `CREATE_EMAIL`, and `EMAIL_DETAIL`.
 *
 * Run against a connected emulator or device (API 28+):
 *   ./gradlew :app:generateReleaseBaselineProfile
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() {
        val targetPackage = InstrumentationRegistry.getArguments()
            .getString("targetAppId")
            ?: DEFAULT_PACKAGE_NAME

        rule.collect(
            packageName = targetPackage,
            includeInStartupProfile = true,
        ) {
            pressHome()
            startActivityAndWait()

            // Fresh installs land on LOGIN; enter Demo Mode to reach EMAIL_LIST without credentials.
            val demoButton = device.wait(
                Until.findObject(By.textContains("See how it works")),
                WAIT_TIMEOUT_MS,
            )
            if (demoButton != null) {
                demoButton.click()
                device.waitForIdle()
            }

            // Wait for EMAIL_LIST to render (FAB or demo mask list).
            val createFab = device.wait(
                Until.findObject(By.desc("New mask")),
                WAIT_TIMEOUT_MS,
            ) ?: device.wait(
                Until.findObject(By.desc("Create masked email")),
                WAIT_TIMEOUT_MS,
            )

            // Exercise mask list scrolling.
            device.findObject(By.scrollable(true))?.let { list ->
                list.setGestureMargin(device.displayWidth / 5)
                list.fling(Direction.DOWN)
                device.waitForIdle()
                list.fling(Direction.UP)
                device.waitForIdle()
            }

            // Trace quick-create navigation (CREATE_EMAIL).
            val fab = createFab
                ?: device.findObject(By.desc("New mask"))
                ?: device.findObject(By.desc("Create masked email"))
            if (fab != null) {
                fab.click()
                device.waitForIdle()
                device.pressBack()
                device.waitForIdle()
            }

            // Trace mask detail navigation (EMAIL_DETAIL).
            val maskRow = device.wait(
                Until.findObject(By.textContains("@")),
                WAIT_TIMEOUT_MS,
            )
            if (maskRow != null) {
                maskRow.click()
                device.waitForIdle()
                device.pressBack()
                device.waitForIdle()
            }
        }
    }

    private companion object {
        const val DEFAULT_PACKAGE_NAME = "com.fastmask"
        const val WAIT_TIMEOUT_MS = 5_000L
    }
}
