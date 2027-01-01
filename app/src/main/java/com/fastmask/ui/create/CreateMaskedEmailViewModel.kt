package com.fastmask.ui.create

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fastmask.R
import com.fastmask.core.DefaultDispatcher
import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.error.StaleAccountException
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskPrefix
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.DefaultPrefixSetting
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.share.ShareMaskResolver
import com.fastmask.quickmask.QuickMaskProcessSession
import com.fastmask.ui.common.UiError
import com.fastmask.ui.common.UiErrors
import com.fastmask.ui.common.trimToNull
import com.fastmask.ui.routes.NavRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import javax.inject.Inject

@HiltViewModel
class CreateMaskedEmailViewModel internal constructor(
    private val savedStateHandle: SavedStateHandle,
    private val maskedEmailRepository: MaskedEmailRepository,
    private val sessionRepository: SessionRepository,
    private val defaultPrefixSetting: DefaultPrefixSetting,
    private val defaultDispatcher: CoroutineDispatcher,
    internal var processNonceProvider: () -> String,
) : ViewModel() {

    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        maskedEmailRepository: MaskedEmailRepository,
        sessionRepository: SessionRepository,
        defaultPrefixSetting: DefaultPrefixSetting,
        @DefaultDispatcher defaultDispatcher: CoroutineDispatcher,
    ) : this(
        savedStateHandle = savedStateHandle,
        maskedEmailRepository = maskedEmailRepository,
        sessionRepository = sessionRepository,
        defaultPrefixSetting = defaultPrefixSetting,
        defaultDispatcher = defaultDispatcher,
        processNonceProvider = { QuickMaskProcessSession.nonce },
    )

    private var activePrefilledDomain: String = ""

    private var formOrigin: FormOrigin = currentOrigin()

    private val _uiState = MutableStateFlow(restoreOrResetInitialState())
    val uiState: StateFlow<CreateMaskedEmailUiState> = _uiState.asStateFlow()

    private val _events = Channel<CreateMaskedEmailEvent>(Channel.BUFFERED)
    val events: Flow<CreateMaskedEmailEvent> = _events.receiveAsFlow()

    internal var nowProvider: () -> Instant = Instant::now

    internal fun isCreatedEventStillLive(event: CreateMaskedEmailEvent.Created): Boolean =
        event.processNonce == processNonceProvider() &&
            sessionRepository.session.value == event.session &&
            sessionRepository.accountGeneration == event.accountGeneration &&
            sessionRepository.accountOwner == event.accountOwner

    private var cachedMasksByHost: Map<String, List<MaskedEmail>> = emptyMap()
    private var lastIndexedSnapshot: IndexedCacheSnapshot? = null
    private var isPaneActive: Boolean = true
    private var cacheLoadJob: Job? = null
    private var masksApplyJob: Job? = null
    private var backgroundRefreshJob: Job? = null
    private var defaultPrefixJob: Job? = null

    init {
        observeAccountChanges()
        observeCacheUpdates()
        loadCachedMasks()
        loadDefaultPrefix()
    }

    /**
     * Controls whether this ViewModel should actively maintain its host index on cache updates.
     * Standalone routes stay active by default; [MasksWorkspace] toggles this as the Create pane
     * opens and closes so background syncs while hidden do not rebuild the host index.
     */
    fun setPaneActive(active: Boolean) {
        if (isPaneActive == active) return
        isPaneActive = active
        if (!active) {
            cacheLoadJob?.cancel()
            cacheLoadJob = null
            masksApplyJob?.cancel()
            masksApplyJob = null
        } else {
            loadCachedMasks()
        }
    }

    private fun loadDefaultPrefix() {
        defaultPrefixJob?.cancel()
        if (savedStateHandle.contains(KEY_DRAFT_PREFIX)) {
            defaultPrefixJob = null
            return
        }
        defaultPrefixJob = viewModelScope.launch {
            val prefix = runSuspendCatching { defaultPrefixSetting.currentDefaultPrefix() }
                .getOrDefault("")
            val bounded = MaskPrefix.sanitize(prefix).take(MaskPrefix.MAX_LENGTH)
            if (bounded.isEmpty()) return@launch
            _uiState.update { state ->
                if (state.isAccountStale || savedStateHandle.contains(KEY_DRAFT_PREFIX)) {
                    state
                } else {
                    state.copy(
                        emailPrefix = bounded,
                        prefilledPrefix = bounded,
                        prefixErrorRes = prefixErrorFor(bounded),
                    )
                }
            }
        }
    }

    private fun observeAccountChanges() {
        viewModelScope.launch {
            combine(
                sessionRepository.session,
                sessionRepository.accountGenerationFlow,
            ) { session, generation ->
                session to generation
            }.collect { _ ->
                syncFormWithCurrentAccount()
            }
        }
    }

    private fun observeCacheUpdates() {
        viewModelScope.launch {
            maskedEmailRepository.cachedSnapshotUpdates.collectLatest {
                if (!isPaneActive) return@collectLatest
                val cached = maskedEmailRepository.cachedMaskedEmails()
                applyCachedSnapshotIfChanged(cached)
            }
        }
    }

    private fun loadCachedMasks() {
        if (!isPaneActive) return
        cacheLoadJob?.cancel()
        cacheLoadJob = viewModelScope.launch {
            val cached = maskedEmailRepository.cachedMaskedEmails()
            if (!isPaneActive) return@launch
            if (cached != null) {
                applyCachedSnapshotIfChanged(cached)
            } else if (cachedMasksByHost.isNotEmpty() || lastIndexedSnapshot?.masks?.isNotEmpty() == true) {
                updateMasksIndex(emptyList(), contentUpdatedAt = null)
            }
            if (isCacheMissingOrStale(cached)) {
                refreshMasksInBackground()
            }
        }
    }

    private fun applyCachedSnapshotIfChanged(cached: CachedMasks?) {
        val targetMasks = cached?.masks.orEmpty()
        val targetContentUpdatedAt = cached?.contentUpdatedAt
        val previous = lastIndexedSnapshot
        if (previous != null &&
            previous.contentUpdatedAt == targetContentUpdatedAt &&
            (previous.masks === targetMasks || previous.masks == targetMasks)
        ) {
            return
        }
        updateMasksIndex(targetMasks, contentUpdatedAt = targetContentUpdatedAt)
    }

    private fun isCacheMissingOrStale(cached: CachedMasks?): Boolean {
        if (cached == null) return true
        return cached.cachedAt.isBefore(nowProvider().minusMillis(CACHE_STALE_AFTER_MS))
    }

    private fun refreshMasksInBackground() {
        if (!isPaneActive) return
        if (backgroundRefreshJob?.isActive == true) return
        backgroundRefreshJob = viewModelScope.launch {
            runSuspendCatching { maskedEmailRepository.getMaskedEmails() }
                .getOrNull()
                ?.onSuccess { masks ->
                    if (!isPaneActive) return@onSuccess
                    val cached = maskedEmailRepository.cachedMaskedEmails()
                    val matchingContentUpdatedAt = cached
                        ?.takeIf { it.masks === masks || it.masks == masks }
                        ?.contentUpdatedAt
                    val previous = lastIndexedSnapshot
                    if (previous != null &&
                        matchingContentUpdatedAt != null &&
                        previous.contentUpdatedAt == matchingContentUpdatedAt &&
                        (previous.masks === masks || previous.masks == masks)
                    ) {
                        return@onSuccess
                    }
                    updateMasksIndex(masks, contentUpdatedAt = matchingContentUpdatedAt)
                }
        }
    }

    private fun updateMasksIndex(
        masks: List<MaskedEmail>,
        contentUpdatedAt: Instant?,
    ) {
        if (!isPaneActive) return
        masksApplyJob?.cancel()
        masksApplyJob = viewModelScope.launch {
            val indexed = if (masks.isEmpty()) {
                emptyMap()
            } else {
                withContext(defaultDispatcher) {
                    ShareMaskResolver.indexMasksByHost(masks)
                }
            }
            if (!isPaneActive) return@launch
            cachedMasksByHost = indexed
            lastIndexedSnapshot = IndexedCacheSnapshot(
                contentUpdatedAt = contentUpdatedAt,
                masks = masks,
            )
            _uiState.update { state ->
                if (state.isAccountStale) {
                    state.copy(duplicateMasks = emptyList())
                } else {
                    state.copy(
                        duplicateMasks = ShareMaskResolver.findMasksForDomain(state.forDomain, indexed),
                    )
                }
            }
        }
    }

    private fun prefixErrorFor(sanitized: String): Int? = when (MaskPrefix.validate(sanitized)) {
        MaskPrefix.Error.TOO_LONG -> R.string.create_email_error_prefix_length
        MaskPrefix.Error.INVALID_CHARS -> R.string.create_email_error_prefix_chars
        null -> null
    }

    fun onPrefixChange(prefix: String) {
        if (!ensureEditableOrigin()) return
        defaultPrefixJob?.cancel()
        defaultPrefixJob = null
        // Validate what is stored, not what was typed: the field keeps the first MAX_LENGTH
        // characters, and an error about the discarded tail would sit on a valid prefix and
        // block Create until the next keystroke.
        val bounded = MaskPrefix.sanitize(prefix).take(MaskPrefix.MAX_LENGTH)
        val errorRes = prefixErrorFor(bounded)
        savedStateHandle[KEY_DRAFT_PREFIX] = bounded
        persistFormOrigin(formOrigin)
        _uiState.update { it.copy(emailPrefix = bounded, prefixErrorRes = errorRes) }
    }

    fun onDomainChange(domain: String) {
        if (!ensureEditableOrigin()) return
        savedStateHandle[KEY_DRAFT_DOMAIN] = domain
        persistFormOrigin(formOrigin)
        _uiState.update {
            it.copy(
                forDomain = domain,
                duplicateMasks = ShareMaskResolver.findMasksForDomain(domain, cachedMasksByHost),
            )
        }
    }

    fun onDescriptionChange(description: String) {
        if (!ensureEditableOrigin()) return
        savedStateHandle[KEY_DRAFT_DESCRIPTION] = description
        persistFormOrigin(formOrigin)
        _uiState.update { it.copy(description = description) }
    }

    fun onUrlChange(url: String) {
        if (!ensureEditableOrigin()) return
        savedStateHandle[KEY_DRAFT_URL] = url
        persistFormOrigin(formOrigin)
        _uiState.update { it.copy(url = url) }
    }

    fun onStateChange(state: EmailState) {
        if (!ensureEditableOrigin()) return
        savedStateHandle[KEY_DRAFT_STATE] = state.name
        persistFormOrigin(formOrigin)
        _uiState.update { it.copy(initialState = state) }
    }

    private var createJob: Job? = null

    fun resetForm(forDomain: String = "") {
        // A create still in flight belongs to the form that is being thrown away: its answer must
        // neither navigate away from, nor put an error on, the fresh one.
        createJob?.cancel()
        createJob = null
        defaultPrefixJob?.cancel()
        defaultPrefixJob = null
        formOrigin = currentOrigin()
        clearPersistedDraftAndTombstonePrefill()
        if (forDomain.isNotEmpty()) {
            savedStateHandle[KEY_DRAFT_DOMAIN] = forDomain
            persistFormOrigin(formOrigin)
        }
        _uiState.value = CreateMaskedEmailUiState(
            forDomain = forDomain,
            prefilledDomain = forDomain,
            duplicateMasks = ShareMaskResolver.findMasksForDomain(forDomain, cachedMasksByHost),
        )
        if (isPaneActive) {
            loadCachedMasks()
        }
        loadDefaultPrefix()
    }

    fun create() {
        val state = _uiState.value
        if (state.prefixErrorRes != null) return
        // The button's `enabled` flips only on the next recomposition, so two taps in
        // one frame would otherwise create two real masks.
        if (state.isLoading) return
        if (state.isAccountStale) return

        val entryOrigin = currentOrigin()
        if (entryOrigin.session == Session.SIGNED_OUT) return
        if (formOrigin.session == Session.SIGNED_OUT) {
            // A fresh signed-out form may bind to an active session at most once.
            formOrigin = entryOrigin
            if (hasPersistedDraftFields() || activePrefilledDomain.isNotEmpty()) {
                persistFormOrigin(formOrigin)
            }
        } else if (!matchesLiveOrigin(formOrigin, entryOrigin)) {
            invalidateStaleForm()
            return
        }

        val pendingDefaultPrefixJob = defaultPrefixJob
        _uiState.update { it.copy(isLoading = true, error = null) }
        createJob = viewModelScope.launch {
            pendingDefaultPrefixJob?.join()
            val snapshot = sessionRepository.currentSnapshot()
            val originSession = snapshot.session
            val originGeneration = snapshot.accountGeneration
            val originOwner = sessionRepository.accountOwner
            val originProcessNonce = processNonceProvider()
            if (originSession == Session.SIGNED_OUT ||
                originSession != entryOrigin.session ||
                originGeneration != entryOrigin.generation ||
                originOwner != entryOrigin.owner ||
                originProcessNonce != entryOrigin.processNonce ||
                sessionRepository.accountGeneration != originGeneration ||
                sessionRepository.session.value != originSession ||
                sessionRepository.accountOwner != originOwner
            ) {
                invalidateStaleForm()
                return@launch
            }
            val resolvedPrefix = if (savedStateHandle.contains(KEY_DRAFT_PREFIX)) {
                state.emailPrefix
            } else {
                _uiState.value.emailPrefix
            }
            // An empty field means "not set", not "clear".
            val params = CreateMaskedEmailParams(
                state = state.initialState,
                forDomain = state.forDomain.trimToNull(),
                description = state.description.trimToNull(),
                emailPrefix = resolvedPrefix.trimToNull(),
                url = state.url.trimToNull(),
            )

            maskedEmailRepository.createMaskedEmail(
                params = params,
                expectedGeneration = originGeneration,
            ).fold(
                onSuccess = { email ->
                    if (sessionRepository.accountGeneration != originGeneration ||
                        sessionRepository.session.value != originSession ||
                        sessionRepository.accountOwner != originOwner ||
                        processNonceProvider() != originProcessNonce
                    ) {
                        invalidateStaleForm()
                        return@fold
                    }
                    // isLoading stays up: the screen is about to be left (or the form reset), and
                    // clearing it here reopened the submit button for the frames until then.
                    _events.send(
                        CreateMaskedEmailEvent.Created(
                            id = email.id,
                            email = email.email,
                            session = originSession,
                            accountGeneration = originGeneration,
                            accountOwner = originOwner,
                            processNonce = originProcessNonce,
                        ),
                    )
                },
                onFailure = { error ->
                    if (error is StaleAccountException) {
                        invalidateStaleForm()
                        return@fold
                    }
                    if (sessionRepository.accountGeneration != originGeneration ||
                        sessionRepository.session.value != originSession ||
                        sessionRepository.accountOwner != originOwner ||
                        processNonceProvider() != originProcessNonce
                    ) {
                        invalidateStaleForm()
                        return@fold
                    }
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            error = UiErrors.of(error, R.string.error_create_mask, retryable = true)
                        )
                    }
                }
            )
        }
    }

    private fun currentOrigin(): FormOrigin = FormOrigin(
        session = sessionRepository.session.value,
        generation = sessionRepository.accountGeneration,
        owner = sessionRepository.accountOwner,
        processNonce = processNonceProvider(),
    )

    private fun readRoutePrefilledDomain(): String {
        if (savedStateHandle.get<Boolean>(KEY_PREFILL_TOMBSTONED) == true) return ""
        return savedStateHandle.get<String>(NavRoutes.ARG_FOR_DOMAIN)
            ?.takeIf { it.isNotBlank() }
            .orEmpty()
    }

    private fun restoreOrResetInitialState(): CreateMaskedEmailUiState {
        val current = formOrigin
        val routePrefill = readRoutePrefilledDomain()
        if (!hasPersistedDraftFields()) {
            if (routePrefill.isEmpty()) {
                activePrefilledDomain = ""
                clearPersistedOrigin()
                return CreateMaskedEmailUiState()
            }
            val savedOrigin = readPersistedOrigin()
            if (savedOrigin == null) {
                // First admission of a route prefill: bind it to the admitting account origin.
                activePrefilledDomain = routePrefill
                persistFormOrigin(current)
                return CreateMaskedEmailUiState(
                    forDomain = routePrefill,
                    prefilledDomain = routePrefill,
                )
            }
            if (!canRestorePersistedDraft(savedOrigin, current)) {
                clearPersistedDraftAndTombstonePrefill()
                return CreateMaskedEmailUiState()
            }
            // Refresh persisted process/generation after a valid cross-process same-owner restore.
            activePrefilledDomain = routePrefill
            persistFormOrigin(current)
            return CreateMaskedEmailUiState(
                forDomain = routePrefill,
                prefilledDomain = routePrefill,
            )
        }

        val savedOrigin = readPersistedOrigin()
        if (!canRestorePersistedDraft(savedOrigin, current)) {
            clearPersistedDraftAndTombstonePrefill()
            return CreateMaskedEmailUiState()
        }

        // Refresh persisted process/generation after a valid cross-process same-owner restore.
        activePrefilledDomain = routePrefill
        persistFormOrigin(current)
        val initialPrefix = savedStateHandle.get<String>(KEY_DRAFT_PREFIX).orEmpty()
        return CreateMaskedEmailUiState(
            emailPrefix = initialPrefix,
            prefixErrorRes = prefixErrorFor(initialPrefix),
            forDomain = savedStateHandle.get<String>(KEY_DRAFT_DOMAIN) ?: routePrefill,
            prefilledDomain = routePrefill,
            description = savedStateHandle.get<String>(KEY_DRAFT_DESCRIPTION).orEmpty(),
            url = savedStateHandle.get<String>(KEY_DRAFT_URL).orEmpty(),
            initialState = savedStateHandle.get<String>(KEY_DRAFT_STATE)
                ?.let { name -> runCatching { EmailState.valueOf(name) }.getOrNull() }
                ?: EmailState.ENABLED,
        )
    }

    private fun canRestorePersistedDraft(
        savedOrigin: FormOrigin?,
        current: FormOrigin,
    ): Boolean {
        if (savedOrigin == null) return false
        if (savedOrigin.processNonce.isBlank()) return false
        if (savedOrigin.session != current.session) return false
        return when (current.session) {
            Session.ACCOUNT -> {
                if (savedOrigin.processNonce == current.processNonce) {
                    savedOrigin.generation == current.generation &&
                        savedOrigin.owner == current.owner
                } else {
                    !savedOrigin.owner.isNullOrBlank() &&
                        savedOrigin.owner == current.owner
                }
            }
            Session.DEMO,
            Session.SIGNED_OUT,
            -> savedOrigin.processNonce == current.processNonce &&
                savedOrigin.generation == current.generation
        }
    }

    private fun matchesLiveOrigin(expected: FormOrigin, current: FormOrigin): Boolean =
        expected.session == current.session &&
            expected.generation == current.generation &&
            expected.owner == current.owner &&
            expected.processNonce == current.processNonce

    private fun syncFormWithCurrentAccount() {
        if (_uiState.value.isAccountStale) return
        val current = currentOrigin()
        if (formOrigin.session == Session.SIGNED_OUT) {
            if (current.session != Session.SIGNED_OUT) {
                formOrigin = current
                if (hasPersistedDraftFields() || activePrefilledDomain.isNotEmpty()) {
                    persistFormOrigin(formOrigin)
                }
            }
            return
        }
        if (!matchesLiveOrigin(formOrigin, current)) {
            invalidateStaleForm()
        }
    }

    private fun ensureEditableOrigin(): Boolean {
        if (_uiState.value.isAccountStale) return false
        val current = currentOrigin()
        if (formOrigin.session == Session.SIGNED_OUT) {
            if (current.session != Session.SIGNED_OUT) {
                formOrigin = current
            }
            return true
        }
        if (!matchesLiveOrigin(formOrigin, current)) {
            invalidateStaleForm()
            return false
        }
        return true
    }

    private fun invalidateStaleForm() {
        createJob?.cancel()
        createJob = null
        defaultPrefixJob?.cancel()
        defaultPrefixJob = null
        cacheLoadJob?.cancel()
        cacheLoadJob = null
        masksApplyJob?.cancel()
        masksApplyJob = null
        cachedMasksByHost = emptyMap()
        lastIndexedSnapshot = null
        clearPersistedDraftAndTombstonePrefill()
        _uiState.value = CreateMaskedEmailUiState(isAccountStale = true)
    }

    private fun hasPersistedDraftFields(): Boolean =
        savedStateHandle.contains(KEY_DRAFT_PREFIX) ||
            savedStateHandle.contains(KEY_DRAFT_DOMAIN) ||
            savedStateHandle.contains(KEY_DRAFT_DESCRIPTION) ||
            savedStateHandle.contains(KEY_DRAFT_URL) ||
            savedStateHandle.contains(KEY_DRAFT_STATE)

    private fun readPersistedOrigin(): FormOrigin? {
        val sessionName = savedStateHandle.get<String>(KEY_DRAFT_ORIGIN_SESSION) ?: return null
        val session = runCatching { Session.valueOf(sessionName) }.getOrNull() ?: return null
        val generation = savedStateHandle.get<Long>(KEY_DRAFT_ORIGIN_GENERATION) ?: return null
        val processNonce = savedStateHandle.get<String>(KEY_DRAFT_ORIGIN_PROCESS_NONCE)
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val owner = savedStateHandle.get<String>(KEY_DRAFT_ORIGIN_OWNER)
        return FormOrigin(
            session = session,
            generation = generation,
            owner = owner,
            processNonce = processNonce,
        )
    }

    private fun persistFormOrigin(origin: FormOrigin) {
        savedStateHandle[KEY_DRAFT_ORIGIN_SESSION] = origin.session.name
        savedStateHandle[KEY_DRAFT_ORIGIN_GENERATION] = origin.generation
        savedStateHandle[KEY_DRAFT_ORIGIN_PROCESS_NONCE] = origin.processNonce
        if (origin.owner != null) {
            savedStateHandle[KEY_DRAFT_ORIGIN_OWNER] = origin.owner
        } else {
            savedStateHandle.remove<String>(KEY_DRAFT_ORIGIN_OWNER)
        }
    }

    private fun clearPersistedOrigin() {
        savedStateHandle.remove<String>(KEY_DRAFT_ORIGIN_SESSION)
        savedStateHandle.remove<Long>(KEY_DRAFT_ORIGIN_GENERATION)
        savedStateHandle.remove<String>(KEY_DRAFT_ORIGIN_OWNER)
        savedStateHandle.remove<String>(KEY_DRAFT_ORIGIN_PROCESS_NONCE)
    }

    private fun clearPersistedDraft() {
        savedStateHandle.remove<String>(KEY_DRAFT_PREFIX)
        savedStateHandle.remove<String>(KEY_DRAFT_DOMAIN)
        savedStateHandle.remove<String>(KEY_DRAFT_DESCRIPTION)
        savedStateHandle.remove<String>(KEY_DRAFT_URL)
        savedStateHandle.remove<String>(KEY_DRAFT_STATE)
        clearPersistedOrigin()
    }

    private fun clearPersistedDraftAndTombstonePrefill() {
        clearPersistedDraft()
        if (savedStateHandle.contains(NavRoutes.ARG_FOR_DOMAIN)) {
            savedStateHandle[NavRoutes.ARG_FOR_DOMAIN] = ""
        }
        savedStateHandle[KEY_PREFILL_TOMBSTONED] = true
        activePrefilledDomain = ""
    }

    private data class IndexedCacheSnapshot(
        val contentUpdatedAt: Instant?,
        val masks: List<MaskedEmail>,
    )

    private data class FormOrigin(
        val session: Session,
        val generation: Long,
        val owner: String?,
        val processNonce: String,
    )

    companion object {
        internal const val CACHE_STALE_AFTER_MS = 30_000L
    }
}

