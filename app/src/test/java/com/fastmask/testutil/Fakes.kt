package com.fastmask.testutil

import com.fastmask.core.sha256Hex
import com.fastmask.domain.crash.CrashReportingSetting
import com.fastmask.domain.model.Accent
import com.fastmask.domain.model.AccountOnboardingState
import com.fastmask.domain.model.AppLockTimeout
import com.fastmask.domain.model.BatchMutationResult
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.Language
import com.fastmask.domain.model.MaskCsv
import com.fastmask.domain.model.MaskPrefix
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.RowTapAction
import com.fastmask.domain.model.SwipeAction
import com.fastmask.domain.model.ThemeMode
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.AccentSetting
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.ConfirmDisableSetting
import com.fastmask.domain.repository.DefaultPrefixSetting
import com.fastmask.domain.repository.ExportOutcome
import com.fastmask.domain.repository.LanguageSetting
import com.fastmask.domain.repository.MaskExporter
import com.fastmask.domain.repository.MaskSortSetting
import com.fastmask.domain.repository.CachedSnapshotUpdate
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.NotificationPromptSetting
import com.fastmask.domain.repository.NotificationStatus
import com.fastmask.domain.repository.NotificationStatusProvider
import com.fastmask.domain.repository.ClearRecentSearchesResult
import com.fastmask.domain.repository.PinnedMasksRepository
import com.fastmask.domain.repository.RecentSearchesRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SessionSnapshot
import com.fastmask.domain.repository.SwipeActionSetting
import com.fastmask.domain.repository.ThemeModeSetting
import com.fastmask.domain.repository.WidgetSetting
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.time.Instant

fun mask(
    id: String,
    state: EmailState = EmailState.ENABLED,
    description: String? = null,
    forDomain: String? = null,
    url: String? = null,
    createdAt: Instant? = null,
    lastMessageAt: Instant? = null,
    email: String = "$id@fastmail.com",
    emailPrefix: String? = null,
) = MaskedEmail(
    id = id,
    email = email,
    state = state,
    forDomain = forDomain,
    description = description,
    createdBy = null,
    url = url,
    emailPrefix = emailPrefix,
    createdAt = createdAt,
    lastMessageAt = lastMessageAt,
)

