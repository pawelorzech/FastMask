@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.fastmask.quickmask

import com.fastmask.R
import com.fastmask.core.ErrorMessages
import com.fastmask.domain.error.StaleAccountException
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.EmailState
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeDefaultPrefixSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakeSessionRepository
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The decision table behind the Quick Settings tile and the launcher shortcut.
 *
 * Both entry points create a mask with a single tap, from outside the app's
 * own UI — which means every guard the app relies on inside the UI has to be
 * re-asserted here. In particular the biometric app lock: the tile sits on the
 * shade above the lock screen, so a tile that creates and copies an address
 * while the app itself is locked would be a straight bypass of MainActivity's
 * P0 gate.
 */
class QuickMaskCreatorTest {

    private fun creator(
        repo: FakeMaskedEmailRepository = FakeMaskedEmailRepository(),
        session: Session = Session.ACCOUNT,
        lock: FakeAppLockSetting = FakeAppLockSetting(),
        defaultPrefix: com.fastmask.domain.repository.DefaultPrefixSetting = FakeDefaultPrefixSetting(),
    ) = QuickMaskCreator(
        sessionRepository = FakeSessionRepository(initial = session),
        appLockSetting = lock,
        maskedEmailRepository = repo,
        defaultPrefixSetting = defaultPrefix,
    )

    // --- gates: nothing may be created behind them --------------------------

    @Test
    fun `signed out tap creates nothing and asks for the app`() = runTest {
        val repo = FakeMaskedEmailRepository()

        val result = creator(repo = repo, session = Session.SIGNED_OUT).create()

        assertEquals(QuickMaskResult.NotSignedIn, result)
        assertEquals(0, repo.createCalls)
    }

    @Test
    fun `demo mode creates nothing even though it counts as signed in`() = runTest {
        val repo = FakeMaskedEmailRepository()

        // A demo mask minted in memory would end up pasted into a real signup form.
        val result = creator(repo = repo, session = Session.DEMO).create()

        assertEquals(QuickMaskResult.DemoMode, result)
        assertEquals(0, repo.createCalls)
    }

    @Test
    fun `armed app lock creates nothing and demands an unlock`() = runTest {
        val repo = FakeMaskedEmailRepository()

        val result = creator(
            repo = repo,
            lock = FakeAppLockSetting(enabled = true),
        ).create()

        assertEquals(QuickMaskResult.LockRequired, result)
        assertEquals(0, repo.createCalls)
    }

    // --- happy path ---------------------------------------------------------

    @Test
    fun `happy path creates exactly one enabled mask with no prefix`() = runTest {
        val repo = FakeMaskedEmailRepository()

        val result = creator(repo = repo).create()

        assertEquals(1, repo.createCalls)
        assertEquals(EmailState.ENABLED, repo.lastCreateParams?.state)
        assertNull("the tile has no way to ask for a prefix", repo.lastCreateParams?.emailPrefix)
        assertEquals(QuickMaskResult.Created(id = "created", email = "created@fastmail.com"), result)
    }

    // --- failures: a concrete reason, never a mystery ------------------------
    //
    // Failed carries the raw cause, not a string resource: the domain layer
    // must not import `com.fastmask.ui`/`R` (Clean Architecture, CLAUDE.md).
    // The assertions below therefore check both halves of the contract — the
    // cause is reported unchanged, AND the mapping the Android layer
    // (QuickMaskRunner) applies to it still yields the message the user was
    // promised. UiErrors is a pure function, so that mapping is checkable here.

    private fun failureCause(result: QuickMaskResult): Throwable {
        assertTrue("expected a failure, got $result", result is QuickMaskResult.Failed)
        return (result as QuickMaskResult.Failed).cause
    }

    private fun messageFor(result: QuickMaskResult): Int =
        ErrorMessages.messageRes(failureCause(result), R.string.error_create_mask)

    @Test
    fun `network failure reports the network message and no address`() = runTest {
        val offline = IOException("offline")
        val repo = FakeMaskedEmailRepository(failure = offline)

        val result = creator(repo = repo).create()

        assertEquals(QuickMaskResult.Failed(offline), result)
        assertSame(offline, failureCause(result))
        assertEquals(R.string.error_network, messageFor(result))
    }

    // --- undo ---------------------------------------------------------------

    @Test
    fun `undo destroys exactly the mask that was just created`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val quickMask = creator(repo = repo)

        val created = quickMask.create() as QuickMaskResult.Created
        val undone = quickMask.undo(created.id)

