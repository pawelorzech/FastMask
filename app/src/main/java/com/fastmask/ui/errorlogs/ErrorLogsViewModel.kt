package com.fastmask.ui.errorlogs

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fastmask.core.QuietWriteFailure
import com.fastmask.domain.diagnostics.LocalErrorEntry
import com.fastmask.domain.diagnostics.LocalErrorFormatter
import com.fastmask.domain.diagnostics.LocalErrorLogRepository
import com.fastmask.domain.diagnostics.LocalErrorSubsystem
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class ErrorLogFilter(val subsystem: LocalErrorSubsystem?) {
    ALL(null),
    SYNC(LocalErrorSubsystem.SYNC),
    WATCH(LocalErrorSubsystem.WATCH),
    QUICK_MASK(LocalErrorSubsystem.QUICK_MASK),
}

data class ErrorLogsUiState(
    val loggingEnabled: Boolean = false,
    val selectedFilter: ErrorLogFilter = ErrorLogFilter.ALL,
    val entries: List<LocalErrorEntry> = emptyList(),
    val expandedIds: Set<String> = emptySet(),
) {
    val filteredEntries: List<LocalErrorEntry>
        get() {
            val target = selectedFilter.subsystem ?: return entries
            return entries.filter { it.subsystem == target }
        }
}

@HiltViewModel
class ErrorLogsViewModel @Inject constructor(
    private val repository: LocalErrorLogRepository,
) : ViewModel() {

    private val selectedFilter = MutableStateFlow(ErrorLogFilter.ALL)
    private val expandedIds = MutableStateFlow<Set<String>>(emptySet())

    val uiState: StateFlow<ErrorLogsUiState> = combine(
        repository.enabled,
        repository.entries,
        selectedFilter,
        expandedIds,
    ) { enabled, entries, filter, expanded ->
        val validIds = entries.mapTo(HashSet(entries.size)) { it.id }
        ErrorLogsUiState(
            loggingEnabled = enabled,
            selectedFilter = filter,
            entries = entries,
            expandedIds = expanded.filterTo(LinkedHashSet()) { it in validIds },
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ErrorLogsUiState(),
    )

    fun selectFilter(filter: ErrorLogFilter) {
        selectedFilter.value = filter
    }

    fun toggleExpanded(entryId: String) {
        expandedIds.update { current ->
            if (entryId in current) current - entryId else current + entryId
        }
    }

    fun clearLogs() {
        expandedIds.value = emptySet()
        viewModelScope.launch(QuietWriteFailure) {
            repository.clear()
        }
    }

    fun formatDiagnostics(versionName: String): String =
        LocalErrorFormatter.formatForSupport(
            entries = uiState.value.filteredEntries,
            appVersion = versionName,
        )
}