class FakeMaskedEmailRepository(
    var emails: List<MaskedEmail> = emptyList(),
    var failure: Throwable? = null,
    /** Snapshot an offline read returns; null means "nothing cached". */
    var cached: CachedMasks? = null,
    /**
     * Overrides what [getMaskedEmail] answers; null derives from [emails].
     * Lets a test distinguish "server does not know this id" (`success(null)`)
     * from a transport failure.
     */
    var singleResult: Result<MaskedEmail?>? = null,
    /**
     * Overrides what [updateMaskedEmail] and [archiveMaskedEmail] answer when non-null;
     * lets a test exercise the batched-get fallback (`Result.success(null)`).
     */
    var updateResult: Result<MaskedEmail?>? = null,
) : MaskedEmailRepository {

    private val _changes = MutableSharedFlow<MaskedEmailChange>(extraBufferCapacity = 64)
    override val changes: Flow<MaskedEmailChange> = _changes.asSharedFlow()

    fun emitChange(change: MaskedEmailChange) {
        _changes.tryEmit(change)
    }

    private val _cachedSnapshotUpdateEvents = MutableSharedFlow<CachedSnapshotUpdate>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val cachedSnapshotUpdateEvents: Flow<CachedSnapshotUpdate> =
        _cachedSnapshotUpdateEvents.asSharedFlow()

    override val cachedSnapshotUpdates: Flow<Unit> = _cachedSnapshotUpdateEvents.map { }

    fun emitCachedSnapshotUpdate(kind: CachedSnapshotUpdate = CachedSnapshotUpdate.CONTENT) {
        _cachedSnapshotUpdateEvents.tryEmit(kind)
    }

    var beforeCachedRead: (suspend () -> Unit)? = null

    override suspend fun cachedMaskedEmails(): CachedMasks? {
        beforeCachedRead?.invoke()
        return cached
    }

    /** Synchronous memory-cache snapshot returned by [peekMaskedEmail]; null skips frame-0 seeding. */
    var peeked: MaskedEmail? = null

    override fun peekMaskedEmail(id: String): MaskedEmail? = peeked?.takeIf { it.id == id }

    var getCalls = 0
    var createCalls = 0
    var updateCalls = 0
    var batchUpdateCalls = 0
    var archiveCalls = 0
    var batchArchiveCalls = 0
    var destroyCalls = 0
    var batchDestroyCalls = 0
    var getSingleCalls = 0
    var lastDestroyId: String? = null
    var lastBatchDestroyIds: List<String>? = null
    var lastUpdateId: String? = null
    var lastUpdateParams: UpdateMaskedEmailParams? = null
    var lastBatchUpdates: Map<String, UpdateMaskedEmailParams>? = null
    var lastBatchArchiveIds: List<String>? = null
    var lastCreateParams: CreateMaskedEmailParams? = null
    var lastCreateExpectedGeneration: Long? = null
    var lastUpdateExpectedGeneration: Long? = null
    var lastArchiveExpectedGeneration: Long? = null
    var lastBatchUpdateExpectedGeneration: Long? = null
    var lastBatchArchiveExpectedGeneration: Long? = null
    var lastGetSingleId: String? = null
    var batchResult: Result<BatchMutationResult>? = null
    var batchDestroyResult: Result<BatchMutationResult>? = null

    /**
     * Runs before the single-mask fetch answers, so a test can hold the fresh
     * response back and assert against what the cache seed rendered first.
     */
    var beforeGetSingle: (suspend () -> Unit)? = null

    /**
     * Runs before the fetch answers, so a test can interleave something with an
     * in-flight request — e.g. a sign-out landing before the response does.
     */
    var beforeGet: (suspend () -> Unit)? = null
    var beforeCreate: (suspend () -> Unit)? = null
    var beforeUpdate: (suspend () -> Unit)? = null
    var beforeArchive: (suspend () -> Unit)? = null
    var beforeDestroy: (suspend () -> Unit)? = null
    var beforeBatchUpdate: (suspend () -> Unit)? = null
    var beforeBatchDestroy: (suspend () -> Unit)? = null
    var createFailure: Throwable? = null
    var updateFailure: Throwable? = null
    var destroyFailure: Throwable? = null

    override suspend fun getMaskedEmails(): Result<List<MaskedEmail>> {
        getCalls++
        beforeGet?.invoke()
        failure?.let { return Result.failure(it) }
        return Result.success(emails)
    }

    override suspend fun getMaskedEmail(id: String): Result<MaskedEmail?> {
        getSingleCalls++
        lastGetSingleId = id
        beforeGetSingle?.invoke()
        singleResult?.let { return it }
        failure?.let { return Result.failure(it) }
        return Result.success(emails.find { it.id == id })
    }

    override suspend fun createMaskedEmail(params: CreateMaskedEmailParams): Result<MaskedEmail> =
        createMaskedEmail(params, expectedGeneration = null)

    override suspend fun createMaskedEmail(
        params: CreateMaskedEmailParams,
        expectedGeneration: Long?,
    ): Result<MaskedEmail> {
        createCalls++
        lastCreateParams = params
        lastCreateExpectedGeneration = expectedGeneration
        beforeCreate?.invoke()
        (createFailure ?: failure)?.let { return Result.failure(it) }
        val created = mask(
            id = "created",
            state = params.state,
            description = params.description,
            forDomain = params.forDomain,
            url = params.url,
            emailPrefix = params.emailPrefix,
        )
        emails = emails.filterNot { it.id == created.id } + created
        _changes.tryEmit(MaskedEmailChange.Upserted(created))
        return Result.success(created)
    }

    override suspend fun updateMaskedEmail(id: String, params: UpdateMaskedEmailParams): Result<MaskedEmail?> =
        updateMaskedEmail(id, params, expectedGeneration = null)

    override suspend fun updateMaskedEmail(
        id: String,
        params: UpdateMaskedEmailParams,
        expectedGeneration: Long?,
    ): Result<MaskedEmail?> {
        updateCalls++
        lastUpdateId = id
        lastUpdateParams = params
        lastUpdateExpectedGeneration = expectedGeneration
        val before = emails.find { it.id == id }
        beforeUpdate?.invoke()
        (updateFailure ?: failure)?.let { return Result.failure(it) }
        updateResult?.let { result ->
            result.onSuccess { updated ->
                if (updated != null) {
                    emails = emails.map { if (it.id == id) updated else it }
                    _changes.tryEmit(MaskedEmailChange.Upserted(updated))
                } else {
                    _changes.tryEmit(MaskedEmailChange.FullRefresh())
                }
            }
            return result
        }
        val after = emails.find { it.id == id }
        val updated = if (after != null && after != before) {
            after
        } else {
            after?.copy(
                state = params.state ?: after.state,
                forDomain = params.forDomain ?: after.forDomain,
                description = params.description ?: after.description,
                url = if (params.clearsUrl) null else params.urlToSet ?: after.url,
            )
        }
        if (updated != null) {
            emails = emails.map { if (it.id == id) updated else it }
            _changes.tryEmit(MaskedEmailChange.Upserted(updated))
        } else {
            _changes.tryEmit(MaskedEmailChange.FullRefresh())
        }
        return Result.success(updated)
    }

    override suspend fun updateMaskedEmails(
        updates: Map<String, UpdateMaskedEmailParams>,
    ): Result<BatchMutationResult> = updateMaskedEmails(updates, expectedGeneration = null)

    override suspend fun updateMaskedEmails(
        updates: Map<String, UpdateMaskedEmailParams>,
        expectedGeneration: Long?,
    ): Result<BatchMutationResult> {
        batchUpdateCalls++
        lastBatchUpdates = updates
        lastBatchUpdateExpectedGeneration = expectedGeneration
        beforeBatchUpdate?.invoke()
        batchResult?.let { result ->
            if (result.getOrNull()?.hasSuccesses == true) _changes.tryEmit(MaskedEmailChange.FullRefresh())
            return result
        }
        failure?.let { return Result.failure(it) }
        if (updates.isNotEmpty()) _changes.tryEmit(MaskedEmailChange.FullRefresh())
        return Result.success(BatchMutationResult(succeededIds = updates.keys.toSet(), failedIds = emptySet()))
    }

    override suspend fun archiveMaskedEmail(id: String): Result<MaskedEmail?> =
        archiveMaskedEmail(id, expectedGeneration = null)

    override suspend fun archiveMaskedEmail(
        id: String,
        expectedGeneration: Long?,
    ): Result<MaskedEmail?> {
        archiveCalls++
        lastArchiveExpectedGeneration = expectedGeneration
        beforeArchive?.invoke()
        failure?.let { return Result.failure(it) }
        updateResult?.let { result ->
            result.onSuccess { archived ->
                if (archived != null) {
                    emails = emails.map { if (it.id == id) archived else it }
                    _changes.tryEmit(MaskedEmailChange.Upserted(archived))
                } else {
                    _changes.tryEmit(MaskedEmailChange.FullRefresh())
                }
            }
            return result
        }
        val updated = emails.find { it.id == id }?.copy(state = EmailState.DELETED)
        if (updated != null) {
            emails = emails.map { if (it.id == id) updated else it }
            _changes.tryEmit(MaskedEmailChange.Upserted(updated))
        } else {
            _changes.tryEmit(MaskedEmailChange.FullRefresh())
        }
        return Result.success(updated)
    }

    override suspend fun archiveMaskedEmails(ids: Collection<String>): Result<BatchMutationResult> =
        archiveMaskedEmails(ids, expectedGeneration = null)

    override suspend fun archiveMaskedEmails(
        ids: Collection<String>,
        expectedGeneration: Long?,
    ): Result<BatchMutationResult> {
        batchArchiveCalls++
        lastBatchArchiveIds = ids.toList()
        lastBatchArchiveExpectedGeneration = expectedGeneration
        beforeBatchUpdate?.invoke()
        batchResult?.let { result ->
            if (result.getOrNull()?.hasSuccesses == true) _changes.tryEmit(MaskedEmailChange.FullRefresh())
            return result
        }
        failure?.let { return Result.failure(it) }
        if (ids.isNotEmpty()) _changes.tryEmit(MaskedEmailChange.FullRefresh())
        return Result.success(BatchMutationResult(succeededIds = ids.toSet(), failedIds = emptySet()))
    }

    override suspend fun destroyMaskedEmail(id: String): Result<Unit> {
        destroyCalls++
        lastDestroyId = id
        beforeDestroy?.invoke()
        (destroyFailure ?: failure)?.let { return Result.failure(it) }
        emails = emails.filterNot { it.id == id }
        _changes.tryEmit(MaskedEmailChange.Destroyed(id))
        return Result.success(Unit)
    }

    override suspend fun destroyMaskedEmails(ids: Collection<String>): Result<BatchMutationResult> {
        batchDestroyCalls++
        lastBatchDestroyIds = ids.toList()
        beforeBatchDestroy?.invoke()
        batchDestroyResult?.let { result ->
            result.getOrNull()?.succeededIds?.takeIf { it.isNotEmpty() }?.let { succeeded ->
                emails = emails.filterNot { it.id in succeeded }
                _changes.tryEmit(MaskedEmailChange.BatchDestroyed(succeeded))
            }
            return result
        }
        (destroyFailure ?: failure)?.let { return Result.failure(it) }
        val idSet = ids.toSet()
        if (idSet.isNotEmpty()) {
            emails = emails.filterNot { it.id in idSet }
            _changes.tryEmit(MaskedEmailChange.BatchDestroyed(idSet))
        }
        return Result.success(BatchMutationResult(succeededIds = idSet, failedIds = emptySet()))
    }
}

