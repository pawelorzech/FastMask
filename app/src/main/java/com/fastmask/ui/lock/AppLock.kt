package com.fastmask.ui.lock

import android.content.Context
import androidx.biometric.AuthenticationRequest
import androidx.biometric.AuthenticationResult
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.biometric.compose.rememberAuthenticationLauncher
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner

private const val ALLOWED_AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

fun canUseAppLock(context: Context): Boolean =
    BiometricManager.from(context)
        .canAuthenticate(ALLOWED_AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

internal fun buildUnlockAuthRequest(title: String): AuthenticationRequest.Biometric =
    AuthenticationRequest.Biometric.Builder(
        title,
        AuthenticationRequest.Biometric.Fallback.DeviceCredential,
    )
        .setMinStrength(AuthenticationRequest.Biometric.Strength.Class2)
        .build()

internal fun handleUnlockAuthResult(
    result: AuthenticationResult,
    onSuccess: () -> Unit,
    onUnavailable: () -> Unit,
    onFinished: () -> Unit,
) {
    // Terminal: the system has dismissed the prompt, so report before branching.
    // onAuthAttemptFailed (a wrong finger) is deliberately not overridden:
    // the prompt stays up and must not be released.
    onFinished()
    when (result) {
        is AuthenticationResult.Success -> onSuccess()
        is AuthenticationResult.Error -> {
            when (result.errorCode) {
                BiometricPrompt.ERROR_NO_BIOMETRICS,
                BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
                BiometricPrompt.ERROR_HW_NOT_PRESENT,
                -> onUnavailable()
                else -> Unit
            }
        }
        is AuthenticationResult.CustomFallbackSelected -> Unit
    }
}

internal fun createUnlockPromptLauncher(
    canAuthenticate: () -> Boolean,
    isStarted: () -> Boolean,
    launchRequest: (AuthenticationRequest) -> Unit,
    onUnavailable: () -> Unit,
    onDeferred: () -> Unit,
): UnlockPromptLauncher = UnlockPromptLauncher { title ->
    if (!isStarted()) {
        onDeferred()
        return@UnlockPromptLauncher false
    }
    if (!canAuthenticate()) {
        onUnavailable()
        return@UnlockPromptLauncher true
    }
    launchRequest(buildUnlockAuthRequest(title))
    true
}

@Composable
fun rememberUnlockPromptLauncher(
    lockGate: AppLockGate,
): UnlockPromptLauncher {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentLockGate by rememberUpdatedState(lockGate)
    val authLauncher = rememberAuthenticationLauncher { result ->
        currentLockGate.onAuthenticationResult(result)
    }
    return remember(context, lifecycleOwner, authLauncher) {
        createUnlockPromptLauncher(
            canAuthenticate = { canUseAppLock(context) },
            isStarted = { lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) },
            launchRequest = authLauncher::launch,
            onUnavailable = {
                currentLockGate.onAuthenticationFinished()
                currentLockGate.onAuthenticationUnavailable()
            },
            onDeferred = {
                currentLockGate.onAuthenticationFinished()
            },
        )
    }
}
