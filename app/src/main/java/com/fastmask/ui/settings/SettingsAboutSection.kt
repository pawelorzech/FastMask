package com.fastmask.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Mail
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.fastmask.R
import com.fastmask.core.platform.openExternalIntent
import kotlinx.coroutines.launch

@Composable
internal fun SettingsAboutSection(
    moreApps: List<MoreApp>,
    snackbarHostState: SnackbarHostState,
    onOpenDialog: (SettingsDialog) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val noAppForLinkMessage = stringResource(R.string.error_no_app_for_link)
    val feedbackSubject = stringResource(R.string.settings_feedback_subject)
    val supportEmail = stringResource(R.string.support_email)

    SettingsSection(title = stringResource(R.string.settings_about_section)) {
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_licenses_title),
                supporting = stringResource(R.string.settings_licenses_description),
                leading = { Icon(Icons.Filled.Description, contentDescription = null) },
                trailing = { ChevronIcon() },
                onClick = { onOpenDialog(SettingsDialog.LICENSES) },
            )
        }
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_rate),
                leading = { Icon(Icons.Filled.Star, contentDescription = null) },
                onClick = {
                    if (!MoreApps.open(context, context.packageName)) {
                        scope.launch { snackbarHostState.showSnackbar(noAppForLinkMessage) }
                    }
                },
            )
        }
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_contact),
                supporting = stringResource(R.string.settings_contact_description),
                leading = { Icon(Icons.Filled.Mail, contentDescription = null) },
                onClick = {
                    val emailIntent = Intent(Intent.ACTION_SENDTO).apply {
                        data = Uri.parse("mailto:")
                        putExtra(Intent.EXTRA_EMAIL, arrayOf(supportEmail))
                        putExtra(Intent.EXTRA_SUBJECT, feedbackSubject)
                    }
                    // No resolveActivity() pre-check: on Android 11+ it is
                    // package-visibility filtered and can report no handler for
                    // mailto: even with a mail app installed.
                    if (!openExternalIntent(context, emailIntent)) {
                        scope.launch { snackbarHostState.showSnackbar(noAppForLinkMessage) }
                    }
                },
            )
        }
        if (moreApps.isNotEmpty()) {
            add { index, count ->
                SettingsRow(
                    index = index,
                    count = count,
                    label = stringResource(R.string.more_apps_title),
                    supporting = stringResource(R.string.more_apps_summary, moreApps.size),
                    leading = { Icon(Icons.Filled.Apps, contentDescription = null) },
                    trailing = { ChevronIcon() },
                    onClick = { onOpenDialog(SettingsDialog.MORE_APPS) },
                )
            }
        }
    }
}
