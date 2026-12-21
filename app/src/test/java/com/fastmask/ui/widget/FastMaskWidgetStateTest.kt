package com.fastmask.ui.widget

import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.fastmask.data.local.AppLockStore
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.Session
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePreferencesDataStore
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.mask
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class FastMaskWidgetStateTest {

    @Test
    fun `mapToWidgetState returns Locked regardless of session or cached masks`() {
        val masks = listOf(mask(id = "1", forDomain = "figma.com"))
        assertEquals(
            FastMaskWidgetState.Locked,
            mapToWidgetState(locked = true, session = Session.ACCOUNT, cachedMasks = masks),
        )
        assertEquals(
            FastMaskWidgetState.Locked,
            mapToWidgetState(locked = true, session = Session.SIGNED_OUT, cachedMasks = null),
        )
    }

    @Test
    fun `mapToWidgetState returns SignedOut and Demo when unlocked without account`() {
        val masks = listOf(mask(id = "1", forDomain = "figma.com"))
        assertEquals(
            FastMaskWidgetState.SignedOut,
            mapToWidgetState(locked = false, session = Session.SIGNED_OUT, cachedMasks = masks),
        )
        assertEquals(
            FastMaskWidgetState.Demo,
            mapToWidgetState(locked = false, session = Session.DEMO, cachedMasks = masks),
        )
    }

    @Test
    fun `mapToWidgetState returns Empty when account has no active cached masks`() {
        val inactive = listOf(
            mask(id = "disabled", state = EmailState.DISABLED),
            mask(id = "deleted", state = EmailState.DELETED),
        )
        assertEquals(
            FastMaskWidgetState.Empty,
            mapToWidgetState(locked = false, session = Session.ACCOUNT, cachedMasks = null),
        )
        assertEquals(
            FastMaskWidgetState.Empty,
            mapToWidgetState(locked = false, session = Session.ACCOUNT, cachedMasks = inactive),
        )
    }

    @Test
    fun `mapToWidgetState filters active masks, sorts by recency, caps at 5, and resolves labels`() {
        val base = Instant.parse("2026-10-01T12:00:00Z")
        val masks = listOf(
            mask(id = "m1", forDomain = "https://www.figma.com/app", email = "design@fastmail.com", createdAt = base.plusSeconds(10)),
            mask(id = "m2", description = "Newsletter signup", email = "news@fastmail.com", createdAt = base.plusSeconds(20)),
            mask(id = "m3", email = "plain.local@fastmail.com", createdAt = base.plusSeconds(30)),
            mask(id = "m4", forDomain = "stripe.com", email = "billing@fastmail.com", createdAt = base.plusSeconds(40)),
            mask(id = "m5", forDomain = "github.com", email = "dev@fastmail.com", state = EmailState.PENDING, createdAt = base.plusSeconds(50)),
            mask(id = "m6", forDomain = "older.com", email = "old@fastmail.com", createdAt = base.plusSeconds(5)),
            mask(id = "m7", forDomain = "archived.com", email = "arch@fastmail.com", state = EmailState.DELETED, createdAt = base.plusSeconds(99)),
            mask(id = "m8", forDomain = "off.com", email = "off@fastmail.com", state = EmailState.DISABLED, createdAt = base.plusSeconds(100)),
        )

        val state = mapToWidgetState(locked = false, session = Session.ACCOUNT, cachedMasks = masks)
        val populated = state as FastMaskWidgetState.Populated

        assertEquals(MAX_WIDGET_MASKS, populated.masks.size)
        assertEquals(listOf("m5", "m4", "m3", "m2", "m1"), populated.masks.map { it.id })
        assertEquals(
            listOf("github.com", "stripe.com", "plain.local", "Newsletter signup", "figma.com"),
            populated.masks.map { it.label },
        )
    }

    @Test
    fun `state loader fails closed to Locked when AppLockStore is armed, corrupt, or unreadable`() = runTest {
        val repo = FakeMaskedEmailRepository(
            cached = CachedMasks(
                masks = listOf(mask(id = "1", forDomain = "figma.com")),
                cachedAt = Instant.EPOCH,
            ),
        )
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)

        // Armed lock
        val armedStore = AppLockStore(FakePreferencesDataStore()).apply { setAppLockEnabled(true) }
        val armedLoader = FastMaskWidgetStateLoader(armedStore, sessionRepo, repo)
        assertEquals(FastMaskWidgetState.Locked, armedLoader.loadState())

        // Corrupt type in AppLockStore
        val wrongTypeBacking = FakePreferencesDataStore(
            preferencesOf(stringPreferencesKey("app_lock_enabled") to "corrupt"),
        )
        val corruptLoader = FastMaskWidgetStateLoader(AppLockStore(wrongTypeBacking), sessionRepo, repo)
        assertEquals(FastMaskWidgetState.Locked, corruptLoader.loadState())

        // IOException in AppLockStore
        val unreadableBacking = FakePreferencesDataStore().apply { readFailure = IOException("disk error") }
        val unreadableLoader = FastMaskWidgetStateLoader(AppLockStore(unreadableBacking), sessionRepo, repo)
        assertEquals(FastMaskWidgetState.Locked, unreadableLoader.loadState())
    }

    @Test
    fun `state loader returns Populated when unlocked and signed in, and SignedOut after sign out`() = runTest {
        val repo = FakeMaskedEmailRepository(
            cached = CachedMasks(
                masks = listOf(mask(id = "1", forDomain = "figma.com", email = "design@fastmail.com")),
                cachedAt = Instant.EPOCH,
            ),
        )
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val lockStore = AppLockStore(FakePreferencesDataStore())
        val loader = FastMaskWidgetStateLoader(lockStore, sessionRepo, repo)

        val populated = loader.loadState() as FastMaskWidgetState.Populated
        assertEquals(1, populated.masks.size)
        assertEquals("figma.com", populated.masks.single().label)

        sessionRepo.signOut()
        repo.cached = null
        assertEquals(FastMaskWidgetState.SignedOut, loader.loadState())
    }
}