class FakeSessionRepository(
    initial: Session = Session.SIGNED_OUT,
    var signInResult: Result<Unit> = Result.success(Unit),
    /** Thrown by [enterDemo], to simulate a failed DataStore write. */
    var enterDemoFailure: Throwable? = null,
    initialOnboarding: AccountOnboardingState = AccountOnboardingState(),
) : SessionRepository {
    private val mutex = Mutex()
    private val _accountGeneration = MutableStateFlow(0L)
    override val accountGeneration: Long get() = _accountGeneration.value
    override val accountGenerationFlow: StateFlow<Long> = _accountGeneration
    @Volatile
    override var accountOwner: String? = null
    @Volatile
    var accountTokenFingerprint: String? = null

    override fun accountOwnerFor(token: String): String? {
        val owner = accountOwner ?: return null
        val expected = accountTokenFingerprint ?: return owner
        return owner.takeIf { expected == token.sha256Hex() }
    }
    private val _session = MutableStateFlow(initial)
    override val session: StateFlow<Session> = _session
    private val tutorial = MutableStateFlow(false)
    override val tutorialCompleted: StateFlow<Boolean> = tutorial
    private val onboarding = MutableStateFlow(initialOnboarding)
    override val accountOnboarding: StateFlow<AccountOnboardingState> = onboarding

    var signInCalls = 0
    var lastToken: String? = null
    var enterDemoCalls = 0
    var signOutCalls = 0

    override suspend fun current(): Session = currentSnapshot().session

    override suspend fun currentSnapshot(): SessionSnapshot = mutex.withLock {
        SessionSnapshot(_session.value, _accountGeneration.value)
    }

    override suspend fun runIfCurrentAccount(
        expectedGeneration: Long,
        action: suspend () -> Unit,
    ): Boolean = withCurrentAccount(expectedGeneration) { action() } != null

    override suspend fun <T> withCurrentAccount(
        expectedGeneration: Long,
        block: suspend () -> T,
    ): T? = mutex.withLock {
        if (_session.value != Session.ACCOUNT || _accountGeneration.value != expectedGeneration) {
            return@withLock null
        }
        block()
    }

    override suspend fun <T> runIfNotAccount(
        expectedGeneration: Long,
        block: suspend () -> T,
    ): T? = mutex.withLock {
        if (_session.value == Session.ACCOUNT || _accountGeneration.value != expectedGeneration) {
            return@withLock null
        }
        block()
    }

    override suspend fun signIn(token: String): Result<Unit> = mutex.withLock {
        signInCalls++
        lastToken = token
        signInResult.onSuccess {
            _accountGeneration.value += 1L
            _session.value = Session.ACCOUNT
        }
    }

    override suspend fun enterDemo() = mutex.withLock {
        enterDemoCalls++
        enterDemoFailure?.let { throw it }
        _accountGeneration.value += 1L
        tutorial.value = false
        onboarding.value = AccountOnboardingState()
        _session.value = Session.DEMO
    }

    override suspend fun signOut() = mutex.withLock {
        signOutCalls++
        _accountGeneration.value += 1L
        tutorial.value = false
        onboarding.value = AccountOnboardingState()
        _session.value = Session.SIGNED_OUT
    }

    override suspend fun completeTutorial() {
        tutorial.value = true
    }

    override suspend fun markQuickAccessPromptShown(expectedGeneration: Long): Boolean =
        runIfCurrentAccount(expectedGeneration) {
            onboarding.value = onboarding.value.copy(quickAccessPromptShown = true)
        }

    override suspend fun recordQuickAccessPromptForegroundImpression(expectedGeneration: Long): Boolean =
        runIfCurrentAccount(expectedGeneration) {
            val current = onboarding.value
            val nextImpressions = (current.quickAccessPromptImpressions + 1)
                .coerceAtMost(AccountOnboardingState.MAX_QUICK_ACCESS_FOREGROUND_IMPRESSIONS)
            onboarding.value = current.copy(
                quickAccessPromptImpressions = nextImpressions,
                quickAccessPromptShown = current.quickAccessPromptShown ||
                    nextImpressions >= AccountOnboardingState.MAX_QUICK_ACCESS_FOREGROUND_IMPRESSIONS,
            )
        }
    override suspend fun dismissHygieneBanner(
        flaggedCount: Int,
        dismissedAtMillis: Long,
        expectedGeneration: Long,
    ): Boolean = mutex.withLock {
        if (_session.value == Session.SIGNED_OUT || _accountGeneration.value != expectedGeneration) {
            return@withLock false
        }
        onboarding.value = onboarding.value.copy(
            hygieneBannerDismissedCount = flaggedCount.coerceAtLeast(0),
            hygieneBannerDismissedAtMillis = dismissedAtMillis,
        )
        true
    }
}

