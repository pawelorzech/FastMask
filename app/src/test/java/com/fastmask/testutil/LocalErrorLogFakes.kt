package com.fastmask.testutil

import com.fastmask.domain.diagnostics.LocalErrorEntry
import com.fastmask.domain.diagnostics.LocalErrorLogRepository
import com.fastmask.domain.diagnostics.LocalErrorRedactor
import com.fastmask.domain.diagnostics.LocalErrorSubsystem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger

class FakeLocalErrorLogRepository(
    initialEnabled: Boolean = false,
    initialEntries: List<LocalErrorEntry> = emptyList(),
) : LocalErrorLogRepository {

    private val enabledState = MutableStateFlow(initialEnabled)
    private val entriesState = MutableStateFlow(initialEntries)
    private val idCounter = AtomicInteger(1)

    val setEnabledCalls = mutableListOf<Boolean>()
    var clearCalls = 0
        private set

    override val enabled: Flow<Boolean> = enabledState.asStateFlow()
    override val entries: Flow<List<LocalErrorEntry>> = entriesState.asStateFlow()

    override suspend fun setEnabled(enabled: Boolean) {
        setEnabledCalls += enabled
        enabledState.value = enabled
        if (!enabled) {
            entriesState.value = emptyList()
        }
    }

    override suspend fun record(
        subsystem: LocalErrorSubsystem,
        source: String,
        throwable: Throwable?,
        messageOverride: String?,
        httpStatusOverride: Int?,
    ) {
        if (!enabledState.value) return
        val rawMessage = messageOverride ?: throwable?.message ?: throwable?.javaClass?.simpleName ?: "Unknown error"
        val entry = LocalErrorEntry(
            id = "fake-${idCounter.getAndIncrement()}",
            timestampEpochMs = 1_700_000_000_000L + idCounter.get() * 1_000L,
            subsystem = subsystem,
            source = source,
            category = httpStatusOverride?.let { "HTTP $it" } ?: "ERROR",
            httpStatus = httpStatusOverride,
            exceptionClass = throwable?.javaClass?.simpleName ?: "Error",
            message = LocalErrorRedactor.redact(rawMessage),
        )
        entriesState.value = listOf(entry) + entriesState.value
    }

    override fun recordAsync(
        subsystem: LocalErrorSubsystem,
        source: String,
        throwable: Throwable?,
        messageOverride: String?,
        httpStatusOverride: Int?,
    ) {
        if (!enabledState.value) return
        val rawMessage = messageOverride ?: throwable?.message ?: throwable?.javaClass?.simpleName ?: "Unknown error"
        val entry = LocalErrorEntry(
            id = "fake-${idCounter.getAndIncrement()}",
            timestampEpochMs = 1_700_000_000_000L + idCounter.get() * 1_000L,
            subsystem = subsystem,
            source = source,
            category = httpStatusOverride?.let { "HTTP $it" } ?: "ERROR",
            httpStatus = httpStatusOverride,
            exceptionClass = throwable?.javaClass?.simpleName ?: "Error",
            message = LocalErrorRedactor.redact(rawMessage),
        )
        entriesState.value = listOf(entry) + entriesState.value
    }

    override suspend fun clear() {
        clearCalls++
        entriesState.value = emptyList()
    }

    fun currentEntries(): List<LocalErrorEntry> = entriesState.value
    fun isEnabled(): Boolean = enabledState.value
}