        assertTrue("undo must report success", undone)
        assertEquals(1, repo.destroyCalls)
        assertEquals("created", repo.lastDestroyId)
    }

    @Test
    fun `undo reports failure when the destroy does not land`() = runTest {
        val repo = FakeMaskedEmailRepository(failure = IOException("offline"))

        assertEquals(false, creator(repo = repo).undo("created"))
        assertEquals(1, repo.destroyCalls)
    }

    @Test
    fun `undo refuses signed out and demo sessions without destroying any mask`() = runTest {
        val signedOutRepo = FakeMaskedEmailRepository()
        val demoRepo = FakeMaskedEmailRepository()

        assertFalse(creator(repo = signedOutRepo, session = Session.SIGNED_OUT).undo("created"))
        assertFalse(creator(repo = demoRepo, session = Session.DEMO).undo("created"))
        assertEquals(0, signedOutRepo.destroyCalls)
        assertEquals(0, demoRepo.destroyCalls)
    }

    @Test
    fun `undo refuses when app lock is enabled without destroying any mask`() = runTest {
        val repo = FakeMaskedEmailRepository()

        val undone = creator(
            repo = repo,
            lock = FakeAppLockSetting(enabled = true),
        ).undo("created")

        assertFalse(undone)
        assertEquals(0, repo.destroyCalls)
    }

    @Test
    fun `create and undo fail closed when reading app lock throws`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val brokenLock = object : com.fastmask.domain.repository.AppLockSetting by FakeAppLockSetting(enabled = false) {
            override suspend fun isAppLockEnabled(): Boolean = throw IOException("storage error")
        }
        val quickMask = QuickMaskCreator(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            appLockSetting = brokenLock,
            maskedEmailRepository = repo,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
        )

        assertEquals(QuickMaskResult.LockRequired, quickMask.create())
        assertFalse(quickMask.undo("created"))
        assertEquals(0, repo.createCalls)
        assertEquals(0, repo.destroyCalls)
    }

    @Test
    fun `undo rejects stale account generation after account switch`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val quickMask = QuickMaskCreator(
            sessionRepository = sessionRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            maskedEmailRepository = repo,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
        )

        val created = quickMask.create() as QuickMaskResult.Created
        assertEquals(sessionRepo.accountGeneration, created.accountGeneration)

        // Switch to a different account (generation advances while session remains ACCOUNT).
        assertTrue(sessionRepo.signIn("token-account-b").isSuccess)

        assertFalse(quickMask.undo(created.id, expectedGeneration = created.accountGeneration))
        assertEquals(0, repo.destroyCalls)

        // Undo with the new active generation succeeds.
        assertTrue(quickMask.undo("mask-b", expectedGeneration = sessionRepo.accountGeneration))
        assertEquals(1, repo.destroyCalls)
        assertEquals("mask-b", repo.lastDestroyId)
    }

    @Test
    fun `account switch during app lock check fails closed without minting a mask in the new account`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val switchingLock = object : com.fastmask.domain.repository.AppLockSetting by FakeAppLockSetting(enabled = false) {
            override suspend fun isAppLockEnabled(): Boolean {
                // Account A -> Account B switch lands while App Lock check is suspended.
                assertTrue(sessionRepo.signIn("token-account-b").isSuccess)
                return false
            }
        }
        val quickMask = QuickMaskCreator(
            sessionRepository = sessionRepo,
            appLockSetting = switchingLock,
            maskedEmailRepository = repo,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
        )

        val result = quickMask.create()

        assertTrue("expected Failed(StaleAccountException), got $result", result is QuickMaskResult.Failed)
        assertTrue((result as QuickMaskResult.Failed).cause is StaleAccountException)
        assertEquals(0, repo.createCalls)
    }

    @Test
    fun `create passes snapshotted accountGeneration to repository`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        assertTrue(sessionRepo.signIn("token-account-a").isSuccess)
        val genA = sessionRepo.accountGeneration
        val quickMask = QuickMaskCreator(
            sessionRepository = sessionRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            maskedEmailRepository = repo,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
        )

        val result = quickMask.create() as QuickMaskResult.Created

        assertEquals(genA, result.accountGeneration)
        assertEquals(genA, repo.lastCreateExpectedGeneration)
    }

    // --- post-unlock creation -----------------------------------------------

    @Test
    fun `createAfterUnlock creates a mask when app lock is enabled and session is account`() = runTest {
        val repo = FakeMaskedEmailRepository()

        val result = creator(
            repo = repo,
            session = Session.ACCOUNT,
            lock = FakeAppLockSetting(enabled = true),
        ).createAfterUnlock()

        assertEquals(1, repo.createCalls)
        assertEquals(QuickMaskResult.Created(id = "created", email = "created@fastmail.com"), result)
    }

    @Test
    fun `createAfterUnlock still rejects signed out and demo sessions`() = runTest {
        val signedOutRepo = FakeMaskedEmailRepository()
        val demoRepo = FakeMaskedEmailRepository()

        assertEquals(
            QuickMaskResult.NotSignedIn,
            creator(
                repo = signedOutRepo,
                session = Session.SIGNED_OUT,
                lock = FakeAppLockSetting(enabled = true),
            ).createAfterUnlock(),
        )
        assertEquals(
            QuickMaskResult.DemoMode,
            creator(
                repo = demoRepo,
                session = Session.DEMO,
                lock = FakeAppLockSetting(enabled = true),
            ).createAfterUnlock(),
        )
        assertEquals(0, signedOutRepo.createCalls)
        assertEquals(0, demoRepo.createCalls)
    }

    // --- default prefix -----------------------------------------------------

    @Test
    fun `create passes sanitized default prefix to repository`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val rawSetting = object : com.fastmask.domain.repository.DefaultPrefixSetting by FakeDefaultPrefixSetting() {
            override suspend fun currentDefaultPrefix(): String = "My_Shop-2026!"
        }

        val result = creator(repo = repo, defaultPrefix = rawSetting).create()

        assertTrue(result is QuickMaskResult.Created)
        assertEquals("my_shop2026", repo.lastCreateParams?.emailPrefix)
    }

    @Test
    fun `create falls back to null prefix when reading default prefix fails`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val brokenPrefix = FakeDefaultPrefixSetting(readFailure = IOException("storage error"))

        val result = creator(repo = repo, defaultPrefix = brokenPrefix).create()

        assertTrue(result is QuickMaskResult.Created)
        assertEquals(1, repo.createCalls)
        assertNull(repo.lastCreateParams?.emailPrefix)
    }

    @Test
    fun `enabling app lock while default prefix read is blocked returns LockRequired without writing`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val lock = FakeAppLockSetting(enabled = false)
        val readEntered = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val blockingPrefix = object : com.fastmask.domain.repository.DefaultPrefixSetting by FakeDefaultPrefixSetting() {
            override suspend fun currentDefaultPrefix(): String {
                readEntered.complete(Unit)
                releaseRead.await()
                return "shop_"
            }
        }
        val quickMask = creator(
            repo = repo,
            lock = lock,
            defaultPrefix = blockingPrefix,
        )

        val deferred = async { quickMask.create() }
        readEntered.await()
        runCurrent()
        assertEquals(0, repo.createCalls)

        lock.setAppLockEnabled(true)
        releaseRead.complete(Unit)

        assertEquals(QuickMaskResult.LockRequired, deferred.await())
        assertEquals(0, repo.createCalls)
    }

    @Test
    fun `createAfterUnlock still creates with default prefix when app lock is enabled across blocked read`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val lock = FakeAppLockSetting(enabled = true)
        val readEntered = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val blockingPrefix = object : com.fastmask.domain.repository.DefaultPrefixSetting by FakeDefaultPrefixSetting() {
            override suspend fun currentDefaultPrefix(): String {
                readEntered.complete(Unit)
                releaseRead.await()
                return "shop_"
            }
        }
        val quickMask = creator(
            repo = repo,
            lock = lock,
            defaultPrefix = blockingPrefix,
        )

        val deferred = async { quickMask.createAfterUnlock() }
        readEntered.await()
        releaseRead.complete(Unit)

        val result = deferred.await()
        assertTrue("expected Created, got $result", result is QuickMaskResult.Created)
        assertEquals(1, repo.createCalls)
        assertEquals("shop_", repo.lastCreateParams?.emailPrefix)
    }

    @Test
    fun `account switch while default prefix read is blocked fails closed without writing`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val readEntered = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val blockingPrefix = object : com.fastmask.domain.repository.DefaultPrefixSetting by FakeDefaultPrefixSetting() {
            override suspend fun currentDefaultPrefix(): String {
                readEntered.complete(Unit)
                releaseRead.await()
                return "shop_"
            }
        }
        val quickMask = QuickMaskCreator(
            sessionRepository = sessionRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            maskedEmailRepository = repo,
            defaultPrefixSetting = blockingPrefix,
        )

        val deferred = async { quickMask.create() }
        readEntered.await()
        assertTrue(sessionRepo.signIn("token-account-b").isSuccess)
        releaseRead.complete(Unit)

        val result = deferred.await()
        assertTrue("expected Failed(StaleAccountException), got $result", result is QuickMaskResult.Failed)
        assertTrue((result as QuickMaskResult.Failed).cause is StaleAccountException)
        assertEquals(0, repo.createCalls)
    }
}