class FakeAppLockSetting(
    enabled: Boolean = false,
    timeout: AppLockTimeout = AppLockTimeout.DEFAULT,
) : AppLockSetting {
    private val state = MutableStateFlow(enabled)
    private val timeoutState = MutableStateFlow(timeout)
    var enabled: Boolean
        get() = state.value
        set(value) {
            state.value = value
        }
    var timeout: AppLockTimeout
        get() = timeoutState.value
        set(value) {
            timeoutState.value = value
        }

    val setCalls = mutableListOf<Boolean>()
    val setTimeoutCalls = mutableListOf<AppLockTimeout>()

    override val appLockEnabled: Flow<Boolean> = state
    override val appLockTimeout: Flow<AppLockTimeout> = timeoutState

    override suspend fun isAppLockEnabled(): Boolean = state.value

    override suspend fun lockAtLaunch(): Boolean = state.value

    override suspend fun timeoutAtLaunch(): AppLockTimeout = timeoutState.value

    override suspend fun setAppLockEnabled(enabled: Boolean) {
        setCalls += enabled
        state.value = enabled
    }

    override suspend fun setAppLockTimeout(timeout: AppLockTimeout) {
        setTimeoutCalls += timeout
        timeoutState.value = timeout
    }
}

class FakeWidgetSetting(show: Boolean = false) : WidgetSetting {
    val state = MutableStateFlow(show)
    val setCalls = mutableListOf<Boolean>()

