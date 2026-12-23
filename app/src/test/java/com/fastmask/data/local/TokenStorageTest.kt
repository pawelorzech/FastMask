package com.fastmask.data.local

import com.fastmask.data.api.JmapApi
import com.fastmask.data.api.MaskedEmailGetResponse
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import com.fastmask.data.repository.MaskedEmailRepositoryImpl
import com.fastmask.data.session.SessionRepositoryImpl
import com.fastmask.data.session.SessionStore
import com.fastmask.domain.model.Session
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.GeneralSecurityException
import java.security.ProviderException
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator

class TokenStorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun testCrypto(): AesGcmCrypto {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return AesGcmEnvelopeCipher(keyProvider = { key })
    }

    private class CountingCrypto(
        private val delegate: AesGcmCrypto,
    ) : AesGcmCrypto {
        var encryptCount = 0
        var decryptCount = 0

        override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
            encryptCount++
            return delegate.encrypt(plaintext, associatedData)
        }

        override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray {
            decryptCount++
            return delegate.decrypt(envelope, associatedData)
        }

        override fun hasEnvelopeHeader(bytes: ByteArray): Boolean =
            delegate.hasEnvelopeHeader(bytes)
    }

    private class FakeLegacyTokenStore(
        var token: String? = null,
        var present: Boolean = token != null,
        var failOnRead: Boolean = false,
    ) : LegacyTokenStore {
        var hasLegacyStoreCount = 0
        var deleteCount = 0

        override fun hasLegacyStore(): Boolean {
            hasLegacyStoreCount++
            return present
        }

        override fun readToken(): String? {
            if (failOnRead) throw GeneralSecurityException("Corrupt legacy prefs")
            return token
        }

        override fun deleteLegacyStore() {
            deleteCount++
            present = false
            token = null
        }
    }

    @Test
    fun saveGetHasAndClearRoundTrip() {
        val dir = tempFolder.newFolder("files")
        val storage = TokenStorage(dir, testCrypto(), FakeLegacyTokenStore())

        assertFalse(storage.hasToken())
        assertNull(storage.getToken())

        storage.saveToken("fmu1-test-token")

        assertTrue(storage.hasToken())
        assertEquals("fmu1-test-token", storage.getToken())

        storage.clearToken()

        assertFalse(storage.hasToken())
        assertNull(storage.getToken())
        assertFalse(File(dir, TokenStorage.FILE_NAME).exists())
    }

    @Test
    fun tokenNeverAppearsInPlaintextOnDisk() {
        val dir = tempFolder.newFolder("files")
        val crypto = testCrypto()
        val storage = TokenStorage(dir, crypto, FakeLegacyTokenStore())

        storage.saveToken("fmu1-super-secret-token")

        val file = File(dir, TokenStorage.FILE_NAME)
        assertTrue(file.exists())
        val raw = file.readBytes()
        assertTrue(crypto.hasEnvelopeHeader(raw))
        assertEquals(-1, raw.toString(Charsets.ISO_8859_1).indexOf("fmu1-super-secret-token"))
    }

    @Test
    fun tokenPersistsAcrossFreshInstanceRestart() {
        val dir = tempFolder.newFolder("files")
        val crypto = testCrypto()

        TokenStorage(dir, crypto, FakeLegacyTokenStore()).saveToken("fmu1-persisted")

        val restarted = TokenStorage(dir, crypto, FakeLegacyTokenStore())
        assertEquals("fmu1-persisted", restarted.getToken())
    }

    @Test
    fun lazyMigrationOnReadWritesNewFileAndDeletesLegacyStore() {
        val dir = tempFolder.newFolder("files")
        val crypto = testCrypto()
        val legacy = FakeLegacyTokenStore(token = "fmu1-legacy-token")
        val storage = TokenStorage(dir, crypto, legacy)

        assertEquals("fmu1-legacy-token", storage.getToken())
        assertFalse("Legacy store should be deleted after verified migration", legacy.present)
        assertEquals(1, legacy.deleteCount)
        assertTrue(File(dir, TokenStorage.FILE_NAME).exists())

        // Fresh instance with no legacy store reads back from the migrated file.
        val restarted = TokenStorage(dir, crypto, FakeLegacyTokenStore())
        assertEquals("fmu1-legacy-token", restarted.getToken())
    }

    @Test
    fun lazyMigrationPreservesLegacyStoreIfNewWriteFails() {
        val dir = tempFolder.newFolder("files")
        val failingCrypto = object : AesGcmCrypto {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                throw GeneralSecurityException("Keystore temporarily unavailable")
            }

            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray {
                throw GeneralSecurityException("Not used")
            }

            override fun hasEnvelopeHeader(bytes: ByteArray): Boolean = false
        }
        val legacy = FakeLegacyTokenStore(token = "fmu1-legacy-token")
        val storage = TokenStorage(dir, failingCrypto, legacy)

        assertEquals("fmu1-legacy-token", storage.getToken())
        assertTrue("Legacy store must remain intact if migration fails", legacy.present)
        assertEquals(0, legacy.deleteCount)
        assertFalse(File(dir, TokenStorage.FILE_NAME).exists())
    }

    @Test
    fun corruptTokenFileClearsStoreAndReturnsNull() {
        val dir = tempFolder.newFolder("files")
        val crypto = testCrypto()
        TokenStorage(dir, crypto, FakeLegacyTokenStore()).saveToken("fmu1-good")

        val file = File(dir, TokenStorage.FILE_NAME)
        file.writeBytes(ByteArray(48) { 0x5A })

        val restarted = TokenStorage(dir, crypto, FakeLegacyTokenStore())
        assertNull(restarted.getToken())
        assertFalse("Corrupt token file should be deleted", file.exists())
        assertFalse(restarted.hasToken())
    }

    @Test
    fun corruptLegacyStoreDeletesLegacyAndReturnsNull() {
        val dir = tempFolder.newFolder("files")
        val legacy = FakeLegacyTokenStore(present = true, failOnRead = true)
        val storage = TokenStorage(dir, testCrypto(), legacy)

        assertNull(storage.getToken())
        assertFalse(legacy.present)
        assertEquals(1, legacy.deleteCount)
    }

    @Test
    fun saveTokenDeletesLeftoverLegacyStore() {
        val dir = tempFolder.newFolder("files")
        val legacy = FakeLegacyTokenStore(token = "fmu1-old")
        val storage = TokenStorage(dir, testCrypto(), legacy)

        storage.saveToken("fmu1-new")

        assertFalse(legacy.present)
        assertEquals("fmu1-new", storage.getToken())
    }

    @Test
    fun clearTokenDeletesNewFileTempFileAndLegacyStore() {
        val dir = tempFolder.newFolder("files")
        val legacy = FakeLegacyTokenStore(token = "fmu1-old")
        val storage = TokenStorage(dir, testCrypto(), legacy)
        val tempFile = File(dir, TokenStorage.TEMP_FILE_NAME).apply { writeBytes(byteArrayOf(1, 2)) }
        File(dir, TokenStorage.FILE_NAME).writeBytes(byteArrayOf(3, 4))

        storage.clearToken()

        assertFalse(File(dir, TokenStorage.FILE_NAME).exists())
        assertFalse(tempFile.exists())
        assertFalse(legacy.present)
    }

    @Test
    fun transientDecryptExceptionPreservesTokenFileAndRecoversOnNextRead() {
        val dir = tempFolder.newFolder("files")
        val delegate = testCrypto()
        var transientError: Throwable? = null
        val flakyCrypto = object : AesGcmCrypto {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
                delegate.encrypt(plaintext, associatedData)

            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray {
                transientError?.let { throw it }
                return delegate.decrypt(envelope, associatedData)
            }

            override fun hasEnvelopeHeader(bytes: ByteArray): Boolean =
                delegate.hasEnvelopeHeader(bytes)
        }
        val legacy = FakeLegacyTokenStore(present = false)
        TokenStorage(dir, delegate, legacy).saveToken("fmu1-survives-transient-error")
        val storage = TokenStorage(dir, flakyCrypto, legacy)
        val file = File(dir, TokenStorage.FILE_NAME)

        // Momentary ProviderException: returns null, keeps the file on disk.
        transientError = ProviderException("Transient Keystore binder hiccup")
        assertNull(storage.getToken())
        assertTrue("Token file must survive transient ProviderException", file.exists())

        // Momentary generic GeneralSecurityException: returns null, keeps the file on disk.
        transientError = GeneralSecurityException("Keystore temporarily locked")
        assertNull(storage.getToken())
        assertTrue("Token file must survive transient GeneralSecurityException", file.exists())

        // Next read after the transient error clears succeeds with the original token.
        transientError = null
        assertEquals("fmu1-survives-transient-error", storage.getToken())
    }

    @Test
    fun aeadBadTagExceptionClearsTokenFileAndReturnsNull() {
        val dir = tempFolder.newFolder("files")
        val delegate = testCrypto()
        val badTagCrypto = object : AesGcmCrypto {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
                delegate.encrypt(plaintext, associatedData)

            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray {
                throw AEADBadTagException("Tag mismatch")
            }

            override fun hasEnvelopeHeader(bytes: ByteArray): Boolean =
                delegate.hasEnvelopeHeader(bytes)
        }
        TokenStorage(dir, delegate, FakeLegacyTokenStore()).saveToken("fmu1-bad-tag")
        val storage = TokenStorage(dir, badTagCrypto, FakeLegacyTokenStore())
        val file = File(dir, TokenStorage.FILE_NAME)
        assertTrue(file.exists())

        assertNull(storage.getToken())
        assertFalse("Token file should be deleted on AEADBadTagException", file.exists())
    }

    @Test
    fun missingKeyAfterAliasCheckClearsTokenFileAndReturnsNull() {
        val dir = tempFolder.newFolder("files")
        val delegate = testCrypto()
        val missingKeyCrypto = object : AesGcmCrypto {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
                delegate.encrypt(plaintext, associatedData)

            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray {
                throw KeyMissingException("Alias absent after restore")
            }

            override fun hasEnvelopeHeader(bytes: ByteArray): Boolean =
                delegate.hasEnvelopeHeader(bytes)
        }
        TokenStorage(dir, delegate, FakeLegacyTokenStore()).saveToken("fmu1-missing-key")
        val storage = TokenStorage(dir, missingKeyCrypto, FakeLegacyTokenStore())
        val file = File(dir, TokenStorage.FILE_NAME)
        assertTrue(file.exists())

        assertNull(storage.getToken())
        assertFalse("Token file should be deleted when Keystore alias is confirmed missing", file.exists())
    }

    @Test
    fun repeatedGetTokenAndHasTokenUseInMemoryCacheWithoutDecryptOrLegacyChecks() {
        val dir = tempFolder.newFolder("files")
        val baseCrypto = testCrypto()
        TokenStorage(dir, baseCrypto, FakeLegacyTokenStore()).saveToken("fmu1-cached")

        val countingCrypto = CountingCrypto(baseCrypto)
        val legacy = FakeLegacyTokenStore(present = false)
        val restarted = TokenStorage(dir, countingCrypto, legacy)

        assertTrue(restarted.hasToken())
        assertEquals(1, countingCrypto.decryptCount)
        assertEquals(1, legacy.hasLegacyStoreCount)

        repeat(10) {
            assertEquals("fmu1-cached", restarted.getToken())
            assertTrue(restarted.hasToken())
        }

        assertEquals("Steady-state reads must not re-decrypt", 1, countingCrypto.decryptCount)
        assertEquals("Steady-state reads must not re-check legacy store", 1, legacy.hasLegacyStoreCount)
    }

    @Test
    fun saveTokenAndClearTokenSynchronizeInMemoryCacheImmediately() {
        val dir = tempFolder.newFolder("files")
        val countingCrypto = CountingCrypto(testCrypto())
        val legacy = FakeLegacyTokenStore(present = false)
        val storage = TokenStorage(dir, countingCrypto, legacy)

        storage.saveToken("fmu1-first")
        val legacyChecksAfterFirstSave = legacy.hasLegacyStoreCount
        assertEquals("fmu1-first", storage.getToken())
        assertTrue(storage.hasToken())
        assertEquals(0, countingCrypto.decryptCount)
        assertEquals(legacyChecksAfterFirstSave, legacy.hasLegacyStoreCount)

        storage.saveToken("fmu1-second")
        val legacyChecksAfterSecondSave = legacy.hasLegacyStoreCount
        assertEquals("fmu1-second", storage.getToken())
        assertEquals(0, countingCrypto.decryptCount)
        assertEquals(legacyChecksAfterSecondSave, legacy.hasLegacyStoreCount)

        storage.clearToken()
        assertNull(storage.getToken())
        assertFalse(storage.hasToken())
        assertEquals(0, countingCrypto.decryptCount)
        assertEquals(legacyChecksAfterSecondSave, legacy.hasLegacyStoreCount)
    }

    @Test
    fun lazyMigrationCachesMigratedTokenForSubsequentReads() {
        val dir = tempFolder.newFolder("files")
        val countingCrypto = CountingCrypto(testCrypto())
        val legacy = FakeLegacyTokenStore(token = "fmu1-migrated")
        val storage = TokenStorage(dir, countingCrypto, legacy)

        assertEquals("fmu1-migrated", storage.getToken())
        val decryptsAfterMigration = countingCrypto.decryptCount
        val legacyChecksAfterMigration = legacy.hasLegacyStoreCount

        repeat(5) {
            assertEquals("fmu1-migrated", storage.getToken())
            assertTrue(storage.hasToken())
        }

        assertEquals(decryptsAfterMigration, countingCrypto.decryptCount)
        assertEquals(legacyChecksAfterMigration, legacy.hasLegacyStoreCount)
    }

    @Test
    fun signedOutColdStartCachesAbsentStateWithoutRepeatingLegacyChecks() {
        val dir = tempFolder.newFolder("files")
        val countingCrypto = CountingCrypto(testCrypto())
        val legacy = FakeLegacyTokenStore(present = false)
        val storage = TokenStorage(dir, countingCrypto, legacy)

        assertFalse(storage.hasToken())
        assertEquals(1, legacy.hasLegacyStoreCount)

        repeat(5) {
            assertNull(storage.getToken())
            assertFalse(storage.hasToken())
        }

        assertEquals(0, countingCrypto.decryptCount)
        assertEquals(1, legacy.hasLegacyStoreCount)
    }

    @Test
    fun transientDecryptFailureIsNotCachedAndCachesAfterRecovery() {
        val dir = tempFolder.newFolder("files")
        val delegate = testCrypto()
        TokenStorage(dir, delegate, FakeLegacyTokenStore()).saveToken("fmu1-recover")

        var shouldFail = true
        var decryptAttempts = 0
        val flakyCrypto = object : AesGcmCrypto {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
                delegate.encrypt(plaintext, associatedData)

            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray {
                decryptAttempts++
                if (shouldFail) throw ProviderException("Transient Keystore error")
                return delegate.decrypt(envelope, associatedData)
            }

            override fun hasEnvelopeHeader(bytes: ByteArray): Boolean =
                delegate.hasEnvelopeHeader(bytes)
        }

        val storage = TokenStorage(dir, flakyCrypto, FakeLegacyTokenStore(present = false))
        assertNull(storage.getToken())
        assertEquals(1, decryptAttempts)

        shouldFail = false
        assertEquals("fmu1-recover", storage.getToken())
        assertEquals(2, decryptAttempts)

        // Subsequent reads serve from memory without additional decrypts.
        repeat(5) {
            assertEquals("fmu1-recover", storage.getToken())
            assertTrue(storage.hasToken())
        }
        assertEquals(2, decryptAttempts)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun coldStartAcrossSessionAndMaskedEmailRepositoriesDecryptsTokenOnce() = runTest {
        val dir = tempFolder.newFolder("files")
        val baseCrypto = testCrypto()
        val persistedToken = "fmu1-cold-start-token"
        TokenStorage(dir, baseCrypto, FakeLegacyTokenStore()).saveToken(persistedToken)

        val countingCrypto = CountingCrypto(baseCrypto)
        val legacy = FakeLegacyTokenStore(present = false)
        val tokenStorage = TokenStorage(dir, countingCrypto, legacy)

        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val appScope = CoroutineScope(SupervisorJob() + dispatcher)
        val jmapApi = mockk<JmapApi> {
            coEvery { getMaskedEmailsWithState(persistedToken) } returns Result.success(
                MaskedEmailGetResponse(state = "s1", list = emptyList()),
            )
        }
        val sessionStore = mockk<SessionStore> {
            coEvery { isDemo() } returns false
            every { tutorialCompleted } returns flowOf(true)
        }
        val maskCache = mockk<MaskedEmailCache>(relaxed = true) {
            every { read(any()) } returns null
            coEvery { refreshWithState(any(), any(), any()) } coAnswers {
                val fetch = thirdArg<suspend (CachedSnapshotState?) -> Result<SyncedMasks>>()
                fetch(null).map { it.masks }
            }
        }
        val exportCache = mockk<ExportCache>(relaxed = true)

        val sessionRepo = SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = jmapApi,
            store = sessionStore,
            demoRepository = DemoMaskedEmailRepositoryImpl(),
            exportCache = exportCache,
            maskCache = maskCache,
            pinnedMasksStore = mockk<PinnedMasksStore>(relaxed = true),
            watchedMasksStore = mockk<WatchedMasksStore>(relaxed = true),
            watchedMaskSyncScheduler = com.fastmask.testutil.FakeWatchedMaskSyncScheduler(),
            watchedMaskAlertNotifier = com.fastmask.testutil.FakeWatchedMaskAlertNotifier(),
            widgetSetting = com.fastmask.testutil.FakeWidgetSetting(),
            ioDispatcher = dispatcher,
        )
        val maskedEmailRepo = MaskedEmailRepositoryImpl(
            jmapApi = jmapApi,
            tokenStorage = tokenStorage,
            cache = maskCache,
            ioDispatcher = dispatcher,
            appScope = appScope,
            reviewTrigger = object : com.fastmask.domain.review.ReviewTrigger {
                override suspend fun onMaskCreated() = Unit
            },
            sessionRepository = sessionRepo,
        )

        assertEquals(Session.ACCOUNT, sessionRepo.current())
        assertNull(maskedEmailRepo.cachedMaskedEmails())
        assertTrue(maskedEmailRepo.getMaskedEmails().isSuccess)

        assertEquals(
            "Cold launch across SessionRepositoryImpl and MaskedEmailRepositoryImpl must decrypt once",
            1,
            countingCrypto.decryptCount,
        )
        assertEquals(1, legacy.hasLegacyStoreCount)
    }
}
