package com.fastmask.ui.detail

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fastmask.R
import com.fastmask.domain.error.RequestRejectedException
import com.fastmask.domain.error.StaleAccountException
import com.fastmask.domain.error.isDefinitiveRejection
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.MaskedEmailMetadata
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.model.WatchInterval
import com.fastmask.domain.repository.ConfirmDisableSetting
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.NotificationPromptSetting
import com.fastmask.domain.repository.NotificationStatus
import com.fastmask.domain.repository.NotificationStatusProvider
import com.fastmask.domain.repository.PinnedMasksRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.WatchSettings
import com.fastmask.domain.repository.WatchUndoSnapshot
import com.fastmask.domain.repository.WatchedMasksRepository
import com.fastmask.ui.common.UiError
import com.fastmask.ui.common.UiErrorAction
import com.fastmask.ui.common.UiErrors
import com.fastmask.ui.common.WatchNotificationAction
import com.fastmask.ui.common.resolveWatchNotificationAction
import com.fastmask.ui.common.trimmedIfChangedFrom
import com.fastmask.core.QuietWriteFailure
import com.fastmask.core.SingleFlight
import com.fastmask.core.runSuspendCatching
import com.fastmask.ui.routes.NavRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

@HiltViewModel
class MaskedEmailDetailViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val maskedEmailRepository: MaskedEmailRepository,
    private val pinnedMasksRepository: PinnedMasksRepository,
    private val watchedMasksRepository: WatchedMasksRepository,
    private val watchSettings: WatchSettings,
    private val confirmDisableSetting: ConfirmDisableSetting,
    private val sessionRepository: SessionRepository,
    private val notificationPromptSetting: NotificationPromptSetting,
    private val notificationStatusProvider: NotificationStatusProvider,
) : ViewModel() {

    private var currentEmailId: String = savedStateHandle.get<String>(NavRoutes.ARG_EMAIL_ID).orEmpty()
    private val currentEmailIdFlow = MutableStateFlow(currentEmailId)

    // Bumped on every switch of the shown mask. A response is applied only if it was requested
    // under the current generation, so A -> B -> A cannot apply the first, older A response.
    private var generation = 0
    private var nextDisableConfirmationId = 0L

    private var lastFailedOperation: FailedOperation? = null
    private val inFlightOldMaskUpdates = mutableSetOf<String>()

    val emailId: String
        get() = currentEmailId

    private val initialEmail = currentEmailId.takeIf { it.isNotEmpty() }
        ?.let(maskedEmailRepository::peekMaskedEmail)

    private val initialNotificationStatus = notificationStatusProvider.currentStatus()

    private val _uiState = MutableStateFlow(
        MaskedEmailDetailUiState(
            isDemo = sessionRepository.session.value.isDemo,
            canPostWatchAlerts = initialNotificationStatus.canPostWatchAlerts,
            watchChannelMuted = initialNotificationStatus.watchChannelMuted,
            email = initialEmail,
            editedDescription = savedStateHandle.get<String>(KEY_EDITED_DESCRIPTION)
                ?: initialEmail?.description.orEmpty(),
            editedForDomain = savedStateHandle.get<String>(KEY_EDITED_FOR_DOMAIN)
                ?: initialEmail?.forDomain.orEmpty(),
            editedUrl = savedStateHandle.get<String>(KEY_EDITED_URL)
                ?: initialEmail?.url.orEmpty(),
            // No id to load: say so instead of spinning forever. The workspace replaces this
            // state as soon as it hands over a real id (openEmail).
            error = if (currentEmailId.isEmpty()) {
                UiError(R.string.email_detail_error_load, UiErrorAction.NONE)
            } else {
                null
            },
        ),
    )
    val uiState: StateFlow<MaskedEmailDetailUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            sessionRepository.session.collect { session ->
                val isDemo = session.isDemo
                val accountGen = sessionRepository.accountGeneration
                _uiState.update { state ->
                    val staleDisable = state.pendingDisableConfirmation?.let {
                        it.accountGeneration != accountGen
                    } == true
                    if (state.isDemo == isDemo && !staleDisable) {
                        state
                    } else {
                        state.copy(
                            isDemo = isDemo,
                            pendingDisableConfirmation = if (staleDisable) null else state.pendingDisableConfirmation,
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            combine(
                currentEmailIdFlow,
                pinnedMasksRepository.pinnedIds,
            ) { id, pinnedIds ->
                id to (id.isNotEmpty() && id in pinnedIds)
            }.distinctUntilChanged().collect { (id, isPinned) ->
                if (id == currentEmailId) {
                    _uiState.update { if (it.isPinned == isPinned) it else it.copy(isPinned = isPinned) }
                }
            }
        }
        viewModelScope.launch {
            combine(
                currentEmailIdFlow,
                watchedMasksRepository.watchedIds,
            ) { id, watchedIds ->
                id to (id.isNotEmpty() && id in watchedIds)
            }.distinctUntilChanged().collect { (id, isWatched) ->
                if (id == currentEmailId) {
                    _uiState.update { if (it.isWatched == isWatched) it else it.copy(isWatched = isWatched) }
                }
            }
        }
        viewModelScope.launch {
            watchSettings.checkInterval.collect { interval ->
                _uiState.update { if (it.watchInterval == interval) it else it.copy(watchInterval = interval) }
            }
        }
        viewModelScope.launch {
            confirmDisableSetting.confirmBeforeDisable.collect { confirm ->
                _uiState.update {
                    if (it.confirmBeforeDisable == confirm) it else it.copy(confirmBeforeDisable = confirm)
                }
            }
        }
    }

    private val _events = Channel<MaskedEmailDetailEvent>(Channel.BUFFERED)
    val events: Flow<MaskedEmailDetailEvent> = _events.receiveAsFlow()

    private sealed interface FailedOperation {
        data object Load : FailedOperation
        data class ToggleState(val targetState: EmailState) : FailedOperation
        data object SaveChanges : FailedOperation
        data object Delete : FailedOperation
        data object Destroy : FailedOperation
    }

    private data class SavedDraft(
        val description: String,
        val forDomain: String,
        val url: String,
    )

    private data class LoadRequest(
        val emailId: String,
        val resetEdits: Boolean,
        val generation: Int,
        val savedDraft: SavedDraft? = null,
        // The reload that follows a successful save or toggle: it ends that operation (clears
        // the spinner) and only then announces Updated. A background load must not end it.
        val completesUpdate: Boolean = false,
    )

    private val loadFlight = SingleFlight<LoadRequest>(
        scope = viewModelScope,
        merge = { queued, new ->
            if (queued.emailId != new.emailId) {
                new
            } else {
                LoadRequest(
                    emailId = new.emailId,
                    resetEdits = queued.resetEdits && new.resetEdits,
                    generation = new.generation,
                    savedDraft = new.savedDraft ?: queued.savedDraft,
                    completesUpdate = queued.completesUpdate || new.completesUpdate,
                )
            }
        },
        start = { request ->
            // A failed refresh with a mask already on screen (cache seed or an earlier
            // success) degrades to the inline error above Save: the full-screen error
            // state would throw away what the user is looking at.
            val hadEmail = _uiState.value.email?.id == request.emailId
            if (!hadEmail) {
                _uiState.update { it.copy(isLoading = true, error = null) }
            }
            suspend { loadOnce(request, hadEmail) }
        },
    )

    init {
        if (currentEmailId.isNotEmpty()) {
            loadEmail()
        }
    }

    /**
     * Switches the workspace detail pane to [newEmailId], seeding synchronously from the RAM cache
     * on frame 0 so switching masks never flashes a loading indicator.
     */
    fun openEmail(newEmailId: String) {
        if (newEmailId.isBlank()) return
        if (newEmailId == currentEmailId && (_uiState.value.email?.id == newEmailId || _uiState.value.isLoading)) {
            return
        }
        val sameSavedId = savedStateHandle.get<String>(NavRoutes.ARG_EMAIL_ID) == newEmailId
        val sameMask = newEmailId == currentEmailId
        currentEmailId = newEmailId
        generation++
        lastFailedOperation = null
        savedStateHandle[NavRoutes.ARG_EMAIL_ID] = newEmailId
        if (!sameSavedId) {
            clearSavedDrafts()
        }
        val peeked = maskedEmailRepository.peekMaskedEmail(newEmailId)
        val notificationStatus = notificationStatusProvider.currentStatus()
        val previous = _uiState.value
        _uiState.value = MaskedEmailDetailUiState(
            isDemo = sessionRepository.session.value.isDemo,
            canPostWatchAlerts = notificationStatus.canPostWatchAlerts,
            watchChannelMuted = notificationStatus.watchChannelMuted,
            watchInterval = previous.watchInterval,
            confirmBeforeDisable = previous.confirmBeforeDisable,
            // Reopening the same mask after a failed load emits no new id, so nothing would restore these.
            isPinned = sameMask && previous.isPinned,
            isWatched = sameMask && previous.isWatched,
            email = peeked,
            isLoading = peeked == null,
            editedDescription = if (sameSavedId) {
                savedStateHandle.get<String>(KEY_EDITED_DESCRIPTION) ?: peeked?.description.orEmpty()
            } else {
                peeked?.description.orEmpty()
            },
            editedForDomain = if (sameSavedId) {
                savedStateHandle.get<String>(KEY_EDITED_FOR_DOMAIN) ?: peeked?.forDomain.orEmpty()
            } else {
                peeked?.forDomain.orEmpty()
            },
            editedUrl = if (sameSavedId) {
                savedStateHandle.get<String>(KEY_EDITED_URL) ?: peeked?.url.orEmpty()
            } else {
                peeked?.url.orEmpty()
            },
        )
        // Published after the state above: an immediate collector would otherwise have its
        // pinned and watched values for the new mask overwritten by the fresh state.
        currentEmailIdFlow.value = newEmailId
        loadEmail(resetEdits = true)
    }

    // resetEdits is false for the reload after a save or toggle: overwriting edited*
    // there would drop keystrokes typed while the call was in flight.
    fun loadEmail(resetEdits: Boolean = true) {
        val targetId = currentEmailId
        if (targetId.isEmpty()) return
        lastFailedOperation = null
        loadFlight.request(LoadRequest(emailId = targetId, resetEdits = resetEdits, generation = generation))
    }

    fun dismissError() {
        lastFailedOperation = null
        _uiState.update { if (it.error == null) it else it.copy(error = null) }
    }

    fun retryError() {
        val state = _uiState.value
        if (currentEmailId.isEmpty() || state.isUpdating || state.isDeleting || state.isDestroying || state.isRotating) return
        val failed = lastFailedOperation
        if (failed == null) {
            dismissError()
            return
        }
        when (failed) {
            FailedOperation.Load -> loadEmail()
            is FailedOperation.ToggleState -> updateState(failed.targetState)
            FailedOperation.SaveChanges -> {
                if (state.pendingChanges == null) {
                    dismissError()
                } else {
                    saveChanges()
                }
            }
            FailedOperation.Delete -> delete()
            FailedOperation.Destroy -> performDestroy(allowWhenOffline = true)
        }
    }

    private fun isCurrent(request: LoadRequest): Boolean =
        request.emailId == currentEmailId && request.generation == generation

    private suspend fun loadOnce(request: LoadRequest, hadEmail: Boolean) {
        val targetId = request.emailId
        if (!isCurrent(request)) return
        if (!hadEmail && _uiState.value.email?.id != targetId) {
            seedFromCache(request)
        }

        maskedEmailRepository.getMaskedEmail(targetId).fold(
            onSuccess = { email ->
                if (!isCurrent(request)) return@fold
                if (email != null) {
                    lastFailedOperation = null
                    applyLoadedEmail(email, request)
                    _uiState.update { it.copy(error = null, isOffline = false) }
                    announceUpdated(request)
                } else {
                    // Server does not know this id: deleted elsewhere,
                    // or a stale deep link. Full-screen only when nothing
                    // is on screen yet.
                    lastFailedOperation = FailedOperation.Load
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            updateOperation = if (request.completesUpdate) null else it.updateOperation,
                            error = UiError(R.string.email_detail_error_load, UiErrorAction.RETRY)
                        )
                    }
                }
            },
            onFailure = { error ->
                if (!isCurrent(request)) return@fold
                val uiError = UiErrors.of(error, R.string.email_detail_error_load, retryable = true)
                lastFailedOperation = if (uiError.action == UiErrorAction.RETRY) FailedOperation.Load else null
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isOffline = error is IOException,
                        updateOperation = if (request.completesUpdate) null else it.updateOperation,
                        error = uiError
                    )
                }
            }
        )
    }

    private suspend fun announceUpdated(request: LoadRequest) {
        if (request.completesUpdate) _events.send(MaskedEmailDetailEvent.Updated)
    }

    private suspend fun seedFromCache(request: LoadRequest) {
        val targetId = request.emailId
        val cached = maskedEmailRepository.cachedMaskedEmails()?.masks?.find { it.id == targetId } ?: return
        if (!isCurrent(request) || _uiState.value.email?.id == targetId) return
        applyLoadedEmail(cached, request.copy(completesUpdate = false))
    }

    private fun applyLoadedEmail(email: MaskedEmail, request: LoadRequest) {
        _uiState.update {
            // Sync back fields whose draft still matches what we just saved (so server-side
            // normalization like figma.com -> https://figma.com settles the draft), while
            // keeping any keystrokes typed while the save/reload was in flight.
            fun refreshedField(
                draft: String,
                previous: String?,
                fresh: String?,
                savedValue: String?,
                draftKey: String,
            ): String = when {
                savedValue != null && draft == savedValue -> fresh.orEmpty()
                savedStateHandle.contains(draftKey) -> draft
                request.resetEdits && draft == previous.orEmpty() -> fresh.orEmpty()
                else -> draft
            }

            val saved = request.savedDraft
            val loaded = it.copy(
                isLoading = false,
                updateOperation = if (request.completesUpdate) null else it.updateOperation,
                email = email,
                pendingDisableConfirmation = it.pendingDisableConfirmation?.takeIf { pending ->
                    pending.emailId == email.id && email.state.isActive
                },
                editedDescription = refreshedField(
                    it.editedDescription,
                    it.email?.description,
                    email.description,
                    saved?.description,
                    KEY_EDITED_DESCRIPTION,
                ),
                editedForDomain = refreshedField(
                    it.editedForDomain,
                    it.email?.forDomain,
                    email.forDomain,
                    saved?.forDomain,
                    KEY_EDITED_FOR_DOMAIN,
                ),
                editedUrl = refreshedField(
                    it.editedUrl,
                    it.email?.url,
                    email.url,
                    saved?.url,
                    KEY_EDITED_URL,
                ),
            )
            // A save lands when the reload after it does: only then does the
            // draft match the server again and saved drafts can be cleared. A failed
            // save, or keystrokes typed while it was in flight, keep the draft.
            if (saved != null && !loaded.hasChanges) {
                clearSavedDrafts()
            }
            loaded
        }
    }

    fun onDescriptionChange(description: String) {
        savedStateHandle[KEY_EDITED_DESCRIPTION] = description
        _uiState.update { it.copy(editedDescription = description) }
    }

    fun onForDomainChange(domain: String) {
        savedStateHandle[KEY_EDITED_FOR_DOMAIN] = domain
        _uiState.update { it.copy(editedForDomain = domain) }
    }

    fun onUrlChange(url: String) {
        savedStateHandle[KEY_EDITED_URL] = url
        _uiState.update { it.copy(editedUrl = url) }
    }

    fun discardEdits() {
        // A save, delete, or rotation in flight owns the state; the UI disables Cancel then, and so must we.
        val state = _uiState.value
        if (state.isUpdating || state.isDeleting || state.isRotating) return
        lastFailedOperation = null
        clearSavedDrafts()
        _uiState.update {
            val email = it.email
            it.copy(
                editedDescription = email?.description.orEmpty(),
                editedForDomain = email?.forDomain.orEmpty(),
                editedUrl = email?.url.orEmpty(),
            )
        }
    }

    private fun clearSavedDrafts() {
        savedStateHandle.remove<String>(KEY_EDITED_DESCRIPTION)
        savedStateHandle.remove<String>(KEY_EDITED_FOR_DOMAIN)
        savedStateHandle.remove<String>(KEY_EDITED_URL)
    }

    fun togglePin() {
        val targetId = currentEmailId
        val state = _uiState.value
        if (targetId.isEmpty() || state.email?.state == EmailState.DELETED || state.isDeleting || state.isRotating) return
        viewModelScope.launch(QuietWriteFailure) {
            pinnedMasksRepository.togglePinned(targetId)
        }
    }

    fun refreshNotificationStatus() {
        refreshAndReadNotificationStatus()
    }

    private fun refreshAndReadNotificationStatus(): NotificationStatus {
        val status = notificationStatusProvider.currentStatus()
        val canPostWatchAlerts = status.canPostWatchAlerts
        val watchChannelMuted = status.watchChannelMuted
        _uiState.update {
            if (it.canPostWatchAlerts == canPostWatchAlerts && it.watchChannelMuted == watchChannelMuted) {
                it
            } else {
                it.copy(
                    canPostWatchAlerts = canPostWatchAlerts,
                    watchChannelMuted = watchChannelMuted,
                )
            }
        }
        return status
    }

    fun toggleWatch(shouldShowRationale: Boolean = false) {
        if (sessionRepository.session.value != Session.ACCOUNT) return
        val targetId = currentEmailId
        val email = _uiState.value.email ?: return
        if (targetId.isEmpty() || email.state == EmailState.DELETED) return
        val accountGeneration = sessionRepository.accountGeneration
        viewModelScope.launch(QuietWriteFailure) {
            if (sessionRepository.current() != Session.ACCOUNT) return@launch
            val nowWatched = watchedMasksRepository.toggleWatched(
                id = targetId,
                lastMessageAt = email.lastMessageAt,
                expectedGeneration = accountGeneration,
            )
            if (nowWatched) {
                maybeOfferNotificationRationale(shouldShowRationale)
            }
        }
    }

    fun onFixWatchNotificationsClick(shouldShowRationale: Boolean = false) {
        if (sessionRepository.session.value != Session.ACCOUNT) return
        viewModelScope.launch {
            if (sessionRepository.current() != Session.ACCOUNT) return@launch
            val status = refreshAndReadNotificationStatus()
            when (
                resolveWatchNotificationAction(
                    status = status,
                    notificationPromptSetting = notificationPromptSetting,
                    shouldShowRationale = shouldShowRationale,
                )
            ) {
                null -> return@launch
                WatchNotificationAction.OPEN_CHANNEL_SETTINGS ->
                    _events.send(MaskedEmailDetailEvent.OpenWatchChannelSettings)
                WatchNotificationAction.REQUEST_PERMISSION ->
                    _events.send(MaskedEmailDetailEvent.RequestNotificationPermission)
                WatchNotificationAction.OPEN_SETTINGS ->
                    _events.send(MaskedEmailDetailEvent.OpenNotificationSettings)
            }
        }
    }

    private suspend fun maybeOfferNotificationRationale(shouldShowRationale: Boolean) {
        if (sessionRepository.current() != Session.ACCOUNT) return
        val status = refreshAndReadNotificationStatus()
        val action = when (
            resolveWatchNotificationAction(
                status = status,
                notificationPromptSetting = notificationPromptSetting,
                shouldShowRationale = shouldShowRationale,
            )
        ) {
            null -> return
            WatchNotificationAction.OPEN_CHANNEL_SETTINGS ->
                WatchNotificationRationaleAction.OPEN_CHANNEL_SETTINGS
            WatchNotificationAction.REQUEST_PERMISSION ->
                WatchNotificationRationaleAction.REQUEST_PERMISSION
            WatchNotificationAction.OPEN_SETTINGS ->
                WatchNotificationRationaleAction.OPEN_SETTINGS
        }
        _uiState.update { it.copy(pendingNotificationRationale = action) }
    }

    fun onWatchNotificationRationaleConfirmed() {
        val action = _uiState.value.pendingNotificationRationale ?: return
        _uiState.update { it.copy(pendingNotificationRationale = null) }
        viewModelScope.launch {
            when (action) {
                WatchNotificationRationaleAction.REQUEST_PERMISSION ->
                    _events.send(MaskedEmailDetailEvent.RequestNotificationPermission)
                WatchNotificationRationaleAction.OPEN_SETTINGS ->
                    _events.send(MaskedEmailDetailEvent.OpenNotificationSettings)
                WatchNotificationRationaleAction.OPEN_CHANNEL_SETTINGS ->
                    _events.send(MaskedEmailDetailEvent.OpenWatchChannelSettings)
            }
        }
    }

    fun onWatchNotificationRationaleDismissed() {
        _uiState.update { it.copy(pendingNotificationRationale = null) }
    }

    fun onNotificationPermissionLaunched() {
        viewModelScope.launch(QuietWriteFailure) {
            notificationPromptSetting.setNotificationPromptShown(true)
        }
    }

    fun enable() = updateState(EmailState.ENABLED)

    fun disable() = updateState(EmailState.DISABLED)

    /**
     * Initiates disabling the currently shown mask. Only skips the confirmation dialog once the
     * user's preference has loaded and is explicitly `false`; while unknown (`null`) or `true`,
     * opens a confirmation request bound to the exact mask and account generation.
     */
    fun requestDisable() {
        val targetId = currentEmailId
        val state = _uiState.value
        val email = state.email ?: return
        if (
            targetId.isEmpty() ||
            email.id != targetId ||
            state.isUpdating ||
            state.isDeleting ||
            state.isDestroying ||
            state.isRotating
        ) {
            return
        }
        if (state.confirmBeforeDisable != false && email.state.isActive) {
            val request = PendingDisableConfirmation(
                requestId = ++nextDisableConfirmationId,
                emailId = targetId,
                generation = generation,
                accountGeneration = sessionRepository.accountGeneration,
            )
            _uiState.update { it.copy(pendingDisableConfirmation = request) }
        } else {
            disable()
        }
    }

    fun confirmDisable(request: PendingDisableConfirmation) {
        val state = _uiState.value
        if (state.pendingDisableConfirmation != request) return
        _uiState.update {
            if (it.pendingDisableConfirmation == request) {
                it.copy(pendingDisableConfirmation = null)
            } else {
                it
            }
        }
        if (
            request.emailId.isEmpty() ||
            request.emailId != currentEmailId ||
            request.generation != generation ||
            request.accountGeneration != sessionRepository.accountGeneration ||
            state.email?.id != request.emailId ||
            !state.email.state.isActive
        ) {
            return
        }
        updateState(EmailState.DISABLED)
    }

    fun dismissDisableConfirmation(request: PendingDisableConfirmation) {
        _uiState.update {
            if (it.pendingDisableConfirmation == request) {
                it.copy(pendingDisableConfirmation = null)
            } else {
                it
            }
        }
    }

    private fun updateState(newState: EmailState) = runUpdate(
        operation = MaskedEmailDetailUpdate.TOGGLE_STATE,
        params = UpdateMaskedEmailParams(state = newState),
        fallbackError = R.string.error_update_mask,
        failedOperation = FailedOperation.ToggleState(newState),
    )

    fun saveChanges() {
        val state = _uiState.value
        val params = state.pendingChanges ?: return
        runUpdate(
            operation = MaskedEmailDetailUpdate.SAVE_CHANGES,
            params = params,
            fallbackError = R.string.email_detail_error_save,
            failedOperation = FailedOperation.SaveChanges,
            savedDraft = SavedDraft(
                description = state.editedDescription,
                forDomain = state.editedForDomain,
                url = state.editedUrl,
            ),
        )
    }

    private fun runUpdate(
        operation: MaskedEmailDetailUpdate,
        params: UpdateMaskedEmailParams,
        @StringRes fallbackError: Int,
        failedOperation: FailedOperation,
        savedDraft: SavedDraft? = null,
    ) {
        val targetId = currentEmailId
        val state = _uiState.value
        if (targetId.isEmpty() || state.isUpdating || state.isDeleting || state.isDestroying || state.isRotating) return
        val requestGeneration = generation
        val accountGeneration = sessionRepository.accountGeneration
        lastFailedOperation = null
        _uiState.update { it.copy(updateOperation = operation, error = null, pendingDisableConfirmation = null) }
        viewModelScope.launch {
            maskedEmailRepository.updateMaskedEmail(targetId, params, expectedGeneration = accountGeneration).fold(
                onSuccess = { updated ->
                    if (
                        targetId != currentEmailId ||
                        requestGeneration != generation ||
                        sessionRepository.accountGeneration != accountGeneration
                    ) {
                        return@fold
                    }
                    lastFailedOperation = null
                    applyMutationResult(
                        targetId = targetId,
                        requestGeneration = requestGeneration,
                        updated = updated,
                        savedDraft = savedDraft,
                    )
                },
                onFailure = { error ->
                    if (
                        targetId != currentEmailId ||
                        requestGeneration != generation ||
                        sessionRepository.accountGeneration != accountGeneration ||
                        error is StaleAccountException
                    ) {
                        _uiState.update { it.copy(updateOperation = null) }
                        return@fold
                    }
                    val uiError = UiErrors.of(error, fallbackError, retryable = true)
                    lastFailedOperation = if (uiError.action == UiErrorAction.RETRY) {
                        failedOperation
                    } else {
                        null
                    }
                    _uiState.update {
                        it.copy(
                            updateOperation = null,
                            error = uiError,
                        )
                    }
                }
            )
        }
    }

    private suspend fun applyMutationResult(
        targetId: String,
        requestGeneration: Int,
        updated: MaskedEmail?,
        savedDraft: SavedDraft?,
    ) {
        if (updated != null) {
            // Advance generation so any older in-flight loadOnce cannot overwrite this
            // newer server-confirmed mutation result.
            generation++
            applyLoadedEmail(
                email = updated,
                request = LoadRequest(
                    emailId = targetId,
                    resetEdits = false,
                    generation = generation,
                    savedDraft = savedDraft,
                    completesUpdate = true,
                ),
            )
            _uiState.update { it.copy(error = null) }
            _events.send(MaskedEmailDetailEvent.Updated)
        } else {
            // Safe fallback when MaskedEmail/set succeeded but batched MaskedEmail/get
            // failed or omitted the id: fall back to a single-mask reload.
            loadFlight.request(
                LoadRequest(
                    emailId = targetId,
                    resetEdits = false,
                    generation = requestGeneration,
                    savedDraft = savedDraft,
                    completesUpdate = true,
                )
            )
        }
    }

    fun delete() {
        val targetId = currentEmailId
        val state = _uiState.value
        if (targetId.isEmpty() || state.isDeleting || state.isDestroying || state.isUpdating || state.isRotating) return
        val requestGeneration = generation
        val accountGeneration = sessionRepository.accountGeneration
        // Sampled before the call: a reload landing while the request is in flight must not
        // turn "was DISABLED" into whatever the screen shows afterwards.
        val previousState = _uiState.value.email?.state ?: EmailState.ENABLED
        lastFailedOperation = null
        _uiState.update { it.copy(isDeleting = true, error = null, pendingDisableConfirmation = null) }
        viewModelScope.launch {
            maskedEmailRepository.archiveMaskedEmail(targetId).fold(
                onSuccess = {
                    if (
                        targetId != currentEmailId ||
                        requestGeneration != generation ||
                        sessionRepository.accountGeneration != accountGeneration
                    ) {
                        return@fold
                    }
                    lastFailedOperation = null
                    val removedWatch = runSuspendCatching {
                        watchedMasksRepository.unwatchAll(
                            ids = setOf(targetId),
                            expectedGeneration = accountGeneration,
                        )
                    }.getOrNull()
                    // Carry the pre-archive state (and removed watch snapshot) so Undo restores
                    // them exactly: a DISABLED mask must not come back accepting mail, and a
                    // watched mask keeps its prior watermark.
                    _events.send(
                        MaskedEmailDetailEvent.Deleted(
                            id = targetId,
                            previousState = previousState,
                            removedWatch = removedWatch,
                        ),
                    )
                    // After the event, so the delete button cannot flash back for a frame.
                    _uiState.update { it.copy(isDeleting = false, isOffline = false) }
                },
                onFailure = { error ->
                    if (
                        targetId != currentEmailId ||
                        requestGeneration != generation ||
                        sessionRepository.accountGeneration != accountGeneration ||
                        error is StaleAccountException
                    ) {
                        _uiState.update { it.copy(isDeleting = false) }
                        return@fold
                    }
                    val uiError = UiErrors.of(error, R.string.email_detail_error_delete, retryable = true)
                    lastFailedOperation = if (uiError.action == UiErrorAction.RETRY) {
                        FailedOperation.Delete
                    } else {
                        null
                    }
                    _uiState.update {
                        it.copy(
                            isDeleting = false,
                            isOffline = error is IOException,
                            error = uiError
                        )
                    }
                }
            )
        }
    }

    fun destroyPermanently() = performDestroy(allowWhenOffline = false)

    private fun performDestroy(allowWhenOffline: Boolean) {
        val targetId = currentEmailId
        val state = _uiState.value
        val email = state.email ?: return
        if (
            targetId.isEmpty() ||
            state.isDeleting ||
            state.isDestroying ||
            state.isUpdating ||
            state.isRotating ||
            (!allowWhenOffline && state.isOffline) ||
            email.lastMessageAt != null
        ) {
            return
        }
        val requestGeneration = generation
        val accountGeneration = sessionRepository.accountGeneration
        lastFailedOperation = null
        _uiState.update { it.copy(isDestroying = true, error = null, pendingDisableConfirmation = null) }
        viewModelScope.launch {
            maskedEmailRepository.destroyMaskedEmail(
                id = targetId,
                expectedGeneration = accountGeneration,
            ).fold(
                onSuccess = {
                    if (
                        targetId != currentEmailId ||
                        requestGeneration != generation ||
                        sessionRepository.accountGeneration != accountGeneration
                    ) {
                        return@fold
                    }
                    lastFailedOperation = null
                    viewModelScope.launch(QuietWriteFailure) {
                        watchedMasksRepository.setWatched(
                            id = targetId,
                            watched = false,
                            expectedGeneration = accountGeneration,
                        )
                    }
                    _events.send(MaskedEmailDetailEvent.PermanentlyDeleted(id = targetId))
                    _uiState.update { it.copy(isDestroying = false, isOffline = false) }
                },
                onFailure = { error ->
                    if (
                        targetId != currentEmailId ||
                        requestGeneration != generation ||
                        sessionRepository.accountGeneration != accountGeneration ||
                        error is StaleAccountException
                    ) {
                        _uiState.update { it.copy(isDestroying = false) }
                        return@fold
                    }
                    val currentState = _uiState.value.email?.state
                    val uiError = if (error is RequestRejectedException) {
                        UiError(
                            message = R.string.email_detail_error_destroy_has_mail,
                            action = if (currentState != EmailState.DELETED) {
                                UiErrorAction.ARCHIVE
                            } else {
                                UiErrorAction.NONE
                            },
                        )
                    } else {
                        UiErrors.of(error, R.string.email_detail_error_destroy, retryable = true)
                    }
                    lastFailedOperation = if (uiError.action == UiErrorAction.RETRY) {
                        FailedOperation.Destroy
                    } else {
                        null
                    }
                    _uiState.update {
                        it.copy(
                            isDestroying = false,
                            isOffline = error is IOException,
                            error = uiError,
                        )
                    }
                },
            )
        }
    }

    fun openRotateSheet() {
        val state = _uiState.value
        val email = state.email ?: return
        if (
            currentEmailId.isEmpty() ||
            email.state == EmailState.DELETED ||
            state.isUpdating ||
            state.isDeleting ||
            state.isDestroying ||
            state.isRotating ||
            state.hasChanges
        ) {
            return
        }
        _uiState.update {
            it.copy(
                rotation = RotateMaskUiState(
                    isOpen = true,
                    mode = RotateOldMaskMode.PAUSE_NOW,
                    isRotating = false,
                    error = null,
                ),
            )
        }
    }

    fun dismissRotateSheet() {
        if (_uiState.value.isRotating) return
        _uiState.update { it.copy(rotation = RotateMaskUiState()) }
    }

    fun selectRotateMode(mode: RotateOldMaskMode) {
        val rotation = _uiState.value.rotation
        if (!rotation.isOpen || rotation.isRotating || rotation.creationOutcomeUnknown) return
        _uiState.update { it.copy(rotation = it.rotation.copy(mode = mode)) }
    }

    fun dismissRotateError() {
        _uiState.update {
            if (!it.rotation.isOpen || it.rotation.error == null || it.rotation.creationOutcomeUnknown) {
                it
            } else {
                it.copy(rotation = it.rotation.copy(error = null))
            }
        }
    }

    fun confirmRotate() {
        val targetId = currentEmailId
        val state = _uiState.value
        val sourceEmail = state.email ?: return
        if (
            targetId.isEmpty() ||
            !state.rotation.isOpen ||
            sourceEmail.state == EmailState.DELETED ||
            state.isUpdating ||
            state.isDeleting ||
            state.isDestroying ||
            state.isRotating ||
            state.rotation.creationOutcomeUnknown ||
            state.hasChanges
        ) {
            return
        }
        val requestGeneration = generation
        val accountGeneration = sessionRepository.accountGeneration
        val oldId = sourceEmail.id
        val oldPreviousState = sourceEmail.state
        val wasPinned = state.isPinned
        val wasWatched = state.isWatched && !state.isDemo
        val mode = state.rotation.mode
        val createParams = CreateMaskedEmailParams(
            state = EmailState.ENABLED,
            forDomain = sourceEmail.forDomain,
            description = sourceEmail.description,
            emailPrefix = sourceEmail.emailPrefix,
            url = sourceEmail.url,
        )

        _uiState.update { it.copy(rotation = it.rotation.copy(isRotating = true, error = null)) }

        viewModelScope.launch {
            maskedEmailRepository.createMaskedEmail(createParams).fold(
                onSuccess = { created ->
                    if (sessionRepository.accountGeneration != accountGeneration) {
                        _uiState.update { it.copy(rotation = it.rotation.copy(isRotating = false)) }
                        return@fold
                    }
                    if (wasPinned) {
                        runSuspendCatching {
                            pinnedMasksRepository.setPinned(
                                id = created.id,
                                pinned = true,
                                expectedGeneration = accountGeneration,
                            )
                            pinnedMasksRepository.setPinned(
                                id = oldId,
                                pinned = false,
                                expectedGeneration = accountGeneration,
                            )
                        }
                    }
                    if (wasWatched) {
                        runSuspendCatching {
                            watchedMasksRepository.setWatched(
                                id = created.id,
                                watched = true,
                                lastMessageAt = created.lastMessageAt,
                                expectedGeneration = accountGeneration,
                            )
                        }
                    }

                    var oldMaskPaused = false
                    var oldMaskPauseFailed = false
                    if (mode == RotateOldMaskMode.PAUSE_NOW) {
                        if (sessionRepository.accountGeneration != accountGeneration) {
                            _uiState.update { it.copy(rotation = it.rotation.copy(isRotating = false)) }
                            return@fold
                        }
                        val pauseResult = maskedEmailRepository.updateMaskedEmail(
                            id = oldId,
                            params = UpdateMaskedEmailParams(state = EmailState.DISABLED),
                            expectedGeneration = accountGeneration,
                        )
                        if (
                            sessionRepository.accountGeneration != accountGeneration ||
                            pauseResult.exceptionOrNull() is StaleAccountException
                        ) {
                            _uiState.update { it.copy(rotation = it.rotation.copy(isRotating = false)) }
                            return@fold
                        }
                        oldMaskPaused = pauseResult.isSuccess
                        oldMaskPauseFailed = pauseResult.isFailure
                    }
                    // A mask that still receives mail stays watched.
                    if (wasWatched && oldMaskPaused) unwatchOldMask(oldId, accountGeneration)

                    if (
                        targetId == currentEmailId &&
                        requestGeneration == generation &&
                        sessionRepository.accountGeneration == accountGeneration
                    ) {
                        _uiState.update { it.copy(rotation = RotateMaskUiState()) }
                        _events.send(
                            MaskedEmailDetailEvent.Rotated(
                                newEmailId = created.id,
                                newEmailAddress = created.email,
                                oldEmailId = oldId,
                                oldPreviousState = oldPreviousState,
                                oldMaskPaused = oldMaskPaused,
                                oldMaskPauseFailed = oldMaskPauseFailed,
                                oldWasWatched = wasWatched,
                            ),
                        )
                    }
                },
                onFailure = { error ->
                    if (
                        targetId != currentEmailId ||
                        requestGeneration != generation ||
                        sessionRepository.accountGeneration != accountGeneration ||
                        error is StaleAccountException
                    ) {
                        _uiState.update { it.copy(rotation = it.rotation.copy(isRotating = false)) }
                        return@fold
                    }
                    val definitiveRejection = error.isDefinitiveRejection()
                    val uiError = if (definitiveRejection) {
                        UiErrors.of(
                            error,
                            R.string.email_detail_rotate_error_create,
                            retryable = true,
                        )
                    } else {
                        UiError(
                            message = R.string.email_detail_rotate_error_unknown_outcome,
                            action = UiErrorAction.NONE,
                        )
                    }
                    _uiState.update {
                        it.copy(
                            rotation = it.rotation.copy(
                                isRotating = false,
                                creationOutcomeUnknown = !definitiveRejection,
                                error = uiError,
                            ),
                        )
                    }
                },
            )
        }
    }

    private suspend fun unwatchOldMask(oldEmailId: String, accountGeneration: Long) {
        runSuspendCatching {
            watchedMasksRepository.setWatched(
                id = oldEmailId,
                watched = false,
                expectedGeneration = accountGeneration,
            )
        }
    }

    fun undoRotatePause(oldEmailId: String, previousState: EmailState, restoreWatch: Boolean = false) {
        if (oldEmailId.isBlank() || !inFlightOldMaskUpdates.add(oldEmailId)) return
        val accountGeneration = sessionRepository.accountGeneration
        viewModelScope.launch {
            try {
                maskedEmailRepository.updateMaskedEmail(
                    id = oldEmailId,
                    params = UpdateMaskedEmailParams(state = previousState),
                    expectedGeneration = accountGeneration,
                ).fold(
                    onSuccess = { restored ->
                        if (sessionRepository.accountGeneration != accountGeneration) return@fold
                        if (restoreWatch) {
                            runSuspendCatching {
                                watchedMasksRepository.setWatched(
                                    id = oldEmailId,
                                    watched = true,
                                    lastMessageAt = restored?.lastMessageAt
                                        ?: maskedEmailRepository.peekMaskedEmail(oldEmailId)?.lastMessageAt,
                                    expectedGeneration = accountGeneration,
                                )
                            }
                        }
                        _events.send(MaskedEmailDetailEvent.OldMaskRestored)
                    },
                    onFailure = { error ->
                        if (sessionRepository.accountGeneration != accountGeneration || error is StaleAccountException) {
                            return@fold
                        }
                        _events.send(MaskedEmailDetailEvent.OldMaskRestoreFailed)
                    },
                )
            } finally {
                inFlightOldMaskUpdates.remove(oldEmailId)
            }
        }
    }

    fun retryPauseOldMask(oldEmailId: String, previousState: EmailState) {
        if (oldEmailId.isBlank() || !inFlightOldMaskUpdates.add(oldEmailId)) return
        val accountGeneration = sessionRepository.accountGeneration
        viewModelScope.launch {
            try {
                maskedEmailRepository.updateMaskedEmail(
                    id = oldEmailId,
                    params = UpdateMaskedEmailParams(state = EmailState.DISABLED),
                    expectedGeneration = accountGeneration,
                ).fold(
                    onSuccess = {
                        if (sessionRepository.accountGeneration != accountGeneration) return@fold
                        val wasWatched = !sessionRepository.session.value.isDemo &&
                            runSuspendCatching { oldEmailId in watchedMasksRepository.watchedIds.first() }
                                .getOrDefault(false)
                        if (wasWatched) unwatchOldMask(oldEmailId, accountGeneration)
                        _events.send(
                            MaskedEmailDetailEvent.OldMaskPaused(oldEmailId, previousState, wasWatched),
                        )
                    },
                    onFailure = { error ->
                        if (sessionRepository.accountGeneration != accountGeneration || error is StaleAccountException) {
                            return@fold
                        }
                        _events.send(MaskedEmailDetailEvent.OldMaskPauseFailed(oldEmailId, previousState))
                    },
                )
            } finally {
                inFlightOldMaskUpdates.remove(oldEmailId)
            }
        }
    }
}

