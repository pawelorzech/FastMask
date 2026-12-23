package com.fastmask.ui.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.fastmask.BuildConfig
import com.fastmask.R
import com.fastmask.core.platform.openExternalIntent
import com.fastmask.core.runSuspendCatching
import com.fastmask.data.local.AppLockStore
import com.fastmask.domain.model.Accent
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.AccentSetting
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.WidgetSetting
import com.fastmask.quickmask.createAppLaunchIntent
import com.fastmask.ui.theme.FastMaskTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch

internal enum class WidgetOptInGateResult {
    SHOW_SHEET,
    LOCKED,
    NOT_ACCOUNT,
}

/**
 * Fail-closed gate matching [FastMaskWidgetStateLoader]: any error reading App Lock
 * treats the app as locked, and any error reading session treats the user as signed out.
 */
internal suspend fun evaluateWidgetOptInGate(
    appLockStore: AppLockStore,
    sessionRepository: SessionRepository,
): WidgetOptInGateResult {
    val locked = runSuspendCatching { appLockStore.lockAtLaunch() }.getOrElse { true }
    if (locked) return WidgetOptInGateResult.LOCKED

    val session = runSuspendCatching { sessionRepository.current() }.getOrElse { Session.SIGNED_OUT }
    return if (session == Session.ACCOUNT) {
        WidgetOptInGateResult.SHOW_SHEET
    } else {
        WidgetOptInGateResult.NOT_ACCOUNT
    }
}

internal enum class WidgetOptInConfirmResult {
    SAVED,
    WRITE_FAILED,
    LOCKED,
    NOT_ACCOUNT,
}

/**
 * Re-checks the fail-closed gate before persisting opt-in so a stale sheet cannot
 * expose addresses if App Lock was armed or the user signed out in the meantime.
 * Returns [WidgetOptInConfirmResult.WRITE_FAILED] if persisting the preference fails
 * so the caller can keep the sheet open with an error and retry action.
 */
internal suspend fun confirmWidgetOptIn(
    appLockStore: AppLockStore,
    sessionRepository: SessionRepository,
    widgetSetting: WidgetSetting,
    widgetUpdater: FastMaskWidgetUpdater,
): WidgetOptInConfirmResult {
    return when (evaluateWidgetOptInGate(appLockStore, sessionRepository)) {
        WidgetOptInGateResult.LOCKED -> {
            widgetUpdater.refreshAll()
            WidgetOptInConfirmResult.LOCKED
        }
        WidgetOptInGateResult.NOT_ACCOUNT -> {
            widgetUpdater.refreshAll()
            WidgetOptInConfirmResult.NOT_ACCOUNT
        }
        WidgetOptInGateResult.SHOW_SHEET -> {
            val persisted = runSuspendCatching { widgetSetting.setShowAddresses(true) }.isSuccess
            if (!persisted) {
                WidgetOptInConfirmResult.WRITE_FAILED
            } else {
                widgetUpdater.refreshAll()
                WidgetOptInConfirmResult.SAVED
            }
        }
    }
}

/**
 * Translucent, unexported confirmation sheet launched from the expanded widget's
 * [FastMaskWidgetState.CreateOnly] card so signed-in users can opt in to showing
 * addresses on the home screen in place without navigating through Settings.
 */
@AndroidEntryPoint
class WidgetOptInActivity : ComponentActivity() {

    @Inject
    lateinit var appLockStore: AppLockStore

    @Inject
    lateinit var sessionRepository: SessionRepository

    @Inject
    lateinit var widgetSetting: WidgetSetting

    @Inject
    lateinit var widgetUpdater: FastMaskWidgetUpdater

    @Inject
    lateinit var accentSetting: AccentSetting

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
            when (evaluateWidgetOptInGate(appLockStore, sessionRepository)) {
                WidgetOptInGateResult.LOCKED -> {
                    widgetUpdater.refreshAll()
                    openExternalIntent(this@WidgetOptInActivity, createAppLaunchIntent(this@WidgetOptInActivity))
                    finish()
                }
                WidgetOptInGateResult.NOT_ACCOUNT -> {
                    widgetUpdater.refreshAll()
                    finish()
                }
                WidgetOptInGateResult.SHOW_SHEET -> {
                    setContent {
                        val accent by accentSetting.accent.collectAsStateWithLifecycle(initialValue = Accent.DEFAULT)
                        var confirming by remember { mutableStateOf(false) }
                        var saveError by remember { mutableStateOf(false) }

                        FastMaskTheme(accent = accent) {
                            WidgetOptInSheet(
                                confirming = confirming,
                                saveError = saveError,
                                onConfirm = {
                                    if (confirming) return@WidgetOptInSheet
                                    confirming = true
                                    saveError = false
                                    lifecycleScope.launch {
                                        when (
                                            confirmWidgetOptIn(
                                                appLockStore = appLockStore,
                                                sessionRepository = sessionRepository,
                                                widgetSetting = widgetSetting,
                                                widgetUpdater = widgetUpdater,
                                            )
                                        ) {
                                            WidgetOptInConfirmResult.SAVED,
                                            WidgetOptInConfirmResult.NOT_ACCOUNT,
                                            -> finish()
                                            WidgetOptInConfirmResult.LOCKED -> {
                                                openExternalIntent(
                                                    this@WidgetOptInActivity,
                                                    createAppLaunchIntent(this@WidgetOptInActivity),
                                                )
                                                finish()
                                            }
                                            WidgetOptInConfirmResult.WRITE_FAILED -> {
                                                confirming = false
                                                saveError = true
                                            }
                                        }
                                    }
                                },
                                onDismiss = { finish() },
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WidgetOptInSheet(
    confirming: Boolean,
    saveError: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
        ) {
            Text(
                text = stringResource(R.string.settings_widget_addresses_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.settings_widget_addresses_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (saveError) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.email_detail_error_save),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Spacer(modifier = Modifier.height(24.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !confirming,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(text = stringResource(R.string.action_cancel))
                }
                Button(
                    onClick = onConfirm,
                    enabled = !confirming,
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
}
