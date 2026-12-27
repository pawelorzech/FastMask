package com.fastmask.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates FastMask's Baseline Profile (`baseline-prof.txt`) and Startup Profile
 * (`startup-prof.txt`) by tracing cold start through `EMAIL_LIST`, mask list scrolling,
 * `CREATE_EMAIL`, and `EMAIL_DETAIL`.
 *
 * Uses only locale-independent Compose `testTag` resource IDs (exposed via
 * `testTagsAsResourceId = true` in `MainActivity`) and asserts every required
 * destination and interaction so missing selectors fail fast instead of silently
 * profiling only the login screen.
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

            // Fresh installs land on LOGIN; subsequent iterations start in Demo Mode on EMAIL_LIST.
            val landing = requireObject(
                device = device,
                selector = By.res(LANDING_DESTINATION_PATTERN),
                description = "initial destination ($TAG_LOGIN_SCREEN, $TAG_TUTORIAL_OVERLAY, or $TAG_EMAIL_LIST_SCREEN)",
            )

            var checkTutorialOverlay = landing.resourceName == TAG_TUTORIAL_OVERLAY
            if (landing.resourceName == TAG_LOGIN_SCREEN) {
                val demoButton = findLoginDemoButton(device)
                demoButton.click()
                requireObject(
                    device = device,
                    selector = By.res(POST_LOGIN_DESTINATION_PATTERN),
                    description = "destination after entering Demo Mode ($TAG_TUTORIAL_OVERLAY or $TAG_EMAIL_LIST_SCREEN)",
                )
                device.waitForIdle()
                checkTutorialOverlay = true
            }

            // Fresh Demo Mode installs display TutorialOverlay over EMAIL_LIST and clear
            // semantics on the list until skipped.
            if (checkTutorialOverlay) {
                val tutorial = device.wait(
                    Until.findObject(By.res(TAG_TUTORIAL_OVERLAY)),
                    TUTORIAL_SETTLE_TIMEOUT_MS,
                )
                if (tutorial != null) {
                    val skipButton = requireObject(
                        device = device,
                        selector = By.res(TAG_TUTORIAL_SKIP),
                        description = "tutorial skip button ($TAG_TUTORIAL_SKIP)",
                    )
                    skipButton.click()
                    assertTrue(
                        "Expected $TAG_TUTORIAL_OVERLAY to dismiss after clicking $TAG_TUTORIAL_SKIP",
                        device.wait(Until.gone(By.res(TAG_TUTORIAL_OVERLAY)), WAIT_TIMEOUT_MS),
                    )
                    device.waitForIdle()
                }
            }

            // Assert EMAIL_LIST destination and exercise mask list scrolling.
            requireObject(
                device = device,
                selector = By.res(TAG_EMAIL_LIST_SCREEN),
                description = "EMAIL_LIST screen ($TAG_EMAIL_LIST_SCREEN)",
            )
            val maskList = requireObject(
                device = device,
                selector = By.res(TAG_MASK_LIST),
                description = "mask LazyColumn ($TAG_MASK_LIST)",
            )
            maskList.setGestureMargin(device.displayWidth / 5)
            maskList.fling(Direction.DOWN)
            device.waitForIdle()
            maskList.fling(Direction.UP)
            device.waitForIdle()

            // Assert CREATE_EMAIL journey (works whether the FAB is extended or collapsed).
            val createFab = requireObject(
                device = device,
                selector = By.res(TAG_CREATE_MASK_FAB),
                description = "create mask FAB ($TAG_CREATE_MASK_FAB)",
            )
            createFab.click()
            requireObject(
                device = device,
                selector = By.res(TAG_CREATE_EMAIL_SCREEN),
                description = "CREATE_EMAIL screen ($TAG_CREATE_EMAIL_SCREEN)",
            )
            device.waitForIdle()
            device.pressBack()
            requireObject(
                device = device,
                selector = By.res(TAG_EMAIL_LIST_SCREEN),
                description = "EMAIL_LIST screen after leaving CREATE_EMAIL ($TAG_EMAIL_LIST_SCREEN)",
            )
            device.waitForIdle()

            // Assert EMAIL_DETAIL journey.
            val maskRow = requireObject(
                device = device,
                selector = By.res(MASK_ROW_PATTERN),
                description = "mask list row matching ^${TAG_MASK_LIST_ROW_PREFIX}.+",
            )
            maskRow.click()
            requireObject(
                device = device,
                selector = By.res(TAG_EMAIL_DETAIL_SCREEN),
                description = "EMAIL_DETAIL screen ($TAG_EMAIL_DETAIL_SCREEN)",
            )
            device.waitForIdle()

            // On compact viewports, navigate back to EMAIL_LIST; expanded two-pane layouts keep it visible.
            if (!device.hasObject(By.res(TAG_EMAIL_LIST_SCREEN))) {
                device.pressBack()
                requireObject(
                    device = device,
                    selector = By.res(TAG_EMAIL_LIST_SCREEN),
                    description = "EMAIL_LIST screen after leaving EMAIL_DETAIL ($TAG_EMAIL_LIST_SCREEN)",
                )
                device.waitForIdle()
            }
        }
    }

    private fun findLoginDemoButton(device: UiDevice): UiObject2 {
        device.wait(Until.findObject(By.res(TAG_LOGIN_TRY_DEMO)), WAIT_TIMEOUT_MS)?.let { return it }
        device.findObject(By.scrollable(true))?.let { container ->
            container.setGestureMargin(device.displayWidth / 5)
            container.fling(Direction.DOWN)
            device.waitForIdle()
        }
        return requireObject(
            device = device,
            selector = By.res(TAG_LOGIN_TRY_DEMO),
            description = "Login Demo Mode button ($TAG_LOGIN_TRY_DEMO)",
        )
    }

    private fun requireObject(
        device: UiDevice,
        selector: BySelector,
        description: String,
    ): UiObject2 = checkNotNull(device.wait(Until.findObject(selector), WAIT_TIMEOUT_MS)) {
        "BaselineProfileGenerator failed to find $description within ${WAIT_TIMEOUT_MS}ms"
    }

    private companion object {
        const val DEFAULT_PACKAGE_NAME = "com.fastmask"
        const val WAIT_TIMEOUT_MS = 10_000L
        const val TUTORIAL_SETTLE_TIMEOUT_MS = 2_000L

        const val TAG_LOGIN_SCREEN = "login_screen"
        const val TAG_LOGIN_TRY_DEMO = "login_try_demo"
        const val TAG_TUTORIAL_OVERLAY = "tutorial_overlay"
        const val TAG_TUTORIAL_SKIP = "tutorial_skip"
        const val TAG_EMAIL_LIST_SCREEN = "email_list_screen"
        const val TAG_MASK_LIST = "mask_list"
        const val TAG_CREATE_MASK_FAB = "create_mask_fab"
        const val TAG_MASK_LIST_ROW_PREFIX = "mask_list_row_"
        const val TAG_CREATE_EMAIL_SCREEN = "create_email_screen"
        const val TAG_EMAIL_DETAIL_SCREEN = "email_detail_screen"

        val LANDING_DESTINATION_PATTERN: Pattern = Pattern.compile(
            "^($TAG_LOGIN_SCREEN|$TAG_TUTORIAL_OVERLAY|$TAG_EMAIL_LIST_SCREEN)$",
        )
        val POST_LOGIN_DESTINATION_PATTERN: Pattern = Pattern.compile(
            "^($TAG_TUTORIAL_OVERLAY|$TAG_EMAIL_LIST_SCREEN)$",
        )
        val MASK_ROW_PATTERN: Pattern = Pattern.compile(
            "^${TAG_MASK_LIST_ROW_PREFIX}.+$",
        )
    }
}