data class MaskedEmailDetailUiState(
    val isLoading: Boolean = false,
    val isDemo: Boolean = false,
    val isOffline: Boolean = false,
    val updateOperation: MaskedEmailDetailUpdate? = null,
    val isDeleting: Boolean = false,
    val isDestroying: Boolean = false,
    val isPinned: Boolean = false,
    val isWatched: Boolean = false,
    val canPostWatchAlerts: Boolean = true,
    val watchChannelMuted: Boolean = false,
    val watchInterval: WatchInterval = WatchInterval.DEFAULT,
    val confirmBeforeDisable: Boolean? = null,
    val pendingDisableConfirmation: PendingDisableConfirmation? = null,
    val pendingNotificationRationale: WatchNotificationRationaleAction? = null,
    val email: MaskedEmail? = null,
    val editedDescription: String = "",
    val editedForDomain: String = "",
    val editedUrl: String = "",
    val error: UiError? = null,
    val rotation: RotateMaskUiState = RotateMaskUiState(),
) {
    val isUpdating: Boolean get() = updateOperation != null

    val isRotating: Boolean get() = rotation.isRotating

    val hasChanges: Boolean get() = pendingChanges != null

    val pendingChanges: UpdateMaskedEmailParams?
        get() {
            val current = email ?: return null
            // Comparing against the normalized origin avoids treating "figma.com" as dirty
            // when the server already holds "https://figma.com"; invalid input still stays dirty.
            val forDomainChange = editedForDomain.trimmedIfChangedFrom(current.forDomain)?.takeIf { raw ->
                val normalized = MaskedEmailMetadata.normalizeForDomain(raw)
                normalized == null || normalized != current.forDomain.orEmpty()
            }
            // Empty string clears a field; null leaves its server value unchanged.
            val params = UpdateMaskedEmailParams(
                description = editedDescription.trimmedIfChangedFrom(current.description),
                forDomain = forDomainChange,
                url = editedUrl.trimmedIfChangedFrom(current.url),
            )
            return params.takeIf { it.description != null || it.forDomain != null || it.url != null }
        }
}

