package com.fastmask.ui.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.fastmask.BuildConfig
import com.fastmask.R
import com.fastmask.core.platform.openExternalIntent
import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.model.Accent
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.ThemeMode
import com.fastmask.domain.repository.AccentSetting
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.ProRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.ThemeModeSetting
import com.fastmask.domain.repository.WidgetSetting
import com.fastmask.quickmask.createAppLaunchIntent
import com.fastmask.ui.components.expressive.ExpressiveModalBottomSheet
import com.fastmask.ui.accessibility.screenHeading
import com.fastmask.ui.theme.FastMaskTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch

internal sealed interface WidgetOptInGateResult {
    data class ShowSheet(val accountGeneration: Long) : WidgetOptInGateResult
    data object Locked : WidgetOptInGateResult
    data object NotAccount : WidgetOptInGateResult
}

/**
 * Fail-closed gate matching [FastMaskWidgetStateLoader]: any error reading App Lock
 * treats the app as locked, and any error reading session treats the user as signed out.
 */
internal suspend fun evaluateWidgetOptInGate(
    appLockSetting: AppLockSetting,
    sessionRepository: SessionRepository,
): WidgetOptInGateResult {
    val locked = runSuspendCatching { appLockSetting.lockAtLaunch() }.getOrElse { true }
    if (locked) return WidgetOptInGateResult.Locked

    val snapshot = runSuspendCatching { sessionRepository.currentSnapshot() }
        .getOrNull() ?: return WidgetOptInGateResult.NotAccount
    return if (snapshot.session == Session.ACCOUNT) {
        WidgetOptInGateResult.ShowSheet(snapshot.accountGeneration)
    } else {
        WidgetOptInGateResult.NotAccount
    }
}

internal enum class WidgetOptInConfirmResult {
    SAVED,
    WRITE_FAILED,
    LOCKED,
    NOT_ACCOUNT,
}

/**
 * Re-checks App Lock and executes the opt-in write serialized against account transitions
 * for [expectedAccountGeneration], so a stale or suspended confirmation cannot expose
 * addresses after App Lock is armed, sign-out occurs, or another account signs in.
 * Returns [WidgetOptInConfirmResult.WRITE_FAILED] if persisting the preference fails
 * so the caller can keep the sheet open with an error and retry action.
 */
internal suspend fun confirmWidgetOptIn(
    appLockSetting: AppLockSetting,
    sessionRepository: SessionRepository,
    widgetSetting: WidgetSetting,
    widgetUpdater: FastMaskWidgetUpdater,
    expectedAccountGeneration: Long,
): WidgetOptInConfirmResult {
    val locked = runSuspendCatching { appLockSetting.lockAtLaunch() }.getOrElse { true }
    if (locked) {
        widgetUpdater.refreshAll()
        return WidgetOptInConfirmResult.LOCKED
    }

    var writeSucceeded = false
    val ranForAccount = runSuspendCatching {
        sessionRepository.runIfCurrentAccount(expectedAccountGeneration) {
            writeSucceeded = runSuspendCatching { widgetSetting.setShowAddresses(true) }.isSuccess
        }
    }.getOrElse { false }

    if (!ranForAccount) {
        widgetUpdater.refreshAll()
        return WidgetOptInConfirmResult.NOT_ACCOUNT
    }
    if (!writeSucceeded) {
        return WidgetOptInConfirmResult.WRITE_FAILED
    }
    widgetUpdater.refreshAll()
    return WidgetOptInConfirmResult.SAVED
}

/**
 * Translucent, unexported confirmation sheet launched from the expanded widget's
 * [FastMaskWidgetState.CreateOnly] card so signed-in users can opt in to showing
 * addresses on the home screen in place without navigating through Settings.
 */
@AndroidEntryPoint
class WidgetOptInActivity : ComponentActivity() {

    @Inject
    lateinit var appLockSetting: AppLockSetting

    @Inject
    lateinit var sessionRepository: SessionRepository

    @Inject
    lateinit var widgetSetting: WidgetSetting

    @Inject
    lateinit var widgetUpdater: FastMaskWidgetUpdater

    @Inject
    lateinit var accentSetting: AccentSetting

    @Inject
    lateinit var proRepository: ProRepository

