package com.fastmask.ui.widget

import com.fastmask.data.local.AesGcmCrypto
import com.fastmask.data.local.AppLockStore
import com.fastmask.data.local.LegacyCacheReader
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePreferencesDataStore
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.mask
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class FastMaskWidgetUpdaterTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val passthroughCrypto = object : AesGcmCrypto {
        private val header = byteArrayOf(0x46, 0x4D, 0x01)
        override fun hasEnvelopeHeader(bytes: ByteArray): Boolean =
            bytes.size >= header.size && bytes.copyOf(header.size).contentEquals(header)
        override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray = header + plaintext
        override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray =
            envelope.copyOfRange(header.size, envelope.size)
    }

    private val noOpLegacyReader = object : LegacyCacheReader {
        override fun readBytes(file: File): ByteArray = error("unused")
    }

    @Test
    fun `refreshes widgets on repository changes, cache updates, sign out, and app lock changes`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val lockStore = AppLockStore(FakePreferencesDataStore())
        val cache = MaskedEmailCache(
            filesDirProvider = { temp.root },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = passthroughCrypto,
            legacyReader = noOpLegacyReader,
        )

        var updateCount = 0
        val updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            maskedEmailCache = cache,
            sessionRepository = sessionRepo,
            appLockStore = lockStore,
            updateWidgets = { updateCount++ },
        )

        updater.startObserving()
        assertEquals(0, updateCount)

        // 1. Repository mutation (e.g. Quick Mask creation or edit)
        repo.emitChange(MaskedEmailChange.Upserted(mask(id = "1", forDomain = "figma.com")))
        assertEquals(1, updateCount)

        // 2. Cache refresh / snapshot update
        cache.refresh(owner = "owner-1") { Result.success(listOf(mask(id = "1"))) }
        assertEquals(2, updateCount)

        // 3. App Lock armed
        lockStore.setAppLockEnabled(true)
        assertEquals(3, updateCount)

        // 4. Sign out
        sessionRepo.signOut()
        assertEquals(4, updateCount)

        // 5. Cache clear (sign-out cleanup)
        cache.clear()
        assertEquals(5, updateCount)
    }
}