    override val showAddresses: Flow<Boolean> = state

    override suspend fun setShowAddresses(show: Boolean) {
        setCalls += show
        state.value = show
    }
}

class FakeConfirmDisableSetting(initial: Boolean = false) : ConfirmDisableSetting {
    val state = MutableStateFlow(initial)
    val setCalls = mutableListOf<Boolean>()

    override val confirmBeforeDisable: Flow<Boolean> = state

    override suspend fun setConfirmBeforeDisable(confirm: Boolean) {
        setCalls += confirm
        state.value = confirm
    }
}

class FakeAccentSetting(initial: Accent = Accent.AMBER) : AccentSetting {
    val state = MutableStateFlow(initial)
    val setCalls = mutableListOf<Accent>()

    override val accent: Flow<Accent> = state

    override suspend fun setAccent(accent: Accent) {
        setCalls += accent
        state.value = accent
    }
}

class FakeThemeModeSetting(initial: ThemeMode = ThemeMode.DEFAULT) : ThemeModeSetting {
    val state = MutableStateFlow(initial)
    val setCalls = mutableListOf<ThemeMode>()

    override val themeMode: Flow<ThemeMode> = state

    override suspend fun setThemeMode(mode: ThemeMode) {
        setCalls += mode
        state.value = mode
    }
}

class FakeMaskSortSetting(initial: MaskSort = MaskSort.DEFAULT) : MaskSortSetting {
    val state = MutableStateFlow(initial)
    val setCalls = mutableListOf<MaskSort>()

    override val sort: Flow<MaskSort> = state

    override suspend fun setSort(sort: MaskSort) {
        setCalls += sort
        state.value = sort
    }
}