data class PendingDisableConfirmation(
    val requestId: Long,
    val emailId: String,
    val generation: Int,
    val accountGeneration: Long,
)

enum class MaskedEmailDetailUpdate {
    TOGGLE_STATE,
    SAVE_CHANGES,
}

enum class WatchNotificationRationaleAction {
    REQUEST_PERMISSION,
    OPEN_SETTINGS,
    OPEN_CHANNEL_SETTINGS,
}

enum class RotateOldMaskMode {
    PAUSE_NOW,
    KEEP_ACTIVE,
}

data class RotateMaskUiState(
    val isOpen: Boolean = false,
    val mode: RotateOldMaskMode = RotateOldMaskMode.PAUSE_NOW,
    val isRotating: Boolean = false,
    val creationOutcomeUnknown: Boolean = false,
    val error: UiError? = null,
)

sealed class MaskedEmailDetailEvent {
    data object Updated : MaskedEmailDetailEvent()
    data class Deleted(
        val id: String,
        val previousState: EmailState,
        val removedWatch: WatchUndoSnapshot? = null,
    ) : MaskedEmailDetailEvent()
    data class PermanentlyDeleted(val id: String) : MaskedEmailDetailEvent()
    data object RequestNotificationPermission : MaskedEmailDetailEvent()
    data object OpenNotificationSettings : MaskedEmailDetailEvent()
    data object OpenWatchChannelSettings : MaskedEmailDetailEvent()
    data class Rotated(
        val newEmailId: String,
        val newEmailAddress: String,
        val oldEmailId: String,
        val oldPreviousState: EmailState,
        val oldMaskPaused: Boolean,
        val oldMaskPauseFailed: Boolean,
        val oldWasWatched: Boolean = false,
    ) : MaskedEmailDetailEvent()
    data object OldMaskRestored : MaskedEmailDetailEvent()
    data object OldMaskRestoreFailed : MaskedEmailDetailEvent()
    data class OldMaskPaused(
        val oldEmailId: String,
        val previousState: EmailState,
        val oldWasWatched: Boolean = false,
    ) : MaskedEmailDetailEvent()
    data class OldMaskPauseFailed(val oldEmailId: String, val previousState: EmailState) : MaskedEmailDetailEvent()
}

private const val KEY_EDITED_DESCRIPTION = "editedDescription"
private const val KEY_EDITED_FOR_DOMAIN = "editedForDomain"
private const val KEY_EDITED_URL = "editedUrl"