data class CreateMaskedEmailUiState(
    val emailPrefix: String = "",
    val forDomain: String = "",
    val description: String = "",
    val url: String = "",
    val initialState: EmailState = EmailState.ENABLED,
    val isLoading: Boolean = false,
    val error: UiError? = null,
    val prefixErrorRes: Int? = null,
    /** The prefix the form opened with from the user's default prefix setting. Opening with it is not an edit worth a discard dialog. */
    val prefilledPrefix: String = "",
    /** The domain the form opened with (a share). Opening with it is not an edit worth a discard dialog. */
    val prefilledDomain: String = "",
    /** Cached masks matching the current [forDomain], ordered with enabled masks first. */
    val duplicateMasks: List<MaskedEmail> = emptyList(),
    /** True after the active account changed away from the form's bound origin; clears drafts and disables submit. */
    val isAccountStale: Boolean = false,
) {
    val isDirty: Boolean
        get() = emailPrefix != prefilledPrefix || forDomain != prefilledDomain ||
            description.isNotEmpty() || url.isNotEmpty() ||
            initialState != EmailState.ENABLED
}

sealed class CreateMaskedEmailEvent {
    data class Created(
        val id: String,
        val email: String,
        val session: Session,
        val accountGeneration: Long,
        val accountOwner: String?,
        val processNonce: String,
    ) : CreateMaskedEmailEvent()
}

private const val KEY_DRAFT_PREFIX = "create_prefix"
private const val KEY_DRAFT_DOMAIN = "create_domain"
private const val KEY_DRAFT_DESCRIPTION = "create_description"
private const val KEY_DRAFT_URL = "create_url"
private const val KEY_DRAFT_STATE = "create_state"
private const val KEY_DRAFT_ORIGIN_SESSION = "create_origin_session"
private const val KEY_DRAFT_ORIGIN_GENERATION = "create_origin_generation"
private const val KEY_DRAFT_ORIGIN_OWNER = "create_origin_owner"
private const val KEY_DRAFT_ORIGIN_PROCESS_NONCE = "create_origin_process_nonce"
private const val KEY_PREFILL_TOMBSTONED = "create_prefill_tombstoned"
