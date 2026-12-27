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
class CreateMaskedEmailViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val maskedEmailRepository: MaskedEmailRepository,
    private val sessionRepository: SessionRepository,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {

    private val initialPrefix = savedStateHandle.get<String>(KEY_DRAFT_PREFIX).orEmpty()

    private val prefilledDomain = savedStateHandle.get<String>(NavRoutes.ARG_FOR_DOMAIN)
        ?.takeIf { it.isNotBlank() }
        .orEmpty()

    private val _uiState = MutableStateFlow(
        CreateMaskedEmailUiState(
            emailPrefix = initialPrefix,
            prefixErrorRes = prefixErrorFor(initialPrefix),
            forDomain = savedStateHandle.get<String>(KEY_DRAFT_DOMAIN) ?: prefilledDomain,
            prefilledDomain = prefilledDomain,
            description = savedStateHandle.get<String>(KEY_DRAFT_DESCRIPTION).orEmpty(),
            url = savedStateHandle.get<String>(KEY_DRAFT_URL).orEmpty(),
            initialState = savedStateHandle.get<String>(KEY_DRAFT_STATE)
                ?.let { name -> runCatching { EmailState.valueOf(name) }.getOrNull() }
                ?: EmailState.ENABLED,
        ),
    )
    val uiState: StateFlow<CreateMaskedEmailUiState> = _uiState.asStateFlow()

    private val _events = Channel<CreateMaskedEmailEvent>(Channel.BUFFERED)
    val events: Flow<CreateMaskedEmailEvent> = _events.receiveAsFlow()

    internal var nowProvider: () -> Instant = Instant::now

    internal var processNonceProvider: () -> String = { QuickMaskProcessSession.nonce }

    internal fun isCreatedEventStillLive(event: CreateMaskedEmailEvent.Created): Boolean =
        event.processNonce == processNonceProvider() &&
            sessionRepository.session.value == event.session &&
            sessionRepository.accountGeneration == event.accountGeneration &&
            sessionRepository.accountOwner == event.accountOwner

    private var cachedMasksByHost: Map<String, List<MaskedEmail>> = emptyMap()
    private var cacheLoadJob: Job? = null
    private var masksApplyJob: Job? = null
    private var backgroundRefreshJob: Job? = null

    init {
        observeCacheUpdates()
        loadCachedMasks()
    }

    private fun observeCacheUpdates() {
        viewModelScope.launch {
            maskedEmailRepository.cachedSnapshotUpdates.collectLatest {
                val cached = maskedEmailRepository.cachedMaskedEmails()
                updateMasksIndex(cached?.masks.orEmpty())
            }
        }
    }

    private fun loadCachedMasks() {
        cacheLoadJob?.cancel()
        cacheLoadJob = viewModelScope.launch {
            val cached = maskedEmailRepository.cachedMaskedEmails()
            if (cached != null) {
                updateMasksIndex(cached.masks)
            } else if (cachedMasksByHost.isNotEmpty()) {
                updateMasksIndex(emptyList())
            }
            if (isCacheMissingOrStale(cached)) {
                refreshMasksInBackground()
            }
        }
    }

    private fun isCacheMissingOrStale(cached: CachedMasks?): Boolean {
        if (cached == null) return true
        return cached.cachedAt.isBefore(nowProvider().minusMillis(CACHE_STALE_AFTER_MS))
    }

    private fun refreshMasksInBackground() {
        if (backgroundRefreshJob?.isActive == true) return
        backgroundRefreshJob = viewModelScope.launch {
            runSuspendCatching { maskedEmailRepository.getMaskedEmails() }
                .getOrNull()
                ?.onSuccess { masks -> updateMasksIndex(masks) }
        }
    }

    private fun updateMasksIndex(masks: List<MaskedEmail>) {
        masksApplyJob?.cancel()
        masksApplyJob = viewModelScope.launch {
            val indexed = if (masks.isEmpty()) {
                emptyMap()
            } else {
                withContext(defaultDispatcher) {
                    ShareMaskResolver.indexMasksByHost(masks)
                }
            }
            cachedMasksByHost = indexed
            _uiState.update { state ->
                state.copy(
                    duplicateMasks = ShareMaskResolver.findMasksForDomain(state.forDomain, indexed),
                )
            }
        }
    }

    private fun prefixErrorFor(sanitized: String): Int? = when (MaskPrefix.validate(sanitized)) {
        MaskPrefix.Error.TOO_LONG -> R.string.create_email_error_prefix_length
        MaskPrefix.Error.INVALID_CHARS -> R.string.create_email_error_prefix_chars
        null -> null
    }

    fun onPrefixChange(prefix: String) {
        // Validate what is stored, not what was typed: the field keeps the first MAX_LENGTH
        // characters, and an error about the discarded tail would sit on a valid prefix and
        // block Create until the next keystroke.
        val bounded = MaskPrefix.sanitize(prefix).take(MaskPrefix.MAX_LENGTH)
        val errorRes = prefixErrorFor(bounded)
        savedStateHandle[KEY_DRAFT_PREFIX] = bounded
        _uiState.update { it.copy(emailPrefix = bounded, prefixErrorRes = errorRes) }
    }

    fun onDomainChange(domain: String) {
        savedStateHandle[KEY_DRAFT_DOMAIN] = domain
        _uiState.update {
            it.copy(
                forDomain = domain,
                duplicateMasks = ShareMaskResolver.findMasksForDomain(domain, cachedMasksByHost),
            )
        }
    }

    fun onDescriptionChange(description: String) {
        savedStateHandle[KEY_DRAFT_DESCRIPTION] = description
        _uiState.update { it.copy(description = description) }
    }

    fun onUrlChange(url: String) {
        savedStateHandle[KEY_DRAFT_URL] = url
        _uiState.update { it.copy(url = url) }
    }

    fun onStateChange(state: EmailState) {
        savedStateHandle[KEY_DRAFT_STATE] = state.name
        _uiState.update { it.copy(initialState = state) }
    }

    private var createJob: Job? = null
    private var formSession: Session = sessionRepository.session.value
    private var formGeneration: Long = sessionRepository.accountGeneration
    private var formOwner: String? = sessionRepository.accountOwner

    fun resetForm(forDomain: String = "") {
        // A create still in flight belongs to the form that is being thrown away: its answer must
        // neither navigate away from, nor put an error on, the fresh one.
        createJob?.cancel()
        createJob = null
        formSession = sessionRepository.session.value
        formGeneration = sessionRepository.accountGeneration
        formOwner = sessionRepository.accountOwner
        savedStateHandle.remove<String>(KEY_DRAFT_PREFIX)
        if (forDomain.isNotEmpty()) {
            savedStateHandle[KEY_DRAFT_DOMAIN] = forDomain
        } else {
            savedStateHandle.remove<String>(KEY_DRAFT_DOMAIN)
        }
        savedStateHandle.remove<String>(KEY_DRAFT_DESCRIPTION)
        savedStateHandle.remove<String>(KEY_DRAFT_URL)
        savedStateHandle.remove<String>(KEY_DRAFT_STATE)
        _uiState.value = CreateMaskedEmailUiState(
            forDomain = forDomain,
            prefilledDomain = forDomain,
            duplicateMasks = ShareMaskResolver.findMasksForDomain(forDomain, cachedMasksByHost),
        )
        loadCachedMasks()
    }

    fun create() {
        val state = _uiState.value
        if (state.prefixErrorRes != null) return
        // The button's `enabled` flips only on the next recomposition, so two taps in
        // one frame would otherwise create two real masks.
        if (state.isLoading) return

        val entrySession = sessionRepository.session.value
        val entryGeneration = sessionRepository.accountGeneration
        val entryOwner = sessionRepository.accountOwner
        val entryProcessNonce = processNonceProvider()
        if (entrySession == Session.SIGNED_OUT) return
        if (formSession != Session.SIGNED_OUT &&
            (entrySession != formSession ||
                entryGeneration != formGeneration ||
                entryOwner != formOwner)
        ) {
            return
        }

        _uiState.update { it.copy(isLoading = true, error = null) }
        createJob = viewModelScope.launch {
            val snapshot = sessionRepository.currentSnapshot()
            val originSession = snapshot.session
            val originGeneration = snapshot.accountGeneration
            val originOwner = sessionRepository.accountOwner
            val originProcessNonce = processNonceProvider()
            if (originSession == Session.SIGNED_OUT ||
                originSession != entrySession ||
                originGeneration != entryGeneration ||
                originOwner != entryOwner ||
                originProcessNonce != entryProcessNonce ||
                sessionRepository.accountGeneration != originGeneration ||
                sessionRepository.session.value != originSession ||
                sessionRepository.accountOwner != originOwner
            ) {
                _uiState.update { it.copy(isLoading = false) }
                return@launch
            }
            // An empty field means "not set", not "clear".
            val params = CreateMaskedEmailParams(
                state = state.initialState,
                forDomain = state.forDomain.trimToNull(),
                description = state.description.trimToNull(),
                emailPrefix = state.emailPrefix.trimToNull(),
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
                        _uiState.update { it.copy(isLoading = false) }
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
                        _uiState.update { it.copy(isLoading = false) }
                        return@fold
                    }
                    if (sessionRepository.accountGeneration != originGeneration ||
                        sessionRepository.session.value != originSession ||
                        sessionRepository.accountOwner != originOwner ||
                        processNonceProvider() != originProcessNonce
                    ) {
                        _uiState.update { it.copy(isLoading = false) }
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
    /** The domain the form opened with (a share). Opening with it is not an edit worth a discard dialog. */
    val prefilledDomain: String = "",
    /** Cached masks matching the current [forDomain], ordered with enabled masks first. */
    val duplicateMasks: List<MaskedEmail> = emptyList(),
) {
    val isDirty: Boolean
        get() = emailPrefix.isNotEmpty() || forDomain != prefilledDomain ||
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
