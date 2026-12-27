package com.fastmask

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.Menu
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.compose.rememberNavController
import com.fastmask.core.runSuspendCatching
import com.fastmask.data.local.AppLockStore
import com.fastmask.data.local.SettingsDataStore
import com.fastmask.domain.model.Accent
import com.fastmask.domain.model.AppLockTimeout
import com.fastmask.domain.model.ThemeMode
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.ProRepository
import com.fastmask.quickmask.NotificationPrompt
import com.fastmask.quickmask.PendingQuickMask
import com.fastmask.quickmask.QuickMaskNonceStore
import com.fastmask.quickmask.QuickMaskRunner
import com.fastmask.ui.adaptive.FastMaskAdaptiveRules
import com.fastmask.ui.adaptive.ProvideFastMaskAdaptiveInfo
import com.fastmask.ui.adaptive.currentFastMaskAdaptiveInfo
import com.fastmask.ui.components.ConfirmDialog
import com.fastmask.ui.lock.AppLockGate
import com.fastmask.ui.lock.AppLockLifecycleObserver
import com.fastmask.ui.lock.LockScreen
import com.fastmask.ui.lock.rememberUnlockPromptLauncher
import com.fastmask.ui.navigation.FastMaskNavHost
import com.fastmask.ui.navigation.PendingShare
import com.fastmask.ui.navigation.RoutePendingQuickMask
import com.fastmask.ui.navigation.RoutePendingShare
import com.fastmask.ui.navigation.openMaskCreate
import com.fastmask.ui.navigation.openMaskDetail
import com.fastmask.ui.routes.NavRoutes
import com.fastmask.ui.theme.FastMaskTheme
import com.fastmask.data.review.ReviewPrompter
import com.fastmask.data.update.AppUpdateController
import com.fastmask.domain.model.AppUpdateUiState
import com.fastmask.ui.update.UpdateReadyDialog
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {

    @Inject
    lateinit var sessionRepository: SessionRepository

    @Inject
    lateinit var maskedEmailRepository: MaskedEmailRepository

    @Inject
    lateinit var settingsDataStore: SettingsDataStore

    @Inject
    lateinit var appLockStore: AppLockStore

    @Inject
    lateinit var proRepository: ProRepository

    @Inject
    lateinit var quickMaskRunner: QuickMaskRunner

    @Inject
    lateinit var quickMaskNonceStore: QuickMaskNonceStore

    private var isReady = false

    // Registered as a field: the Activity Result API requires it before STARTED.
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val notificationPrompt by lazy {
        NotificationPrompt(Build.VERSION.SDK_INT, settingsDataStore, lifecycleScope)
    }

    private var notificationPromptRevision by mutableIntStateOf(0)

    @Inject
    lateinit var appUpdateController: AppUpdateController

    @Inject
    lateinit var reviewPrompter: ReviewPrompter

    private val appUpdateLauncher: ActivityResultLauncher<IntentSenderRequest> =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            appUpdateController.onFlowResult(result.resultCode)
        }

    private val lockGate = AppLockGate()

    /** Latest app-lock preference seen by the UI; null until the first composition. */
    private var appLockEnabledNow: Boolean? = null
    private var appLockTimeoutNow: AppLockTimeout = AppLockTimeout.IMMEDIATE
    private val reviewBlocked = MutableStateFlow(true)
    private val pendingShare = PendingShare()
    private val pendingQuickMask by lazy { PendingQuickMask(quickMaskNonceStore) }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        pendingShare.onCreate(intent, savedInstanceState)
        pendingQuickMask.onCreate(intent, savedInstanceState)

        if (!BuildConfig.DEBUG) {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE,
            )
            window.decorView.filterTouchesWhenObscured = true
        }

        splashScreen.setKeepOnScreenCondition { !isReady }

        enableEdgeToEdge()

        // Reconcile the entitlement against Play every time the app comes to
        // the foreground (Billing guidance): catches PENDING purchases completed
        // while backgrounded, purchases made on another device, and retries a
        // failed acknowledgement — an unacknowledged purchase is auto-refunded
        // by Play after ~3 days, so the retry cadence matters. Deliberately NOT
        // gated on MONETIZATION_ENABLED: the kill-switch hides entry points,
        // but a purchase that was already charged must still get acknowledged.
        lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                lifecycleScope.launch { proRepository.refresh() }
                lifecycleScope.launch {
                    notificationPrompt.load()
                    notificationPromptRevision++
                }
            }
        })

        // On every resume, not only on a cold start: re-enters an interrupted
        // immediate update and notices a download that finished meanwhile.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                appUpdateController.checkAndStart(this@MainActivity, appUpdateLauncher)
            }
        }

        // The create screen has already popped back to the list by the time this fires. The card is
        // held back while the app lock is up, the update restart dialog is showing, or the Quick
        // Mask notification rationale dialog is showing, and re-checked after a short pause so it
        // does not land on top of the new mask's own feedback.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                reviewPrompter.hydrate()
                reviewPrompter.whenReady(reviewBlocked) {
                    delay(REVIEW_DELAY_MS)
                    val blocked = reviewBlocked.value ||
                        ((lockGate.locked || lockGate.checkingResume) && (appLockEnabledNow ?: appLockStore.lockAtLaunch())) ||
                        appUpdateController.state.value == AppUpdateUiState.ReadyToInstall
                    if (reviewPrompter.due.value && !blocked) reviewPrompter.launch(this@MainActivity)
                }
            }
        }

        // Registered before the async startup, not inside setContent: a Home press while startup
        // is still running must be seen too, or restore() would trust a same-process "unlocked"
        // rotation bundle and open the app without the lock. Fold, unfold and rotation trigger
        // ON_STOP on the outgoing instance while the user is still mid-session; only a real
        // backgrounding counts. Before restore() the lock preference is not known yet, so the
        // gate just remembers the stop and restore() then ignores the bundle (lockAtLaunch rules).
        lifecycle.addObserver(
            AppLockLifecycleObserver(
                lockGate = lockGate,
                scope = lifecycleScope,
                readAuthoritativeTimeout = { appLockStore.timeoutAtLaunch() },
                isAppLockEnabledNow = { appLockEnabledNow },
                currentTimeoutNow = { appLockTimeoutNow },
                isChangingConfigurations = { isChangingConfigurations },
                isFinishing = { isFinishing },
            ),
        )

        // The splash stays up until this block has picked the start destination,
        // so a signed-in user never sees Login flash by.
        lifecycleScope.launch {
            // Its own read: a failure of the reads below must not change the lock decision.
            val lockRead = async(Dispatchers.IO) { appLockStore.lockAtLaunch() }
            val timeoutRead = async(Dispatchers.IO) { appLockStore.timeoutAtLaunch() }
            var cachedAccent = Accent.DEFAULT
            var cachedThemeMode = ThemeMode.DEFAULT
            var cachedQuickMaskUsed = false
            val startDestination = runSuspendCatching {
                val signedIn = withContext(Dispatchers.IO) {
                    coroutineScope {
                        // The token check constructs EncryptedSharedPreferences —
                        // Tink + Android Keystore, the slowest read here. Launch it
                        // FIRST so its initialization overlaps the DataStore reads
                        // below instead of queuing behind them on the splash clock.
                        val session = async { sessionRepository.current() }
                        // For the accent: a Pro user's first frame is themed from the cache.
                        val proCached = async { proRepository.awaitCached() }
                        cachedAccent = settingsDataStore.accent.first()
                        cachedThemeMode = settingsDataStore.themeMode.first()
                        cachedQuickMaskUsed = settingsDataStore.quickMaskUsed.first()
                        notificationPrompt.load()
                        proCached.await()
                        session.await().isSignedIn
                    }
                }
                if (signedIn) NavRoutes.EMAIL_LIST else NavRoutes.LOGIN
            }.getOrElse {
                NavRoutes.LOGIN
            }
            // The lock engages from the preference alone, never the entitlement:
            // Pro gates turning it on, so a lapsed purchase cannot disarm a lock
            // the user chose, and turning it off is always allowed.
            val lockAtLaunch = lockRead.await()
            val timeoutAtLaunch = timeoutRead.await()
            appLockEnabledNow = lockAtLaunch
            appLockTimeoutNow = timeoutAtLaunch
            lockGate.restore(
                savedInstanceState = savedInstanceState,
                lockAtLaunch = lockAtLaunch,
                timeoutMillis = timeoutAtLaunch.durationMillis,
            )
            isReady = true

            setContent {
                val proStatus by proRepository.proStatus.collectAsStateWithLifecycle()
                val accentPref by settingsDataStore.accent.collectAsStateWithLifecycle(initialValue = cachedAccent)
                val accent = accentPref.shownFor(proStatus)
                val themeMode by settingsDataStore.themeMode.collectAsStateWithLifecycle(initialValue = cachedThemeMode)
                val darkTheme = themeMode.resolveDarkTheme(isSystemInDarkTheme())
                DisposableEffect(darkTheme) {
                    // The platform's default styles, except that the app's theme decides what is dark.
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme },
                        navigationBarStyle = SystemBarStyle.auto(DEFAULT_LIGHT_SCRIM, DEFAULT_DARK_SCRIM) { darkTheme },
                    )
                    onDispose {}
                }

                val appLockEnabled by appLockStore.appLockEnabled
                    .collectAsStateWithLifecycle(initialValue = lockAtLaunch)
                val appLockTimeout by appLockStore.appLockTimeout
                    .collectAsStateWithLifecycle(initialValue = timeoutAtLaunch)
                val isLocked = lockGate.locked && appLockEnabled
                val isCheckingResume = !isLocked && lockGate.checkingResume && appLockEnabled
                val contentBlocked = isLocked || isCheckingResume
                SideEffect {
                    appLockEnabledNow = appLockEnabled
                    appLockTimeoutNow = appLockTimeout
                }

                ProvideFastMaskAdaptiveInfo {
                FastMaskTheme(darkTheme = darkTheme, accent = accent) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background
                    ) {
                        // The controller lives OUTSIDE the lock gate: a
                        // lock/unlock cycle must not destroy the back stack and
                        // the screen ViewModels (half-typed create form, unsaved
                        // edit). Only the NavHost content is gated.
                        val navController = rememberNavController()
                        val session by sessionRepository.session.collectAsStateWithLifecycle()
                        val accountGeneration by sessionRepository.accountGenerationFlow.collectAsStateWithLifecycle()
                        val signedIn = session.isSignedIn
                        val quickMaskUsed by settingsDataStore.quickMaskUsed
                            .collectAsStateWithLifecycle(initialValue = cachedQuickMaskUsed)
                        var showNotificationRationale by rememberSaveable { mutableStateOf(false) }
                        val updateState by appUpdateController.state.collectAsStateWithLifecycle()

                        SideEffect {
                            reviewBlocked.value = isReviewPromptBlocked(
                                isReady = isReady,
                                locked = contentBlocked,
                                updateState = updateState,
                                notificationRationaleShowing = showNotificationRationale && signedIn && !session.isDemo,
                            )
                        }

                        // Deferred until after first Quick Mask use without notification permission.
                        // Never shows while locked or in demo mode, and presents an in-app rationale
                        // before invoking the OS permission dialog.
                        LaunchedEffect(session, contentBlocked, quickMaskUsed, notificationPromptRevision) {
                            if (!signedIn || session.isDemo || contentBlocked) {
                                showNotificationRationale = false
                            } else if (
                                shouldShowNotificationRationale(
                                    signedIn = signedIn,
                                    locked = contentBlocked,
                                    demoMode = session.isDemo,
                                    quickMaskUsed = quickMaskUsed,
                                )
                            ) {
                                showNotificationRationale = true
                            }
                        }

                        val motion = MaterialTheme.motionScheme
                        val unlockSpatial = motion.defaultSpatialSpec<Float>()
                        val unlockFadeIn = motion.defaultEffectsSpec<Float>()
                        val unlockFadeOut = motion.fastEffectsSpec<Float>()

                        val lockDisplayState = when {
                            isLocked -> LockDisplayState.LOCKED
                            isCheckingResume -> LockDisplayState.CHECKING
                            else -> LockDisplayState.UNLOCKED
                        }
                        AnimatedContent(
                            targetState = lockDisplayState,
                            transitionSpec = {
                                if (initialState == LockDisplayState.LOCKED && targetState == LockDisplayState.UNLOCKED) {
                                    ContentTransform(
                                        targetContentEnter = scaleIn(unlockSpatial, initialScale = 0.94f) + fadeIn(unlockFadeIn),
                                        initialContentExit = scaleOut(unlockSpatial, targetScale = 1.08f) + fadeOut(unlockFadeOut),
                                        targetContentZIndex = -1f,
                                        sizeTransform = null,
                                    )
                                } else {
                                    // Relocking or checking resume covers the screen immediately with zero animation leak.
                                    ContentTransform(
                                        targetContentEnter = EnterTransition.None,
                                        initialContentExit = ExitTransition.None,
                                        targetContentZIndex = 1f,
                                        sizeTransform = null,
                                    )
                                }
                            },
                            label = "lockGate",
                        ) { displayState ->
                            when (displayState) {
                                LockDisplayState.LOCKED -> {
                                    val unlockPromptTitle = stringResource(R.string.app_lock_prompt_title)
                                    val unlockPromptLauncher = rememberUnlockPromptLauncher(lockGate)
                                    LockScreen(
                                        onUnlockClick = {
                                            lockGate.requestUnlock(unlockPromptLauncher, unlockPromptTitle)
                                        },
                                        promptActive = lockGate.promptShowing,
                                        unlocked = lockGate.unlocked || !isLocked,
                                        confirmHaptic = lockGate.unlocked,
                                        onUnlockedAnimationFinished = lockGate::onUnlockAnimationFinished,
                                    )
                                    val lifecycleOwner = LocalLifecycleOwner.current
                                    LaunchedEffect(
                                        lifecycleOwner,
                                        lockGate.autoPromptPending,
                                        unlockPromptLauncher,
                                        unlockPromptTitle,
                                    ) {
                                        if (!lockGate.autoPromptPending) return@LaunchedEffect
                                        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                                            lockGate.consumeAutoPrompt(
                                                launcher = unlockPromptLauncher,
                                                title = unlockPromptTitle,
                                            )
                                        }
                                    }
                                }
                                LockDisplayState.CHECKING -> Unit
                                LockDisplayState.UNLOCKED -> {
                                    val adaptiveInfo = currentFastMaskAdaptiveInfo()
                                    val useWorkspace = FastMaskAdaptiveRules.usesWorkspace(adaptiveInfo)
                                    RoutePendingShare(
                                        pending = pendingShare,
                                        signedIn = signedIn,
                                        locked = false,
                                        navController = navController,
                                        useWorkspace = useWorkspace,
                                        loadCachedMasks = {
                                            maskedEmailRepository.cachedMaskedEmails()?.masks.orEmpty()
                                        },
                                        refreshMasks = {
                                            maskedEmailRepository.getMaskedEmails()
                                        },
                                    )
                                    val rawQuickMaskPostUnlockState by quickMaskRunner.postUnlockState.collectAsStateWithLifecycle()
                                    val quickMaskPostUnlockState = quickMaskRunner.visiblePostUnlockState(
                                        state = rawQuickMaskPostUnlockState,
                                        session = session,
                                        accountGeneration = accountGeneration,
                                    )
                                    LaunchedEffect(rawQuickMaskPostUnlockState, session, accountGeneration) {
                                        quickMaskRunner.discardStalePostUnlockState(
                                            state = rawQuickMaskPostUnlockState,
                                            session = session,
                                            accountGeneration = accountGeneration,
                                        )
                                    }
                                    RoutePendingQuickMask(
                                        pending = pendingQuickMask,
                                        session = session,
                                        locked = false,
                                        onResume = quickMaskRunner::resumeAfterUnlock,
                                        onOpenCreate = {
                                            navController.openMaskCreate(
                                                expandCustom = true,
                                                useWorkspace = useWorkspace,
                                            )
                                        },
                                        onOpenDetail = { maskId ->
                                            navController.openMaskDetail(
                                                maskId = maskId,
                                                useWorkspace = useWorkspace,
                                            )
                                        },
                                        onOpenSignIn = {
                                            navController.navigate(NavRoutes.login(modal = true)) {
                                                launchSingleTop = true
                                            }
                                        },
                                    )
                                    FastMaskNavHost(
                                        navController = navController,
                                        startDestination = startDestination,
                                        quickMaskPostUnlockState = quickMaskPostUnlockState,
                                        onQuickMaskPostUnlockStateConsumed = quickMaskRunner::consumePostUnlockState,
                                    )

                                    // Inside the unlocked branch on purpose: a restart
                                    // prompt must not be the first thing drawn over the
                                    // biometric gate. It reappears on the next check
                                    // anyway, and the download it offers to install is
                                    // not going anywhere.
                                    if (updateState == AppUpdateUiState.ReadyToInstall) {
                                        UpdateReadyDialog(
                                            onInstall = appUpdateController::completeInstall,
                                            onDismiss = appUpdateController::dismissInstallPrompt,
                                        )
                                    } else if (showNotificationRationale && signedIn && !session.isDemo) {
                                        ConfirmDialog(
                                            title = stringResource(R.string.quick_mask_notification_rationale_title),
                                            message = stringResource(R.string.quick_mask_notification_rationale_message),
                                            confirmText = stringResource(R.string.quick_mask_notification_rationale_confirm),
                                            dismissText = stringResource(R.string.quick_mask_notification_rationale_dismiss),
                                            onConfirm = {
                                                showNotificationRationale = false
                                                requestNotificationPermission()
                                            },
                                            onDismiss = {
                                                showNotificationRationale = false
                                                notificationPrompt.onRationaleDismissed()
                                            },
                                            destructive = false,
                                            confirmHaptic = true,
                                            icon = Icons.Outlined.Notifications,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Only a share replaces the launch intent when a share is held behind the lock:
        // a non-share intent must not overwrite an active PendingShare.
        val handledShare = pendingShare.onNewIntent(intent)
        val handledQuickMask = pendingQuickMask.onNewIntent(intent)
        if (handledShare || (handledQuickMask && pendingShare.request == null)) {
            setIntent(intent)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        lockGate.save(outState, isChangingConfigurations)
        pendingShare.save(outState)
        pendingQuickMask.save(outState)
    }

    override fun onProvideKeyboardShortcuts(
        data: MutableList<KeyboardShortcutGroup>?,
        menu: Menu?,
        deviceId: Int,
    ) {
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
        data?.add(
            KeyboardShortcutGroup(
                getString(R.string.shortcuts_group_masks),
                listOf(
                    KeyboardShortcutInfo(getString(R.string.shortcut_new_mask), KeyEvent.KEYCODE_N, KeyEvent.META_CTRL_ON),
                    KeyboardShortcutInfo(getString(R.string.shortcut_search), KeyEvent.KEYCODE_F, KeyEvent.META_CTRL_ON),
                    KeyboardShortcutInfo(getString(R.string.shortcut_copy_selected), KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON),
                    KeyboardShortcutInfo(getString(R.string.shortcut_archive_selected), KeyEvent.KEYCODE_FORWARD_DEL, 0),
                    KeyboardShortcutInfo(getString(R.string.shortcut_close_pane), KeyEvent.KEYCODE_ESCAPE, 0),
                    KeyboardShortcutInfo(getString(R.string.shortcut_next_mask), KeyEvent.KEYCODE_DPAD_DOWN, 0),
                    KeyboardShortcutInfo(getString(R.string.shortcut_previous_mask), KeyEvent.KEYCODE_DPAD_UP, 0),
                ),
            ),
        )
    }

    private fun shouldShowNotificationRationale(
        signedIn: Boolean,
        locked: Boolean,
        demoMode: Boolean,
        quickMaskUsed: Boolean,
    ): Boolean {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        return notificationPrompt.shouldAsk(
            permissionGranted = granted,
            signedIn = signedIn,
            locked = locked,
            demoMode = demoMode,
            quickMaskUsed = quickMaskUsed,
        )
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        // A launcher not registered for this lifecycle state throws.
        val launched = runCatching {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }.isSuccess
        if (launched) {
            notificationPrompt.onPromptLaunched()
        }
    }


    private companion object {
        const val REVIEW_DELAY_MS = 1_500L
        val DEFAULT_LIGHT_SCRIM = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
        val DEFAULT_DARK_SCRIM = Color.argb(0x80, 0x1b, 0x1b, 0x1b)
    }
}

private enum class LockDisplayState {
    LOCKED,
    CHECKING,
    UNLOCKED,
}

internal fun isReviewPromptBlocked(
    isReady: Boolean,
    locked: Boolean,
    updateState: AppUpdateUiState,
    notificationRationaleShowing: Boolean,
): Boolean =
    !isReady ||
        locked ||
        updateState == AppUpdateUiState.ReadyToInstall ||
        notificationRationaleShowing
