package com.fastmask.ui.list

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.Session
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.ui.theme.FastMaskTheme
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MaskedEmailListAutoCopyUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val appContext: Context
        get() = ApplicationProvider.getApplicationContext()

    private class RecordingHapticFeedback : HapticFeedback {
        val events = mutableListOf<HapticFeedbackType>()
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            events += hapticFeedbackType
        }
    }

    private fun createViewModel(
        repo: FakeMaskedEmailRepository = FakeMaskedEmailRepository(),
    ): MaskedEmailListViewModel = MaskedEmailListViewModel(
        maskedEmailRepository = repo,
        sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
        maskSortSetting = FakeMaskSortSetting(),
        pinnedMasksRepository = FakePinnedMasksRepository(),
        watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
        swipeActionSetting = FakeSwipeActionSetting(),
        savedStateHandle = SavedStateHandle(),
        defaultDispatcher = Dispatchers.Unconfined,
    )

    private fun boundCreated(email: String) = ListResult.Created(
        email = email,
        session = Session.ACCOUNT,
        accountGeneration = 0L,
        accountOwner = null,
        processNonce = com.fastmask.quickmask.QuickMaskProcessSession.nonce,
    )

    @Test
    fun createdResultAutoCopiesWithSensitiveFlagTriggersConfirmHapticAndShowsCopiedSnackbar() {
        val email = "fresh.mask123@fastmail.com"
        val clipboard = appContext.getSystemService(ClipboardManager::class.java)!!
        clipboard.setPrimaryClip(ClipData.newPlainText("seed", "old-value"))

        val haptics = RecordingHapticFeedback()
        val viewModel = createViewModel()
        val createdResult = boundCreated(email)
        var pendingResult by mutableStateOf<ListResult?>(createdResult)
        val consumed = mutableListOf<ListResult>()

        composeRule.setContent {
            CompositionLocalProvider(LocalHapticFeedback provides haptics) {
                FastMaskTheme {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        pendingResult = pendingResult,
                        onResultConsumed = {
                            consumed += it
                            pendingResult = null
                        },
                        viewModel = viewModel,
                    )
                }
            }
        }

        val expectedMessage = appContext.getString(R.string.create_email_created_and_copied, email)
        composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()
        composeRule.onNodeWithText(appContext.getString(R.string.create_email_copy_action))
            .assertDoesNotExist()

        val clip = clipboard.primaryClip
        assertNotNull(clip)
        assertEquals(email, clip!!.getItemAt(0).text.toString())
        assertTrue(
            "Expected ClipDescription.EXTRA_IS_SENSITIVE to be true on Android 13+",
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true,
        )
        assertEquals(listOf(HapticFeedbackType.Confirm), haptics.events)
        assertEquals(listOf(createdResult), consumed)
    }

    @Test
    fun randomCreatedEventAutoCopiesAndShowsCopiedSnackbar() {
        val clipboard = appContext.getSystemService(ClipboardManager::class.java)!!
        clipboard.setPrimaryClip(ClipData.newPlainText("seed", "old-value"))

        val haptics = RecordingHapticFeedback()
        val viewModel = createViewModel()

        composeRule.setContent {
            CompositionLocalProvider(LocalHapticFeedback provides haptics) {
                FastMaskTheme {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        viewModel = viewModel,
                    )
                }
            }
        }

        composeRule.runOnIdle {
            viewModel.createRandomMask()
        }

        val expectedEmail = "created@fastmail.com"
        val expectedMessage = appContext.getString(R.string.create_email_created_and_copied, expectedEmail)
        composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()
        composeRule.onNodeWithText(appContext.getString(R.string.create_email_copy_action))
            .assertDoesNotExist()

        val clip = clipboard.primaryClip
        assertNotNull(clip)
        assertEquals(expectedEmail, clip!!.getItemAt(0).text.toString())
        assertTrue(
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true,
        )
        assertEquals(listOf(HapticFeedbackType.Confirm), haptics.events)
    }

    @Test
    fun clipboardFailureFallsBackToManualCopyActionAndRetriesOnTap() {
        val email = "fallback.mask456@fastmail.com"
        val flakyClipboard = mockk<ClipboardManager>()
        var attempts = 0
        var lastClip: ClipData? = null
        every { flakyClipboard.setPrimaryClip(any()) } answers {
            attempts++
            if (attempts == 1) {
                throw SecurityException("OEM clipboard denied")
            }
            lastClip = firstArg()
        }

        val haptics = RecordingHapticFeedback()
        val viewModel = createViewModel()
        var pendingResult by mutableStateOf<ListResult?>(boundCreated(email))

        composeRule.setContent {
            val baseContext = LocalContext.current
            val failingContext = object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) flakyClipboard else super.getSystemService(name)
            }
            CompositionLocalProvider(
                LocalContext provides failingContext,
                LocalHapticFeedback provides haptics,
            ) {
                FastMaskTheme {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        pendingResult = pendingResult,
                        onResultConsumed = { pendingResult = null },
                        viewModel = viewModel,
                    )
                }
            }
        }

        val fallbackMessage = appContext.getString(R.string.create_email_created, email)
        val copyActionLabel = appContext.getString(R.string.create_email_copy_action)
        composeRule.onNodeWithText(fallbackMessage).assertIsDisplayed()
        composeRule.onNodeWithText(copyActionLabel).assertIsDisplayed()

        // Initial auto-copy failed: no Confirm haptic yet.
        assertEquals(1, attempts)
        assertTrue(haptics.events.isEmpty())

        // Tapping the fallback Copy action retries copyToClipboard and triggers Confirm on success.
        composeRule.onNodeWithText(copyActionLabel).performClick()
        composeRule.waitForIdle()

        verify(exactly = 2) { flakyClipboard.setPrimaryClip(any()) }
        assertNotNull(lastClip)
        assertEquals(email, lastClip!!.getItemAt(0).text.toString())
        assertEquals(listOf(HapticFeedbackType.Confirm), haptics.events)
    }

    @Test
    fun stateRestorationWhileSnackbarVisibleDoesNotDuplicateClipboardWrite() {
        val email = "rotate.mask789@fastmail.com"
        val recordingClipboard = mockk<ClipboardManager>(relaxed = true)
        val haptics = RecordingHapticFeedback()
        val viewModel = createViewModel()
        var pendingResult by mutableStateOf<ListResult?>(boundCreated(email))
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            val baseContext = LocalContext.current
            val wrappedContext = object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) recordingClipboard else super.getSystemService(name)
            }
            CompositionLocalProvider(
                LocalContext provides wrappedContext,
                LocalHapticFeedback provides haptics,
            ) {
                FastMaskTheme {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        pendingResult = pendingResult,
                        onResultConsumed = { pendingResult = null },
                        viewModel = viewModel,
                    )
                }
            }
        }

        val expectedMessage = appContext.getString(R.string.create_email_created_and_copied, email)
        composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()
        verify(exactly = 1) { recordingClipboard.setPrimaryClip(any()) }
        assertEquals(listOf(HapticFeedbackType.Confirm), haptics.events)

        restorationTester.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()
        composeRule.onNodeWithText(appContext.getString(R.string.create_email_copy_action))
            .assertDoesNotExist()
        verify(exactly = 1) { recordingClipboard.setPrimaryClip(any()) }
        assertEquals(listOf(HapticFeedbackType.Confirm), haptics.events)
    }
}
