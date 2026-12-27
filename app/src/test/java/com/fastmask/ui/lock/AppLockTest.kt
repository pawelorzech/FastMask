package com.fastmask.ui.lock

import androidx.biometric.AuthenticationRequest
import androidx.biometric.AuthenticationResult
import androidx.biometric.BiometricPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockTest {

    @Test
    fun `buildUnlockAuthRequest configures Class2 strength and DeviceCredential fallback`() {
        val request = buildUnlockAuthRequest("Unlock FastMask")

        assertEquals("Unlock FastMask", request.title)
        assertEquals(AuthenticationRequest.Biometric.Strength.Class2, request.minStrength)
        assertEquals(
            listOf(AuthenticationRequest.Biometric.Fallback.DeviceCredential),
            request.authFallbacks,
        )
    }

    @Test
    fun `handleUnlockAuthResult reports finished before success on AuthenticationResult Success`() {
        val events = mutableListOf<String>()

        handleUnlockAuthResult(
            result = AuthenticationResult.Success(
                crypto = null,
                authType = BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC,
            ),
            onSuccess = { events += "success" },
            onUnavailable = { events += "unavailable" },
            onFinished = { events += "finished" },
        )

        assertEquals(listOf("finished", "success"), events)
    }

    @Test
    fun `handleUnlockAuthResult maps terminal unavailable error codes to onUnavailable`() {
        val unavailableCodes = listOf(
            BiometricPrompt.ERROR_NO_BIOMETRICS,
            BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
            BiometricPrompt.ERROR_HW_NOT_PRESENT,
        )

        unavailableCodes.forEach { code ->
            val events = mutableListOf<String>()
            handleUnlockAuthResult(
                result = AuthenticationResult.Error(code, "Unavailable ($code)"),
                onSuccess = { events += "success" },
                onUnavailable = { events += "unavailable" },
                onFinished = { events += "finished" },
            )
            assertEquals("Expected finished then unavailable for code $code", listOf("finished", "unavailable"), events)
        }
    }

    @Test
    fun `handleUnlockAuthResult finishes without unlocking on user cancellation and other errors`() {
        val nonUnavailableCodes = listOf(
            BiometricPrompt.ERROR_USER_CANCELED,
            BiometricPrompt.ERROR_NEGATIVE_BUTTON,
            BiometricPrompt.ERROR_CANCELED,
            BiometricPrompt.ERROR_LOCKOUT,
        )

        nonUnavailableCodes.forEach { code ->
            val events = mutableListOf<String>()
            handleUnlockAuthResult(
                result = AuthenticationResult.Error(code, "Error ($code)"),
                onSuccess = { events += "success" },
                onUnavailable = { events += "unavailable" },
                onFinished = { events += "finished" },
            )
            assertEquals("Expected only finished for code $code", listOf("finished"), events)
        }
    }

    @Test
    fun `handleUnlockAuthResult finishes without unlocking on CustomFallbackSelected`() {
        val events = mutableListOf<String>()

        handleUnlockAuthResult(
            result = AuthenticationResult.CustomFallbackSelected(
                AuthenticationRequest.Biometric.Fallback.CustomOption("Cancel"),
            ),
            onSuccess = { events += "success" },
            onUnavailable = { events += "unavailable" },
            onFinished = { events += "finished" },
        )

        assertEquals(listOf("finished"), events)
    }

    @Test
    fun `createUnlockPromptLauncher defers when lifecycle is not started`() {
        var deferred = false
        var unavailable = false
        var launchedRequest: AuthenticationRequest? = null

        val launcher = createUnlockPromptLauncher(
            canAuthenticate = { true },
            isStarted = { false },
            launchRequest = { launchedRequest = it },
            onUnavailable = { unavailable = true },
            onDeferred = { deferred = true },
        )

        assertFalse(launcher.launch("Unlock"))
        assertTrue(deferred)
        assertFalse(unavailable)
        assertEquals(null, launchedRequest)
    }

    @Test
    fun `createUnlockPromptLauncher triggers onUnavailable immediately when canAuthenticate is false`() {
        var deferred = false
        var unavailable = false
        var launchedRequest: AuthenticationRequest? = null

        val launcher = createUnlockPromptLauncher(
            canAuthenticate = { false },
            isStarted = { true },
            launchRequest = { launchedRequest = it },
            onUnavailable = { unavailable = true },
            onDeferred = { deferred = true },
        )

        assertTrue(launcher.launch("Unlock"))
        assertFalse(deferred)
        assertTrue(unavailable)
        assertEquals(null, launchedRequest)
    }

    @Test
    fun `createUnlockPromptLauncher launches biometric request when started and available`() {
        var deferred = false
        var unavailable = false
        var launchedRequest: AuthenticationRequest? = null

        val launcher = createUnlockPromptLauncher(
            canAuthenticate = { true },
            isStarted = { true },
            launchRequest = { launchedRequest = it },
            onUnavailable = { unavailable = true },
            onDeferred = { deferred = true },
        )

        assertTrue(launcher.launch("Unlock FastMask"))
        assertFalse(deferred)
        assertFalse(unavailable)
        val biometric = launchedRequest as AuthenticationRequest.Biometric
        assertEquals("Unlock FastMask", biometric.title)
        assertEquals(AuthenticationRequest.Biometric.Strength.Class2, biometric.minStrength)
        assertEquals(
            listOf(AuthenticationRequest.Biometric.Fallback.DeviceCredential),
            biometric.authFallbacks,
        )
    }
}