    @Inject
    lateinit var themeModeSetting: ThemeModeSetting

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!BuildConfig.DEBUG) {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE,
            )
            window.decorView.filterTouchesWhenObscured = true
        }

        enableEdgeToEdge()

        lifecycleScope.launch {
            when (val gate = evaluateWidgetOptInGate(appLockSetting, sessionRepository)) {
                WidgetOptInGateResult.Locked -> {
                    widgetUpdater.refreshAll()
                    openExternalIntent(this@WidgetOptInActivity, createAppLaunchIntent(this@WidgetOptInActivity))
                    finish()
                }
                WidgetOptInGateResult.NotAccount -> {
                    widgetUpdater.refreshAll()
                    finish()
                }
                is WidgetOptInGateResult.ShowSheet -> {
                    val accountGeneration = gate.accountGeneration
                    setContent {
                        val storedAccent by accentSetting.accent.collectAsStateWithLifecycle(initialValue = Accent.DEFAULT)
                        val proStatus by proRepository.proStatus.collectAsStateWithLifecycle()
                        val accent = storedAccent.shownFor(proStatus)
                        val themeMode by themeModeSetting.themeMode.collectAsStateWithLifecycle(initialValue = ThemeMode.DEFAULT)
                        var confirming by remember { mutableStateOf(false) }
                        var saveError by remember { mutableStateOf(false) }
                        var sheetVisible by remember { mutableStateOf(true) }
                        var openAppOnHidden by remember { mutableStateOf(false) }
                        var finished by remember { mutableStateOf(false) }

                        fun finishOnce() {
                            if (finished) return
                            finished = true
                            if (openAppOnHidden) {
                                openExternalIntent(
                                    this@WidgetOptInActivity,
                                    createAppLaunchIntent(this@WidgetOptInActivity),
                                )
                            }
                            finish()
                        }

                        FastMaskTheme(darkTheme = themeMode.resolveDarkTheme(isSystemInDarkTheme()), accent = accent) {
                            WidgetOptInSheet(
                                visible = sheetVisible,
                                confirming = confirming,
                                saveError = saveError,
                                onConfirm = {
                                    if (confirming || !sheetVisible) return@WidgetOptInSheet
                                    confirming = true
                                    saveError = false
                                    lifecycleScope.launch {
                                        when (
                                            confirmWidgetOptIn(
                                                appLockSetting = appLockSetting,
                                                sessionRepository = sessionRepository,
                                                widgetSetting = widgetSetting,
                                                widgetUpdater = widgetUpdater,
                                                expectedAccountGeneration = accountGeneration,
                                            )
                                        ) {
                                            WidgetOptInConfirmResult.SAVED,
                                            WidgetOptInConfirmResult.NOT_ACCOUNT,
                                            -> {
                                                confirming = false
                                                sheetVisible = false
                                            }
                                            WidgetOptInConfirmResult.LOCKED -> {
                                                openAppOnHidden = true
                                                confirming = false
                                                sheetVisible = false
                                            }
                                            WidgetOptInConfirmResult.WRITE_FAILED -> {
                                                confirming = false
                                                saveError = true
                                            }
                                        }
                                    }
                                },
                                onDismiss = { sheetVisible = false },
                                onHidden = ::finishOnce,
                            )
                        }
                    }
                }
            }
        }
    }

    internal companion object {
        fun intent(context: Context): Intent =
            Intent(context, WidgetOptInActivity::class.java)
                .setData(Uri.Builder().scheme("fastmask").authority("widget-opt-in").build())
    }
}

@Composable
internal fun WidgetOptInSheet(
    confirming: Boolean,
    saveError: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    visible: Boolean = true,
    onHidden: (() -> Unit)? = null,
) {
    ExpressiveModalBottomSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        dismissEnabled = !confirming,
        containerColor = MaterialTheme.colorScheme.surface,
        onHidden = onHidden,
    ) {
        val sheetScope = this
        WidgetOptInSheetContent(
            confirming = confirming,
            saveError = saveError,
            onConfirm = { if (sheetScope.isActive) onConfirm() },
            onDismiss = requestDismiss,
            interactive = isActive,
        )
    }
}

@Composable
internal fun WidgetOptInSheetContent(
    confirming: Boolean,
    saveError: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
) {
    val motion = MaterialTheme.motionScheme
    val errorExpandSpatial = motion.defaultSpatialSpec<IntSize>()
    val errorShrinkSpatial = motion.fastSpatialSpec<IntSize>()
    val errorEnterEffects = motion.defaultEffectsSpec<Float>()
    val errorExitEffects = motion.fastEffectsSpec<Float>()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            .padding(bottom = 24.dp)
            .navigationBarsPadding(),
    ) {
        Text(
            text = stringResource(R.string.settings_widget_addresses_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.screenHeading(),
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.settings_widget_addresses_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        AnimatedVisibility(
            visible = saveError,
            enter = expandVertically(errorExpandSpatial) + fadeIn(errorEnterEffects),
            exit = shrinkVertically(errorShrinkSpatial) + fadeOut(errorExitEffects),
            label = "widgetOptInSaveError",
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.email_detail_error_save),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        Spacer(modifier = Modifier.height(24.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = onDismiss,
                enabled = interactive && !confirming,
                modifier = Modifier.weight(1f),
            ) {
                Text(text = stringResource(R.string.action_cancel))
            }
            Button(
                onClick = onConfirm,
                enabled = interactive && !confirming,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = stringResource(
                        if (saveError) R.string.error_retry else R.string.widget_show_addresses_action,
                    ),
                )
            }
        }
    }
}