class FakeSwipeActionSetting(
    initialRowTapAction: RowTapAction = RowTapAction.DEFAULT,
    initialStartToEnd: SwipeAction = SwipeAction.DEFAULT_START_TO_END,
    initialEndToStart: SwipeAction = SwipeAction.DEFAULT_END_TO_START,
) : SwipeActionSetting {
    val rowTapActionState = MutableStateFlow(initialRowTapAction)
    val startToEndState = MutableStateFlow(initialStartToEnd)
    val endToStartState = MutableStateFlow(initialEndToStart)
    val setRowTapActionCalls = mutableListOf<RowTapAction>()
    val setStartToEndCalls = mutableListOf<SwipeAction>()
    val setEndToStartCalls = mutableListOf<SwipeAction>()

    override val rowTapAction: Flow<RowTapAction> = rowTapActionState
    override val swipeStartToEnd: Flow<SwipeAction> = startToEndState
    override val swipeEndToStart: Flow<SwipeAction> = endToStartState

    override suspend fun setRowTapAction(action: RowTapAction) {
        setRowTapActionCalls += action
        rowTapActionState.value = action
    }

    override suspend fun setSwipeStartToEnd(action: SwipeAction) {
        setStartToEndCalls += action
        startToEndState.value = action
    }

    override suspend fun setSwipeEndToStart(action: SwipeAction) {
        setEndToStartCalls += action
        endToStartState.value = action
    }
}

class FakeLanguageSetting(initial: Language? = null) : LanguageSetting {
    val state = MutableStateFlow(initial)
    val setCalls = mutableListOf<Language?>()

    override val language: Flow<Language?> = state

    override suspend fun set(language: Language?) {
        setCalls += language
        state.value = language
    }
}

class FakeCrashReportingSetting(initial: Boolean = true) : CrashReportingSetting {
    val state = MutableStateFlow(initial)
    val setCalls = mutableListOf<Boolean>()
    var writeFailure: Throwable? = null

    override val enabled: Flow<Boolean> = state

    override suspend fun setEnabled(enabled: Boolean) {
        setCalls += enabled
        writeFailure?.let { throw it }
        state.value = enabled
    }
}

class FakeMaskExporter(
    private val outputDir: () -> File,
) : MaskExporter {
    private var generation = 0L

    fun cancelInFlight() {
        generation++
    }

    override suspend fun export(fetch: suspend () -> Result<List<MaskedEmail>>): ExportOutcome {
        val started = generation
        val csv = fetch().mapCatching { masks -> MaskCsv.build(masks) }
            .getOrElse { return ExportOutcome.FetchFailed(it) }
        if (started != generation) return ExportOutcome.Cancelled
        val dir = outputDir().apply { mkdirs() }
        val file = File(dir, "fastmask-masks-${System.nanoTime()}.csv").apply { writeText(csv) }
        return ExportOutcome.Written(file)
    }
}

class FakeNotificationPromptSetting(
    var shown: Boolean = false,
    var dismissed: Boolean = false,
    used: Boolean = false,
) : NotificationPromptSetting {
    private val usedFlow = MutableStateFlow(used)
    var used: Boolean
        get() = usedFlow.value
        set(value) {
            usedFlow.value = value
        }

    var writeFailure: Throwable? = null
    val shownWrites = mutableListOf<Boolean>()
    val dismissedWrites = mutableListOf<Boolean>()
    val usedWrites = mutableListOf<Boolean>()

    override val quickMaskUsed: Flow<Boolean> = usedFlow

    override suspend fun notificationPromptShown(): Boolean = shown

    override suspend fun setNotificationPromptShown(shown: Boolean) {
        shownWrites += shown
        writeFailure?.let { throw it }
        this.shown = shown
    }

    override suspend fun notificationRationaleDismissed(): Boolean = dismissed

    override suspend fun setNotificationRationaleDismissed(dismissed: Boolean) {
        dismissedWrites += dismissed
        writeFailure?.let { throw it }
        this.dismissed = dismissed
    }

    override suspend fun quickMaskUsed(): Boolean = usedFlow.value

    override suspend fun setQuickMaskUsed(used: Boolean) {
        usedWrites += used
        writeFailure?.let { throw it }
        usedFlow.value = used
    }
}

class FakeNotificationStatusProvider(
    var status: NotificationStatus = NotificationStatus(
        canPost = true,
        notificationsEnabled = true,
        postPermissionGranted = true,
        requiresRuntimePermission = true,
    ),
) : NotificationStatusProvider {
    override fun currentStatus(): NotificationStatus = status
}

