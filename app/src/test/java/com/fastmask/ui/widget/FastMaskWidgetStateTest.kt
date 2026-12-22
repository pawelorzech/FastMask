package com.fastmask.ui.widget

import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.fastmask.R
import com.fastmask.data.local.AppLockStore
import com.fastmask.domain.error.AuthRejectedException
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.error.ServerErrorException
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.WidgetSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePreferencesDataStore
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeWidgetSetting
import com.fastmask.testutil.mask
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FastMaskWidgetStateTest {

    @Test
    fun `mapToWidgetState returns Locked regardless of session or cached masks`() {
        val masks = listOf(mask(id = "1", forDomain = "figma.com"))
        assertEquals(
            FastMaskWidgetState.Locked,
            mapToWidgetState(locked = true, session = Session.ACCOUNT, optedIn = true, cachedMasks = masks),
        )
        assertEquals(
            FastMaskWidgetState.Locked,
            mapToWidgetState(locked = true, session = Session.SIGNED_OUT, optedIn = true, cachedMasks = null),
        )
    }

    @Test
    fun `mapToWidgetState returns SignedOut and Demo when unlocked without account`() {
        val masks = listOf(mask(id = "1", forDomain = "figma.com"))
        assertEquals(
            FastMaskWidgetState.SignedOut,
            mapToWidgetState(locked = false, session = Session.SIGNED_OUT, optedIn = true, cachedMasks = masks),
        )
        assertEquals(
            FastMaskWidgetState.Demo,
            mapToWidgetState(locked = false, session = Session.DEMO, optedIn = true, cachedMasks = masks),
        )
    }

    @Test
    fun `mapToWidgetState returns Empty when account has no active cached masks`() {
        val inactive = listOf(
            mask(id = "disabled", state = EmailState.DISABLED),
            mask(id = "deleted", state = EmailState.DELETED),
        )
        assertEquals(
            FastMaskWidgetState.Empty(),
            mapToWidgetState(locked = false, session = Session.ACCOUNT, optedIn = true, cachedMasks = null),
        )
        assertEquals(
            FastMaskWidgetState.Empty(),
            mapToWidgetState(locked = false, session = Session.ACCOUNT, optedIn = true, cachedMasks = inactive),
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

        val state = mapToWidgetState(locked = false, session = Session.ACCOUNT, optedIn = true, cachedMasks = masks)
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

        val optedIn = FakeWidgetSetting(show = true)

        // Armed lock
        val armedStore = AppLockStore(FakePreferencesDataStore()).apply { setAppLockEnabled(true) }
        val armedLoader = FastMaskWidgetStateLoader(armedStore, sessionRepo, repo, optedIn)
        assertEquals(FastMaskWidgetState.Locked, armedLoader.loadState())

        // Corrupt type in AppLockStore
        val wrongTypeBacking = FakePreferencesDataStore(
            preferencesOf(stringPreferencesKey("app_lock_enabled") to "corrupt"),
        )
        val corruptLoader = FastMaskWidgetStateLoader(AppLockStore(wrongTypeBacking), sessionRepo, repo, optedIn)
        assertEquals(FastMaskWidgetState.Locked, corruptLoader.loadState())

        // IOException in AppLockStore
        val unreadableBacking = FakePreferencesDataStore().apply { readFailure = IOException("disk error") }
        val unreadableLoader = FastMaskWidgetStateLoader(AppLockStore(unreadableBacking), sessionRepo, repo, optedIn)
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
        val optedIn = FakeWidgetSetting(show = true)
        val loader = FastMaskWidgetStateLoader(lockStore, sessionRepo, repo, optedIn)

        val populated = loader.loadState() as FastMaskWidgetState.Populated
        assertEquals(1, populated.masks.size)
        assertEquals("figma.com", populated.masks.single().label)

        sessionRepo.signOut()
        repo.cached = null
        assertEquals(FastMaskWidgetState.SignedOut, loader.loadState())
    }

    private fun signedInRepo() = FakeMaskedEmailRepository(
        cached = CachedMasks(masks = listOf(mask(id = "1", forDomain = "figma.com")), cachedAt = Instant.EPOCH),
    )

    @Test
    fun `state loader shows no address by default, even with masks cached`() = runTest {
        val loader = FastMaskWidgetStateLoader(
            AppLockStore(FakePreferencesDataStore()),
            FakeSessionRepository(initial = Session.ACCOUNT),
            signedInRepo(),
            FakeWidgetSetting(),
        )

        assertEquals(FastMaskWidgetState.CreateOnly, loader.loadState())
    }

    @Test
    fun `switching the list on shows addresses and switching it off removes them`() = runTest {
        val setting = FakeWidgetSetting()
        val loader = FastMaskWidgetStateLoader(
            AppLockStore(FakePreferencesDataStore()),
            FakeSessionRepository(initial = Session.ACCOUNT),
            signedInRepo(),
            setting,
        )

        setting.setShowAddresses(true)
        assertEquals(listOf("1"), (loader.loadState() as FastMaskWidgetState.Populated).masks.map { it.id })

        setting.setShowAddresses(false)
        assertEquals(FastMaskWidgetState.CreateOnly, loader.loadState())
    }

    @Test
    fun `turning app lock on hides an opted in list`() = runTest {
        val lockStore = AppLockStore(FakePreferencesDataStore())
        val loader = FastMaskWidgetStateLoader(
            lockStore,
            FakeSessionRepository(initial = Session.ACCOUNT),
            signedInRepo(),
            FakeWidgetSetting(show = true),
        )

        lockStore.setAppLockEnabled(true)

        assertEquals(FastMaskWidgetState.Locked, loader.loadState())
    }

    @Test
    fun `an unreadable opt in counts as off`() = runTest {
        val unreadable = object : WidgetSetting {
            override val showAddresses: Flow<Boolean> = flow { throw IOException("disk error") }
            override suspend fun setShowAddresses(show: Boolean) = Unit
        }
        val loader = FastMaskWidgetStateLoader(
            AppLockStore(FakePreferencesDataStore()),
            FakeSessionRepository(initial = Session.ACCOUNT),
            signedInRepo(),
            unreadable,
        )

        assertEquals(FastMaskWidgetState.CreateOnly, loader.loadState())
    }

    @Test
    fun `opted out loader never reads the cache`() = runTest {
        var reads = 0
        val repo = object : MaskedEmailRepository by signedInRepo() {
            override suspend fun cachedMaskedEmails(): CachedMasks? {
                reads++
                return null
            }
        }
        FastMaskWidgetStateLoader(
            AppLockStore(FakePreferencesDataStore()),
            FakeSessionRepository(initial = Session.ACCOUNT),
            repo,
            FakeWidgetSetting(),
        ).loadState()

        assertEquals(0, reads)
    }

    @Test
    fun `a stale row copies nothing once the list is no longer shown`() {
        val shown = mapToWidgetState(false, Session.ACCOUNT, true, listOf(mask(id = "1")))
        assertEquals("1", shown.shownMask("1")?.id)

        listOf(
            mapToWidgetState(true, Session.ACCOUNT, true, listOf(mask(id = "1"))),
            mapToWidgetState(false, Session.ACCOUNT, false, listOf(mask(id = "1"))),
            mapToWidgetState(false, Session.SIGNED_OUT, true, listOf(mask(id = "1"))),
        ).forEach { assertNull(it.shownMask("1")) }
    }

    @Test
    fun `row count follows the widget height and never exceeds five`() {
        assertEquals(1, widgetRowCount(140.dp))
        assertEquals(3, widgetRowCount(250.dp))
        assertEquals(5, widgetRowCount(900.dp))
    }

    @Test
    fun `row count reduces visible rows when an inline error strip is shown`() {
        assertEquals(1, widgetRowCount(140.dp, hasErrorBanner = true))
        assertEquals(2, widgetRowCount(250.dp, hasErrorBanner = true))
        assertEquals(3, widgetRowCount(310.dp, hasErrorBanner = true))
        assertEquals(5, widgetRowCount(900.dp, hasErrorBanner = true))
    }

    @Test
    fun `classifyWidgetRefreshError maps transport, rate-limit, server, auth, and fallback failures`() {
        assertEquals(
            WidgetRefreshError(R.string.error_network, WidgetRefreshErrorAction.RETRY),
            classifyWidgetRefreshError(IOException("offline")),
        )
        assertEquals(
            WidgetRefreshError(R.string.error_rate_limit, WidgetRefreshErrorAction.RETRY),
            classifyWidgetRefreshError(RateLimitedException()),
        )
        assertEquals(
            WidgetRefreshError(R.string.error_server, WidgetRefreshErrorAction.RETRY),
            classifyWidgetRefreshError(ServerErrorException()),
        )
        assertEquals(
            WidgetRefreshError(R.string.error_auth, WidgetRefreshErrorAction.SIGN_IN),
            classifyWidgetRefreshError(AuthRejectedException()),
        )
        assertEquals(
            WidgetRefreshError(R.string.error_load_emails, WidgetRefreshErrorAction.RETRY),
            classifyWidgetRefreshError(IllegalStateException("unexpected")),
        )
    }

    @Test
    fun `state loader preserves cachedAt and refreshStatus only when addresses may be shown`() = runTest {
        val cachedAt = Instant.parse("2026-10-01T12:34:56Z")
        val status = WidgetRefreshStatus(
            isRefreshing = false,
            error = WidgetRefreshError(R.string.error_network, WidgetRefreshErrorAction.RETRY),
        )
        val repo = FakeMaskedEmailRepository(
            cached = CachedMasks(
                masks = listOf(mask(id = "1", forDomain = "figma.com")),
                cachedAt = cachedAt,
            ),
        )
        val lockStore = AppLockStore(FakePreferencesDataStore())
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val setting = FakeWidgetSetting(show = true)
        val loader = FastMaskWidgetStateLoader(
            appLockStore = lockStore,
            sessionRepository = sessionRepo,
            maskedEmailRepository = repo,
            widgetSetting = setting,
            refreshStatusProvider = { status },
        )

        val populated = loader.loadState() as FastMaskWidgetState.Populated
        assertEquals(cachedAt, populated.cachedAt)
        assertEquals(status, populated.refreshStatus)

        // Fail closed: locked, opted out, and signed out never expose cachedAt or refreshStatus.
        lockStore.setAppLockEnabled(true)
        assertEquals(FastMaskWidgetState.Locked, loader.loadState())

        lockStore.setAppLockEnabled(false)
        setting.setShowAddresses(false)
        assertEquals(FastMaskWidgetState.CreateOnly, loader.loadState())

        setting.setShowAddresses(true)
        sessionRepo.signOut()
        assertEquals(FastMaskWidgetState.SignedOut, loader.loadState())
    }
}
