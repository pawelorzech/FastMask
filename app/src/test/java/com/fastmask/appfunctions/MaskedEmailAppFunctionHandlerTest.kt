package com.fastmask.appfunctions

import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.mask
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MaskedEmailAppFunctionHandlerTest {

    @Test
    fun `creates enabled mask with normalized domain and trimmed description when unlocked and signed in`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
            val appLockSetting = FakeAppLockSetting(enabled = false)
            val maskedEmailRepo = FakeMaskedEmailRepository()
            val handler = MaskedEmailAppFunctionHandler(
                sessionRepository = sessionRepo,
                appLockSetting = appLockSetting,
                maskedEmailRepository = maskedEmailRepo,
                ioDispatcher = dispatcher,
            )

            val result = handler.createMaskedEmail(
                forDomain = "Example.COM/signup?ref=123",
                description = "  Shopping account  ",
            )

            assertEquals(CreatedMaskStatus.CREATED, result.status)
            assertEquals("created@fastmail.com", result.email)
            assertEquals("created", result.id)
            assertEquals("https://example.com", result.forDomain)
            assertEquals("Shopping account", result.description)
            assertEquals(1, maskedEmailRepo.createCalls)
            assertEquals(EmailState.ENABLED, maskedEmailRepo.lastCreateParams?.state)
            assertEquals("https://example.com", maskedEmailRepo.lastCreateParams?.forDomain)
            assertEquals("Shopping account", maskedEmailRepo.lastCreateParams?.description)
        }

    @Test
    fun `creates enabled mask when optional domain and description are omitted or blank`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val maskedEmailRepo = FakeMaskedEmailRepository()
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            appLockSetting = FakeAppLockSetting(enabled = false),
            maskedEmailRepository = maskedEmailRepo,
            ioDispatcher = dispatcher,
        )

        val result = handler.createMaskedEmail(forDomain = "   ", description = "   ")

        assertEquals(CreatedMaskStatus.CREATED, result.status)
        assertEquals("created@fastmail.com", result.email)
        assertNull(result.forDomain)
        assertNull(result.description)
        assertEquals(1, maskedEmailRepo.createCalls)
        assertEquals(EmailState.ENABLED, maskedEmailRepo.lastCreateParams?.state)
        assertNull(maskedEmailRepo.lastCreateParams?.forDomain)
        assertNull(maskedEmailRepo.lastCreateParams?.description)
    }

    @Test
    fun `fails closed with zero JMAP calls when app lock is armed`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val maskedEmailRepo = FakeMaskedEmailRepository(
            emails = listOf(mask(id = "existing", email = "secret@fastmail.com")),
        )
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            appLockSetting = FakeAppLockSetting(enabled = true),
            maskedEmailRepository = maskedEmailRepo,
            ioDispatcher = dispatcher,
        )

        val result = handler.createMaskedEmail(forDomain = "example.com")

        assertEquals(CreatedMaskStatus.LOCKED, result.status)
        assertNull(result.email)
        assertNull(result.id)
        assertNull(result.forDomain)
        assertNull(result.description)
        assertEquals(0, maskedEmailRepo.createCalls)
        assertEquals(0, maskedEmailRepo.getCalls)
    }

    @Test
    fun `fails closed with zero JMAP calls when reading app lock throws a storage error`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val maskedEmailRepo = FakeMaskedEmailRepository()
        val failingLockSetting = object : AppLockSetting {
            override val appLockEnabled: Flow<Boolean> = emptyFlow()
            override suspend fun isAppLockEnabled(): Boolean = throw IOException("storage error")
            override suspend fun setAppLockEnabled(enabled: Boolean) = Unit
            override suspend fun lockAtLaunch(): Boolean = throw IOException("storage error")
        }
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            appLockSetting = failingLockSetting,
            maskedEmailRepository = maskedEmailRepo,
            ioDispatcher = dispatcher,
        )

        val result = handler.createMaskedEmail(forDomain = "example.com")

        assertEquals(CreatedMaskStatus.LOCKED, result.status)
        assertNull(result.email)
        assertEquals(0, maskedEmailRepo.createCalls)
    }

    @Test
    fun `fails closed with zero JMAP calls when user is signed out`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val maskedEmailRepo = FakeMaskedEmailRepository()
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = FakeSessionRepository(initial = Session.SIGNED_OUT),
            appLockSetting = FakeAppLockSetting(enabled = false),
            maskedEmailRepository = maskedEmailRepo,
            ioDispatcher = dispatcher,
        )

        val result = handler.createMaskedEmail(forDomain = "example.com")

        assertEquals(CreatedMaskStatus.SIGNED_OUT, result.status)
        assertNull(result.email)
        assertNull(result.id)
        assertEquals(0, maskedEmailRepo.createCalls)
    }

    @Test
    fun `fails closed with zero JMAP calls when reading session throws a storage error`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val maskedEmailRepo = FakeMaskedEmailRepository()
        val delegate = FakeSessionRepository(initial = Session.ACCOUNT)
        val failingSessionRepo = object : SessionRepository by delegate {
            override suspend fun current(): Session = throw IOException("keystore error")
        }
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = failingSessionRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            maskedEmailRepository = maskedEmailRepo,
            ioDispatcher = dispatcher,
        )

        val result = handler.createMaskedEmail(forDomain = "example.com")

        assertEquals(CreatedMaskStatus.SIGNED_OUT, result.status)
        assertNull(result.email)
        assertEquals(0, maskedEmailRepo.createCalls)
    }

    @Test
    fun `fails closed with zero JMAP calls when app is in demo mode`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val maskedEmailRepo = FakeMaskedEmailRepository()
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = FakeSessionRepository(initial = Session.DEMO),
            appLockSetting = FakeAppLockSetting(enabled = false),
            maskedEmailRepository = maskedEmailRepo,
            ioDispatcher = dispatcher,
        )

        val result = handler.createMaskedEmail(forDomain = "example.com")

        assertEquals(CreatedMaskStatus.DEMO_MODE, result.status)
        assertNull(result.email)
        assertNull(result.id)
        assertEquals(0, maskedEmailRepo.createCalls)
    }

    @Test
    fun `fails closed with zero JMAP calls when forDomain is not a valid web origin`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val maskedEmailRepo = FakeMaskedEmailRepository()
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            appLockSetting = FakeAppLockSetting(enabled = false),
            maskedEmailRepository = maskedEmailRepo,
            ioDispatcher = dispatcher,
        )

        val result = handler.createMaskedEmail(forDomain = "ftp://example.com")

        assertEquals(CreatedMaskStatus.INVALID_DOMAIN, result.status)
        assertNull(result.email)
        assertEquals(0, maskedEmailRepo.createCalls)
    }

    @Test
    fun `returns failed status without leaking exception details when repository fails`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val maskedEmailRepo = FakeMaskedEmailRepository().apply {
            createFailure = IOException("network down")
        }
        val handler = MaskedEmailAppFunctionHandler(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            appLockSetting = FakeAppLockSetting(enabled = false),
            maskedEmailRepository = maskedEmailRepo,
            ioDispatcher = dispatcher,
        )

        val result = handler.createMaskedEmail(forDomain = "example.com")

        assertEquals(CreatedMaskStatus.FAILED, result.status)
        assertNull(result.email)
        assertNull(result.id)
        assertEquals(1, maskedEmailRepo.createCalls)
    }

    @Test
    fun `CreatedMaskResult exposes only status, email, id, forDomain, and description`() {
        val declaredFields = CreatedMaskResult::class.java.declaredFields
            .filterNot { it.isSynthetic || java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name }
            .sorted()

        assertEquals(
            listOf("description", "email", "forDomain", "id", "status"),
            declaredFields,
        )
        assertTrue(
            "Result must never expose token or list fields",
            declaredFields.none { it.contains("token", ignoreCase = true) },
        )
    }
}
