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
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.PinnedMasksRepository
import com.fastmask.domain.repository.WidgetSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakePreferencesDataStore
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeWidgetSetting
import com.fastmask.testutil.mask
import java.io.IOException
import java.time.Instant
import kotlin.random.Random
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        val pinnedRepo = FakePinnedMasksRepository()

        // Armed lock
        val armedStore = AppLockStore(FakePreferencesDataStore()).apply { setAppLockEnabled(true) }
        val armedLoader = FastMaskWidgetStateLoader(armedStore, sessionRepo, repo, optedIn, pinnedRepo)
        assertEquals(FastMaskWidgetState.Locked, armedLoader.loadState())

        // Corrupt type in AppLockStore
        val wrongTypeBacking = FakePreferencesDataStore(
            preferencesOf(stringPreferencesKey("app_lock_enabled") to "corrupt"),
        )
        val corruptLoader = FastMaskWidgetStateLoader(AppLockStore(wrongTypeBacking), sessionRepo, repo, optedIn, pinnedRepo)
        assertEquals(FastMaskWidgetState.Locked, corruptLoader.loadState())

        // IOException in AppLockStore
        val unreadableBacking = FakePreferencesDataStore().apply { readFailure = IOException("disk error") }
        val unreadableLoader = FastMaskWidgetStateLoader(AppLockStore(unreadableBacking), sessionRepo, repo, optedIn, pinnedRepo)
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
        val loader = FastMaskWidgetStateLoader(lockStore, sessionRepo, repo, optedIn, FakePinnedMasksRepository())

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
            FakePinnedMasksRepository(),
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
            FakePinnedMasksRepository(),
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
            FakePinnedMasksRepository(),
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
            FakePinnedMasksRepository(),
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
            FakePinnedMasksRepository(),
        ).loadState()

        assertEquals(0, reads)
    }

    @Test
    fun `a stale row copies nothing once the list is no longer shown`() {
        val masks = listOf(mask(id = "1"))
        assertEquals(
            "1",
            findShownWidgetMask(false, Session.ACCOUNT, true, masks, "1")?.id,
        )

        assertNull(findShownWidgetMask(true, Session.ACCOUNT, true, masks, "1"))
        assertNull(findShownWidgetMask(false, Session.ACCOUNT, false, masks, "1"))
        assertNull(findShownWidgetMask(false, Session.SIGNED_OUT, true, masks, "1"))
    }

    @Test
    fun `row count follows the widget height and never exceeds five`() {
        assertEquals(0, widgetRowCount(139.dp))
        assertEquals(1, widgetRowCount(140.dp))
        assertEquals(1, widgetRowCount(200.dp))
        assertEquals(2, widgetRowCount(201.dp))
        assertEquals(2, widgetRowCount(250.dp))
        assertEquals(3, widgetRowCount(262.dp))
        assertEquals(5, widgetRowCount(900.dp))
    }

    @Test
    fun `row count returns zero when error banner leaves insufficient height and scales on taller bounds`() {
        assertEquals(0, widgetRowCount(140.dp, hasErrorBanner = true))
        assertEquals(0, widgetRowCount(203.dp, hasErrorBanner = true))
        assertEquals(1, widgetRowCount(204.dp, hasErrorBanner = true))
        assertEquals(1, widgetRowCount(250.dp, hasErrorBanner = true))
        assertEquals(2, widgetRowCount(265.dp, hasErrorBanner = true))
        assertEquals(3, widgetRowCount(326.dp, hasErrorBanner = true))
        assertEquals(5, widgetRowCount(900.dp, hasErrorBanner = true))
    }

    @Test
    fun `header new mask label hides on narrow widths, large font scales, and long locale labels`() {
        assertFalse(shouldShowHeaderNewMaskLabel(250.dp, fontScale = 1.0f, labelLength = 8, showRefresh = true))
        assertTrue(shouldShowHeaderNewMaskLabel(320.dp, fontScale = 1.0f, labelLength = 8, showRefresh = true))
        assertFalse(shouldShowHeaderNewMaskLabel(320.dp, fontScale = 1.5f, labelLength = 8, showRefresh = true))
        assertFalse(shouldShowHeaderNewMaskLabel(320.dp, fontScale = 1.0f, labelLength = 16, showRefresh = true))
        assertFalse(shouldShowHeaderNewMaskLabel(250.dp, fontScale = 1.0f, labelLength = 8, showRefresh = false))
        assertTrue(shouldShowHeaderNewMaskLabel(280.dp, fontScale = 1.0f, labelLength = 8, showRefresh = false))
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
    fun `mapToWidgetState prioritizes active pinned masks ahead of unpinned within the 5-slot cap`() {
        val base = Instant.parse("2026-10-01T12:00:00Z")
        val masks = listOf(
            mask(id = "old-pin-b", forDomain = "bank.com", createdAt = base.plusSeconds(10)),
            mask(id = "old-pin-a", forDomain = "alpha.com", createdAt = base.plusSeconds(10)),
            mask(id = "active-pin", forDomain = "work.com", createdAt = base.plusSeconds(5), lastMessageAt = base.plusSeconds(25)),
            mask(id = "recent-1", forDomain = "new1.com", createdAt = base.plusSeconds(100)),
            mask(id = "recent-2", forDomain = "new2.com", createdAt = base.plusSeconds(90)),
            mask(id = "recent-3", forDomain = "new3.com", createdAt = base.plusSeconds(80)),
            mask(id = "deleted-pin", forDomain = "gone.com", state = EmailState.DELETED, createdAt = base.plusSeconds(200)),
            mask(id = "disabled-pin", forDomain = "off.com", state = EmailState.DISABLED, createdAt = base.plusSeconds(200)),
        )

        val state = mapToWidgetState(
            locked = false,
            session = Session.ACCOUNT,
            optedIn = true,
            cachedMasks = masks,
            pinnedIds = setOf("old-pin-b", "old-pin-a", "active-pin", "deleted-pin", "disabled-pin"),
        ) as FastMaskWidgetState.Populated

        assertEquals(MAX_WIDGET_MASKS, state.masks.size)
        assertEquals(
            listOf("active-pin", "old-pin-a", "old-pin-b", "recent-1", "recent-2"),
            state.masks.map { it.id },
        )
        assertEquals(listOf(true, true, true, false, false), state.masks.map { it.isPinned })
    }

    @Test
    fun `state loader applies pinned priority from PinnedMasksRepository and degrades safely on read errors`() = runTest {
        val base = Instant.parse("2026-10-01T12:00:00Z")
        val repo = FakeMaskedEmailRepository(
            cached = CachedMasks(
                masks = listOf(
                    mask(id = "older", forDomain = "pinned.com", createdAt = base.plusSeconds(10)),
                    mask(id = "newer", forDomain = "recent.com", createdAt = base.plusSeconds(50)),
                ),
                cachedAt = base,
            ),
        )
        val pinnedRepo = FakePinnedMasksRepository(initial = setOf("older"))
        val loader = FastMaskWidgetStateLoader(
            AppLockStore(FakePreferencesDataStore()),
            FakeSessionRepository(initial = Session.ACCOUNT),
            repo,
            FakeWidgetSetting(show = true),
            pinnedRepo,
        )

        val populated = loader.loadState() as FastMaskWidgetState.Populated
        assertEquals(listOf("older", "newer"), populated.masks.map { it.id })
        assertTrue(populated.masks[0].isPinned)
        assertFalse(populated.masks[1].isPinned)

        // Unreadable pinned repository degrades to recency order rather than failing.
        val failingPinnedRepo = object : PinnedMasksRepository {
            override val pinnedIds: Flow<Set<String>> = flow { throw IOException("disk error") }
            override suspend fun setPinned(id: String, pinned: Boolean) = Unit
            override suspend fun setPinned(ids: Set<String>, pinned: Boolean) = Unit
            override suspend fun togglePinned(id: String): Boolean = false
            override suspend fun prune(validIds: Set<String>, expectedGeneration: Long?) = Unit
            override suspend fun clear() = Unit
        }
        val fallbackLoader = FastMaskWidgetStateLoader(
            AppLockStore(FakePreferencesDataStore()),
            FakeSessionRepository(initial = Session.ACCOUNT),
            repo,
            FakeWidgetSetting(show = true),
            failingPinnedRepo,
        )
        val fallback = fallbackLoader.loadState() as FastMaskWidgetState.Populated
        assertEquals(listOf("newer", "older"), fallback.masks.map { it.id })
        assertEquals(listOf(false, false), fallback.masks.map { it.isPinned })
    }

    @Test
    fun `top-K selection matches full sort ordering including tie-breaking, null timestamps, and non-positive limits`() {
        val base = Instant.parse("2026-10-01T12:00:00Z")
        val masks = listOf(
            // Ties in lastActivityAt broken by createdAt desc
            mask(id = "b", createdAt = base.plusSeconds(10), lastMessageAt = base.plusSeconds(100)),
            mask(id = "a", createdAt = base.plusSeconds(20), lastMessageAt = base.plusSeconds(100)),
            // Ties in both lastActivityAt and createdAt broken by id asc
            mask(id = "d", createdAt = base.plusSeconds(20), lastMessageAt = base.plusSeconds(100)),
            mask(id = "c", createdAt = base.plusSeconds(20), lastMessageAt = base.plusSeconds(100)),
            // Null timestamps sink to the bottom, ordered by id asc
            mask(id = "z-null", createdAt = null, lastMessageAt = null),
            mask(id = "a-null", createdAt = null, lastMessageAt = null),
            // Inactive mask with newest timestamp must be excluded
            mask(id = "inactive", state = EmailState.DISABLED, createdAt = base.plusSeconds(500), lastMessageAt = base.plusSeconds(500)),
            // Earlier active mask
            mask(id = "older", createdAt = base.plusSeconds(5), lastMessageAt = null),
        )

        val expectedIds = masks
            .asSequence()
            .filter { it.isActive }
            .sortedWith(
                compareByDescending<MaskedEmail> { it.lastActivityAt?.toEpochMilli() ?: Long.MIN_VALUE }
                    .thenByDescending { it.createdAt?.toEpochMilli() ?: Long.MIN_VALUE }
                    .thenBy { it.id },
            )
            .take(MAX_WIDGET_MASKS)
            .map { it.id }
            .toList()

        val actual = mapToWidgetState(
            locked = false,
            session = Session.ACCOUNT,
            optedIn = true,
            cachedMasks = masks,
        ) as FastMaskWidgetState.Populated
        assertEquals(expectedIds, actual.masks.map { it.id })

        // Non-positive maxItems yields Empty cleanly without throwing.
        assertEquals(
            FastMaskWidgetState.Empty(),
            mapToWidgetState(false, Session.ACCOUNT, true, masks, maxItems = 0),
        )
        assertEquals(
            FastMaskWidgetState.Empty(),
            mapToWidgetState(false, Session.ACCOUNT, true, masks, maxItems = -3),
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
            appLockSetting = lockStore,
            sessionRepository = sessionRepo,
            maskedEmailRepository = repo,
            widgetSetting = setting,
            pinnedMasksRepository = FakePinnedMasksRepository(),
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

    @Test
    fun `loadShownMask enforces App Lock, session, opt-in, active state, pinned priority, and top-5 eligibility`() = runTest {
        val base = Instant.parse("2026-10-01T12:00:00Z")
        val cachedMasks = listOf(
            mask(id = "m1", forDomain = "one.com", email = "1@fastmail.com", createdAt = base.plusSeconds(60)),
            mask(id = "m2", forDomain = "two.com", email = "2@fastmail.com", createdAt = base.plusSeconds(50)),
            mask(id = "m3", forDomain = "three.com", email = "3@fastmail.com", createdAt = base.plusSeconds(40)),
            mask(id = "m4", forDomain = "four.com", email = "4@fastmail.com", createdAt = base.plusSeconds(30)),
            mask(id = "m5", forDomain = "five.com", email = "5@fastmail.com", createdAt = base.plusSeconds(20)),
            mask(id = "m6", forDomain = "six.com", email = "6@fastmail.com", createdAt = base.plusSeconds(10)),
            mask(id = "disabled", forDomain = "off.com", email = "off@fastmail.com", state = EmailState.DISABLED, createdAt = base.plusSeconds(99)),
        )
        var cacheReads = 0
        val backingRepo = FakeMaskedEmailRepository(
            cached = CachedMasks(masks = cachedMasks, cachedAt = Instant.EPOCH),
        )
        val countingRepo = object : MaskedEmailRepository by backingRepo {
            override suspend fun cachedMaskedEmails(): CachedMasks? {
                cacheReads++
                return backingRepo.cachedMaskedEmails()
            }
        }
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val lockStore = AppLockStore(FakePreferencesDataStore())
        val setting = FakeWidgetSetting(show = true)
        val pinnedRepo = FakePinnedMasksRepository()
        val loader = FastMaskWidgetStateLoader(lockStore, sessionRepo, countingRepo, setting, pinnedRepo)

        // Top-5 active mask is returned with expected fields.
        val shown = loader.loadShownMask("m5")
        assertEquals(FastMaskWidgetMaskItem(id = "m5", label = "five.com", email = "5@fastmail.com"), shown)

        // 6th-ranked active mask is outside top-5 (early exit) -> null.
        assertNull(loader.loadShownMask("m6"))

        // Pinning m6 promotes it into the top-5 and pushes m5 out.
        pinnedRepo.setPinned("m6", true)
        assertEquals(
            FastMaskWidgetMaskItem(id = "m6", label = "six.com", email = "6@fastmail.com", isPinned = true),
            loader.loadShownMask("m6"),
        )
        assertNull(loader.loadShownMask("m5"))
        pinnedRepo.setPinned("m6", false)

        // Inactive mask (even with newest timestamp) -> null.
        assertNull(loader.loadShownMask("disabled"))

        // Blank or unknown id -> null.
        assertNull(loader.loadShownMask(""))
        assertNull(loader.loadShownMask("missing"))

        // Gating checks must fail closed without touching the cache.
        val readsBeforeGating = cacheReads

        // Opted out
        setting.setShowAddresses(false)
        assertNull(loader.loadShownMask("m1"))
        setting.setShowAddresses(true)

        // Signed out & Demo
        sessionRepo.signOut()
        assertNull(loader.loadShownMask("m1"))
        sessionRepo.enterDemo()
        assertNull(loader.loadShownMask("m1"))
        sessionRepo.signIn("test-token")

        // App Lock armed
        lockStore.setAppLockEnabled(true)
        assertNull(loader.loadShownMask("m1"))

        assertEquals(readsBeforeGating, cacheReads)

        // Corrupt and unreadable AppLockStore fail closed.
        val corruptStore = AppLockStore(
            FakePreferencesDataStore(preferencesOf(stringPreferencesKey("app_lock_enabled") to "corrupt")),
        )
        assertNull(FastMaskWidgetStateLoader(corruptStore, sessionRepo, countingRepo, setting, pinnedRepo).loadShownMask("m1"))
        val unreadableStore = AppLockStore(
            FakePreferencesDataStore().apply { readFailure = IOException("disk error") },
        )
        assertNull(FastMaskWidgetStateLoader(unreadableStore, sessionRepo, countingRepo, setting, pinnedRepo).loadShownMask("m1"))
    }

    @Test
    fun `top-K selection and shown-mask lookup match full sort and run faster on large mask lists`() {
        val rng = Random(42)
        val base = Instant.parse("2026-01-01T00:00:00Z")
        val count = 20_000
        val masks = List(count) { i ->
            val createdOffset = rng.nextLong(0L, 1_000_000L)
            val msgOffset = if (i % 3 == 0) null else createdOffset + rng.nextLong(0L, 100_000L)
            mask(
                id = "mask-${i.toString().padStart(5, '0')}",
                forDomain = "site-$i.example.com",
                email = "m$i@fastmail.com",
                state = if (i % 10 == 0) EmailState.DISABLED else EmailState.ENABLED,
                createdAt = base.plusSeconds(createdOffset),
                lastMessageAt = msgOffset?.let { base.plusSeconds(it) },
            )
        }

        fun referenceTopK(list: List<MaskedEmail>): List<String> = list
            .asSequence()
            .filter { it.isActive }
            .sortedWith(
                compareByDescending<MaskedEmail> { it.lastActivityAt?.toEpochMilli() ?: Long.MIN_VALUE }
                    .thenByDescending { it.createdAt?.toEpochMilli() ?: Long.MIN_VALUE }
                    .thenBy { it.id },
            )
            .take(MAX_WIDGET_MASKS)
            .map { it.id }
            .toList()

        val expectedIds = referenceTopK(masks)
        val actualIds = selectTopActiveMasks(masks, MAX_WIDGET_MASKS).map { it.id }
        assertEquals(expectedIds, actualIds)

        // Verify findShownWidgetMask agrees with reference for both a top-5 mask and a non-top-5 mask.
        val topId = expectedIds.last()
        val nonTopId = masks.first { it.isActive && it.id !in expectedIds }.id
        assertEquals(
            topId,
            findShownWidgetMask(false, Session.ACCOUNT, true, masks, topId)?.id,
        )
        assertNull(findShownWidgetMask(false, Session.ACCOUNT, true, masks, nonTopId))

        // Warm up JIT.
        repeat(5) {
            referenceTopK(masks)
            selectTopActiveMasks(masks, MAX_WIDGET_MASKS)
            findShownWidgetMask(false, Session.ACCOUNT, true, masks, nonTopId)
        }

        val iterations = 15
        val fullSortStart = System.nanoTime()
        repeat(iterations) {
            val ids = referenceTopK(masks)
            assertEquals(MAX_WIDGET_MASKS, ids.size)
        }
        val fullSortNanos = System.nanoTime() - fullSortStart

        val topKStart = System.nanoTime()
        repeat(iterations) {
            val selected = selectTopActiveMasks(masks, MAX_WIDGET_MASKS)
            assertEquals(MAX_WIDGET_MASKS, selected.size)
        }
        val topKNanos = System.nanoTime() - topKStart

        val lookupStart = System.nanoTime()
        repeat(iterations) {
            assertNull(findShownWidgetMask(false, Session.ACCOUNT, true, masks, nonTopId))
        }
        val lookupNanos = System.nanoTime() - lookupStart

        assertTrue(
            "Expected top-K (${topKNanos / 1_000_000}ms) to be faster than full sort (${fullSortNanos / 1_000_000}ms)",
            topKNanos < fullSortNanos,
        )
        assertTrue(
            "Expected shown-mask lookup (${lookupNanos / 1_000_000}ms) to be faster than full sort (${fullSortNanos / 1_000_000}ms)",
            lookupNanos < fullSortNanos,
        )
    }
}
