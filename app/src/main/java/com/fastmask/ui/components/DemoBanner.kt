package com.fastmask.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fastmask.R
import com.fastmask.core.QuietWriteFailure
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.ui.theme.FastMaskTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@Composable
fun DemoBanner(
    onSignInClick: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: DemoBannerViewModel = hiltViewModel(),
) {
    val session by viewModel.session.collectAsState()
    val exiting by viewModel.exitInFlight.collectAsState()
    if (!session.isDemo) return

    val haptic = LocalHapticFeedback.current
    DemoBannerContent(
        onSignInClick = {
            haptic.performHapticFeedback(HapticFeedbackType.Confirm)
            viewModel.exitDemoMode {
                onSignInClick()
            }
        },
        modifier = modifier,
        enabled = !exiting,
    )
}

@Composable
fun DemoBannerContent(
    onSignInClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    // At large font scales the side-by-side layout leaves the text a sliver of width
    // and the banner eats a third of the list, so stack it.
    val stacked = LocalDensity.current.fontScale >= STACKED_FONT_SCALE
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(vertical = if (stacked) 4.dp else 8.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        if (stacked) {
            Column(
                modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
            ) {
                Text(
                    text = stringResource(R.string.demo_banner_text),
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(
                    onClick = onSignInClick,
                    enabled = enabled,
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Login,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.demo_banner_signin),
                        style = MaterialTheme.typography.labelLargeEmphasized,
                    )
                }
            }
            return@Surface
        }
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Science,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
            )
            Text(
                text = stringResource(R.string.demo_banner_text),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onSignInClick, enabled = enabled) {
                Text(
                    text = stringResource(R.string.demo_banner_signin),
                    style = MaterialTheme.typography.labelLargeEmphasized,
                )
            }
        }
    }
}

private const val STACKED_FONT_SCALE = 1.5f

@HiltViewModel
class DemoBannerViewModel
    @Inject
    constructor(
        private val sessionRepository: SessionRepository,
    ) : ViewModel() {
        val session: StateFlow<Session> = sessionRepository.session

        /** Observable so the banner's button is disabled while the sign-out runs. */
        private val _exitInFlight = MutableStateFlow(false)
        val exitInFlight: StateFlow<Boolean> = _exitInFlight.asStateFlow()

        fun exitDemoMode(onDone: () -> Unit) {
            // compareAndSet: two taps in one frame cannot both pass.
            if (!_exitInFlight.compareAndSet(false, true)) return
            viewModelScope.launch(QuietWriteFailure) {
                try {
                    sessionRepository.signOut()
                    onDone()
                } finally {
                    _exitInFlight.value = false
                }
            }
        }
    }

@Preview(name = "Demo banner", showBackground = true)
@Composable
private fun DemoBannerPreview() {
    FastMaskTheme { DemoBannerContent(onSignInClick = {}, modifier = Modifier.padding(horizontal = 16.dp)) }
}

@Preview(name = "Demo banner dark", showBackground = true, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DemoBannerDarkPreview() {
    FastMaskTheme { DemoBannerContent(onSignInClick = {}, modifier = Modifier.padding(horizontal = 16.dp)) }
}
