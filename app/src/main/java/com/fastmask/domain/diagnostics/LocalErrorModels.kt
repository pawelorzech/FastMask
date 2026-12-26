package com.fastmask.domain.diagnostics

import kotlinx.coroutines.flow.Flow
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

enum class LocalErrorSubsystem {
    SYNC,
    WATCH,
    QUICK_MASK,
    BACKUP,
}

data class LocalErrorEntry(
    val id: String,
    val timestampEpochMs: Long,
    val subsystem: LocalErrorSubsystem,
    val source: String,
    val category: String,
    val httpStatus: Int? = null,
    val exceptionClass: String,
    val message: String,
    val isWarning: Boolean = false,
)

/**
 * User opt-in preference for storing redacted diagnostic error logs strictly on device.
 * Independent from remote crash reporting and always defaults to `false`.
 */
interface LocalErrorLogSetting {
    val enabled: Flow<Boolean>
    suspend fun setEnabled(enabled: Boolean)
}

/**
 * Records redacted diagnostic error entries on device when [LocalErrorLogSetting.enabled] is `true`.
 * When disabled, recording is a no-op and writes nothing to disk.
 */
interface LocalErrorLogger {
    suspend fun record(
        subsystem: LocalErrorSubsystem,
        source: String,
        throwable: Throwable?,
        messageOverride: String? = null,
        httpStatusOverride: Int? = null,
    )

    fun recordAsync(
        subsystem: LocalErrorSubsystem,
        source: String,
        throwable: Throwable?,
        messageOverride: String? = null,
        httpStatusOverride: Int? = null,
    )
}

interface LocalErrorLogRepository : LocalErrorLogSetting, LocalErrorLogger {
    val entries: Flow<List<LocalErrorEntry>>
    suspend fun clear()
}

object NoOpLocalErrorLogger : LocalErrorLogger {
    override suspend fun record(
        subsystem: LocalErrorSubsystem,
        source: String,
        throwable: Throwable?,
        messageOverride: String?,
        httpStatusOverride: Int?,
    ) = Unit

    override fun recordAsync(
        subsystem: LocalErrorSubsystem,
        source: String,
        throwable: Throwable?,
        messageOverride: String?,
        httpStatusOverride: Int?,
    ) = Unit
}

object NoOpLocalErrorLogRepository : LocalErrorLogRepository, LocalErrorLogger by NoOpLocalErrorLogger {
    override val enabled: Flow<Boolean> = kotlinx.coroutines.flow.flowOf(false)
    override val entries: Flow<List<LocalErrorEntry>> = kotlinx.coroutines.flow.flowOf(emptyList())
    override suspend fun setEnabled(enabled: Boolean) = Unit
    override suspend fun clear() = Unit
}

/**
 * Coroutine context marker used when a higher-level subsystem (such as Watch or Quick Mask)
 * delegates to `MaskedEmailRepository` and records its own subsystem-specific diagnostic entry,
 * preventing duplicate `SYNC` entries for the same failure.
 */
class LocalErrorLoggingSuppression : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<LocalErrorLoggingSuppression>
}