class FakePinnedMasksRepository(
    initial: Set<String> = emptySet(),
) : PinnedMasksRepository {
    val state = MutableStateFlow(initial)
    override val pinnedIds: StateFlow<Set<String>> = state

    val pruneCalls = mutableListOf<Set<String>>()
    val pruneGenerations = mutableListOf<Long?>()
    val toggleGenerations = mutableListOf<Long?>()
    var batchSetPinnedCalls = 0
    var clearCalls = 0
    var writeFailure: Throwable? = null
    var beforeBatchSetPinned: (suspend () -> Unit)? = null

    override suspend fun setPinned(id: String, pinned: Boolean) {
        writeFailure?.let { throw it }
        state.value = if (pinned) state.value + id else state.value - id
    }

    override suspend fun setPinned(ids: Set<String>, pinned: Boolean) {
        if (ids.isEmpty()) return
        batchSetPinnedCalls++
        beforeBatchSetPinned?.invoke()
        writeFailure?.let { throw it }
        state.value = if (pinned) state.value + ids else state.value - ids
    }

    override suspend fun togglePinned(id: String): Boolean =
        togglePinned(id, expectedGeneration = null)

    override suspend fun togglePinned(id: String, expectedGeneration: Long?): Boolean {
        toggleGenerations += expectedGeneration
        writeFailure?.let { throw it }
        val nowPinned = id !in state.value
        state.value = if (nowPinned) state.value + id else state.value - id
        return nowPinned
    }

    override suspend fun prune(validIds: Set<String>, expectedGeneration: Long?) {
        pruneCalls += validIds
        pruneGenerations += expectedGeneration
        writeFailure?.let { throw it }
        state.value = state.value.filterTo(LinkedHashSet()) { it in validIds }
    }

    override suspend fun clear() {
        clearCalls++
        state.value = emptySet()
    }
}

class FakeDefaultPrefixSetting(
    initial: String = "",
    var readFailure: Throwable? = null,
    var writeFailure: Throwable? = null,
) : DefaultPrefixSetting {
    private val state = MutableStateFlow(MaskPrefix.sanitize(initial).take(MaskPrefix.MAX_LENGTH))
    override val defaultPrefix: Flow<String> = state

    val writes = mutableListOf<String>()

    override suspend fun currentDefaultPrefix(): String {
        readFailure?.let { throw it }
        return state.value
    }

    override suspend fun setDefaultPrefix(prefix: String) {
        writeFailure?.let { throw it }
        val sanitized = MaskPrefix.sanitize(prefix).take(MaskPrefix.MAX_LENGTH)
        writes += sanitized
        state.value = sanitized
    }
}

class FakeRecentSearchesRepository(
    initial: List<String> = emptyList(),
) : RecentSearchesRepository {
    private val state = MutableStateFlow(initial)
    override val recentSearches: Flow<List<String>> = state

    val recordCalls = mutableListOf<Pair<String, Long?>>()
    val removeCalls = mutableListOf<Pair<String, Long?>>()
    val clearGenerations = mutableListOf<Long?>()
    var writeFailure: Throwable? = null
    var clearResult: ClearRecentSearchesResult = ClearRecentSearchesResult.CLEARED

    fun setQueries(queries: List<String>) {
        state.value = queries
    }

    override suspend fun record(query: String, expectedGeneration: Long?) {
        writeFailure?.let { throw it }
        val trimmed = query.trim().take(256)
        if (trimmed.isEmpty()) return
        recordCalls += trimmed to expectedGeneration
        val deduplicated = state.value.filterNot { it.equals(trimmed, ignoreCase = true) }
        state.value = (listOf(trimmed) + deduplicated).take(25)
    }

    override suspend fun remove(query: String, expectedGeneration: Long?) {
        writeFailure?.let { throw it }
        removeCalls += query to expectedGeneration
        val trimmed = query.trim()
        state.value = state.value.filterNot { it.equals(trimmed, ignoreCase = true) }
    }

    override suspend fun clear(expectedGeneration: Long?): ClearRecentSearchesResult {
        writeFailure?.let { throw it }
        clearGenerations += expectedGeneration
        if (clearResult == ClearRecentSearchesResult.CLEARED) {
            state.value = emptyList()
        }
        return clearResult
    }
}
