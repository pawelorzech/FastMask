package com.fastmask.ui.settings

import android.content.res.Configuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.tooling.preview.Preview
import com.fastmask.domain.model.Accent
import com.fastmask.domain.model.Language
import com.fastmask.ui.theme.FastMaskTheme

@Composable
private fun SettingsPreviewHost(
    state: SettingsUiState,
    accent: Accent = Accent.DYNAMIC,
) {
    FastMaskTheme(accent = accent) {
        SettingsContent(
            state = state,
            snackbarHostState = remember { SnackbarHostState() },
            onAction = {},
            versionName = "1.0.0",
        )
    }
}

private fun previewState(
    isDemo: Boolean = false,
    isPro: Boolean = false,
    accent: Accent = Accent.DYNAMIC,
    appLockEnabled: Boolean? = false,
    crashReportingEnabled: Boolean? = true,
    widgetShowAddresses: Boolean? = false,
    selectedLanguage: Language? = null,
    exportInFlight: Boolean = false,
) = SettingsUiState(
    isDemo = isDemo,
    isPro = isPro,
    accent = accent,
    appLockEnabled = appLockEnabled,
    crashReportingEnabled = crashReportingEnabled,
    widgetShowAddresses = widgetShowAddresses,
    selectedLanguage = selectedLanguage,
    exportInFlight = exportInFlight,
)

@Preview(name = "Free", showBackground = true, heightDp = 1500)
@Composable
private fun SettingsFreePreview() = SettingsPreviewHost(previewState())

@Preview(
    name = "Free dark",
    showBackground = true,
    heightDp = 1500,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun SettingsFreeDarkPreview() = SettingsPreviewHost(previewState())

@Preview(name = "Pro, plum", showBackground = true, heightDp = 1500)
@Composable
private fun SettingsProPreview() = SettingsPreviewHost(
    previewState(isPro = true, accent = Accent.PLUM, appLockEnabled = true, selectedLanguage = Language.ENGLISH),
    accent = Accent.PLUM,
)

@Preview(
    name = "Pro dark",
    showBackground = true,
    heightDp = 1500,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun SettingsProDarkPreview() = SettingsPreviewHost(
    previewState(isPro = true, accent = Accent.COBALT, exportInFlight = true),
    accent = Accent.COBALT,
)

@Preview(name = "Demo", showBackground = true, heightDp = 1500)
@Composable
private fun SettingsDemoPreview() = SettingsPreviewHost(previewState(isDemo = true))
