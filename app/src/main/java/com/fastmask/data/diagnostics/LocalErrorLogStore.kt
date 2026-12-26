package com.fastmask.data.diagnostics

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import com.fastmask.core.ApplicationScope
import com.fastmask.core.IoDispatcher
import com.fastmask.core.runSuspendCatching
import com.fastmask.data.api.JmapException
import com.fastmask.data.local.GenerationGuard
import com.fastmask.data.local.settingsDataStore
import com.fastmask.domain.auth.MaskedEmailScopeMissingException
import com.fastmask.domain.diagnostics.LocalErrorEntry
import com.fastmask.domain.diagnostics.LocalErrorLogRepository
import com.fastmask.domain.diagnostics.LocalErrorRedactor
import com.fastmask.domain.diagnostics.LocalErrorSubsystem
import com.fastmask.domain.error.AuthRejectedException
import com.fastmask.domain.error.InvalidRequestException
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.error.RequestRejectedException
import com.fastmask.domain.error.ServerErrorException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import retrofit2.HttpException
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Strictly on-device, opt-in diagnostic error log store.
 *
 * - Preference defaults to `false` (off). When off, [record] is a no-op and writes nothing to disk.
 * - Entries live in `noBackupFilesDir/local_error_logs.json`, excluded from Android Auto Backup
 *   and device transfers, and are never uploaded to any remote server.
 * - Persisted entries use strictly allowlisted, app-generated categories/messages (never arbitrary
 *   `Throwable.message` or server-provided descriptions) and pass through [LocalErrorRedactor.redact].
 * - Bounded to the newest [MAX_ENTRIES] entries with atomic temp-file replacement.
 * - Disabling logging, tapping Clear, or signing out advances [guard], durably marks a pending
 *   purge before deleting files, and fails closed on startup if any leftover files remain.
 */
@Singleton
class LocalErrorLogStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val logFile: File,
    private val ioDispatcher: CoroutineDispatcher,
    private val appScope: CoroutineScope,
    private val nowEpochMs: () -> Long = System::currentTimeMillis,
    private val deleteFile: (File) -> Boolean = { it.delete() },
) : LocalErrorLogRepository {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @ApplicationScope appScope: CoroutineScope,
    ) : this(
        dataStore = context.settingsDataStore,
        logFile = File(context.noBackupFilesDir, LOG_FILE_NAME),
        ioDispatcher = ioDispatcher,
        appScope = appScope,
        nowEpochMs = System::currentTimeMillis,
        deleteFile = { it.delete() },
    )

    private val mutex = Mutex()
    private val guard = GenerationGuard()
    private val idSequence = AtomicLong(0L)

    @Volatile
    private var cachedEnabled: Boolean? = null

    private var loaded = false

    private val _entries = MutableStateFlow<List<LocalErrorEntry>>(emptyList())

    override val enabled: Flow<Boolean> = dataStore.data
        .map { prefs -> prefs[ENABLED_KEY] ?: false }
        .catch { cause ->
            if (cause is IOException) emit(false) else throw cause
        }
        .distinctUntilChanged()
        .onEach { value -> cachedEnabled = value }

    override val entries: Flow<List<LocalErrorEntry>> = _entries.onStart {
        ensureLoaded()
    }

    override suspend fun setEnabled(enabled: Boolean) {
        mutex.withLock {
            if (!enabled) {
                cachedEnabled = false
                guard.advance()
                loaded = false
                _entries.value = emptyList()
                dataStore.edit { prefs ->
                    prefs[ENABLED_KEY] = false
                    prefs[PURGE_PENDING_KEY] = true
                }
                val deleted = withContext(ioDispatcher) { deleteFiles() }
                if (!deleted) {
                    throw IOException("Failed to delete local error log files")
                }
                dataStore.edit { prefs -> prefs[PURGE_PENDING_KEY] = false }
            } else {
                guard.advance()
                val (wasEnabled, purgePending) = readPrefsOrFailClosed()
                if (!wasEnabled || purgePending) {
                    loaded = false
                    _entries.value = emptyList()
                    val deleted = withContext(ioDispatcher) { deleteFiles() }
                    if (!deleted) {
                        cachedEnabled = false
                        dataStore.edit { prefs ->
                            prefs[ENABLED_KEY] = false
                            prefs[PURGE_PENDING_KEY] = true
                        }
                        throw IOException("Failed to purge retained local error log files before enabling")
                    }
                    dataStore.edit { prefs ->
                        prefs[ENABLED_KEY] = true
                        prefs[PURGE_PENDING_KEY] = false
                    }
                    cachedEnabled = true
                    loaded = true
                } else {
                    cachedEnabled = true
                }
            }
        }
    }

    override suspend fun clear() {
        mutex.withLock {
            guard.advance()
            loaded = false
            _entries.value = emptyList()
            dataStore.edit { prefs -> prefs[PURGE_PENDING_KEY] = true }
            val deleted = withContext(ioDispatcher) { deleteFiles() }
            if (!deleted) {
                throw IOException("Failed to delete local error log files")
            }
            dataStore.edit { prefs -> prefs[PURGE_PENDING_KEY] = false }
            if (cachedEnabled == true) {
                loaded = true
            }
        }
    }

    override suspend fun record(
        subsystem: LocalErrorSubsystem,
        source: String,
        throwable: Throwable?,
        messageOverride: String?,
        httpStatusOverride: Int?,
    ) {
        val enqueueGeneration = guard.current()
        recordWithGeneration(
            expectedGeneration = enqueueGeneration,
            subsystem = subsystem,
            source = source,
            throwable = throwable,
            messageOverride = messageOverride,
            httpStatusOverride = httpStatusOverride,
        )
    }

    override fun recordAsync(
        subsystem: LocalErrorSubsystem,
        source: String,
        throwable: Throwable?,
        messageOverride: String?,
        httpStatusOverride: Int?,
    ) {
        if (cachedEnabled == false) return
        val enqueueGeneration = guard.current()
        appScope.launch(ioDispatcher) {
            recordWithGeneration(
                expectedGeneration = enqueueGeneration,
                subsystem = subsystem,
                source = source,
                throwable = throwable,
                messageOverride = messageOverride,
                httpStatusOverride = httpStatusOverride,
            )
        }
    }

    private suspend fun recordWithGeneration(
        expectedGeneration: Long,
        subsystem: LocalErrorSubsystem,
        source: String,
        throwable: Throwable?,
        messageOverride: String?,
        httpStatusOverride: Int?,
    ) {
        if (!guard.isCurrent(expectedGeneration) || !isLoggingEnabled()) return
        val entry = buildRedactedEntry(
            subsystem = subsystem,
            source = source,
            throwable = throwable,
            messageOverride = messageOverride,
            httpStatusOverride = httpStatusOverride,
        )
        runSuspendCatching {
            withContext(ioDispatcher) {
                mutex.withLock {
                    if (!guard.isCurrent(expectedGeneration)) {
                        return@withLock
                    }
                    if (!ensureLoadedLocked()) {
                        return@withLock
                    }
                    val updated = (listOf(entry) + _entries.value).take(MAX_ENTRIES)
                    writeToDiskLocked(updated)
                    _entries.value = updated
                }
            }
        }
    }

    private suspend fun ensureLoaded() {
        withContext(ioDispatcher) {
            mutex.withLock {
                ensureLoadedLocked()
            }
        }
    }

    /**
     * Loads persisted entries only when consent is enabled and no purge is pending.
     * Returns `true` when the store is enabled, clean, and ready for reads/writes;
     * returns `false` when disabled or when a pending purge could not complete (fail closed).
     */
    private suspend fun ensureLoadedLocked(): Boolean {
        if (loaded && cachedEnabled == true) return true
        val (isEnabled, purgePending) = readPrefsOrFailClosed()
        cachedEnabled = isEnabled
        if (!isEnabled) {
            loaded = false
            _entries.value = emptyList()
            val deleted = deleteFiles()
            if (deleted && purgePending) {
                runSuspendCatching {
                    dataStore.edit { prefs -> prefs[PURGE_PENDING_KEY] = false }
                }
            }
            return false
        }
        if (purgePending) {
            loaded = false
            _entries.value = emptyList()
            val deleted = deleteFiles()
            if (!deleted) {
                return false
            }
            val clearedFlag = runSuspendCatching {
                dataStore.edit { prefs -> prefs[PURGE_PENDING_KEY] = false }
            }.isSuccess
            if (!clearedFlag) {
                return false
            }
            loaded = true
            return true
        }
        deleteFileIfPresent(tmpFile())
        _entries.value = readFromDiskLocked()
        loaded = true
        return true
    }

    private suspend fun isLoggingEnabled(): Boolean {
        cachedEnabled?.let { return it }
        return withContext(ioDispatcher) {
            val (isEnabled, _) = readPrefsOrFailClosed()
            cachedEnabled = isEnabled
            isEnabled
        }
    }

    private suspend fun readPrefsOrFailClosed(): Pair<Boolean, Boolean> =
        runSuspendCatching {
            val prefs = dataStore.data.first()
            val isEnabled = prefs[ENABLED_KEY] ?: false
            val purgePending = prefs[PURGE_PENDING_KEY] ?: false
            isEnabled to purgePending
        }.getOrDefault(false to false)

    private fun buildRedactedEntry(
        subsystem: LocalErrorSubsystem,
        source: String,
        throwable: Throwable?,
        messageOverride: String?,
        httpStatusOverride: Int?,
    ): LocalErrorEntry {
        val now = nowEpochMs()
        val seq = idSequence.incrementAndGet()
        val httpStatus = httpStatusOverride ?: extractHttpStatus(throwable)
        val exceptionClass = throwable?.javaClass?.simpleName?.takeIf { it.isNotBlank() }
            ?: "DiagnosticError"
        val (category, isWarning) = classifyFailure(subsystem, throwable, httpStatus)
        val safeMessage = messageOverride?.takeIf { it.isNotBlank() }
            ?: safeMessageFor(subsystem, throwable, httpStatus)
        val redactedSource = LocalErrorRedactor.redact(source).ifEmpty { subsystem.name }
        val redactedMessage = LocalErrorRedactor.redact(safeMessage).ifEmpty { category }

        return LocalErrorEntry(
            id = "$now-$seq",
            timestampEpochMs = now,
            subsystem = subsystem,
            source = redactedSource,
            category = category,
            httpStatus = httpStatus,
            exceptionClass = exceptionClass,
            message = redactedMessage,
            isWarning = isWarning,
        )
    }

    private fun readFromDiskLocked(): List<LocalErrorEntry> {
        if (!logFile.isFile) return emptyList()
        return runCatching {
            val raw = logFile.readText(Charsets.UTF_8)
            val parsed = serializerJson.decodeFromString<StoredLocalErrorLog>(raw)
            parsed.entries.take(MAX_ENTRIES).mapNotNull { it.toDomainOrNull() }
        }.getOrDefault(emptyList())
    }

    private fun writeToDiskLocked(entries: List<LocalErrorEntry>) {
        logFile.parentFile?.mkdirs()
        val tmpFile = tmpFile()
        val payload = StoredLocalErrorLog(entries = entries.map { it.toStored() })
        val encoded = serializerJson.encodeToString(StoredLocalErrorLog.serializer(), payload)
        tmpFile.writeText(encoded, Charsets.UTF_8)
        if (!tmpFile.renameTo(logFile)) {
            tmpFile.copyTo(logFile, overwrite = true)
            deleteFileIfPresent(tmpFile)
        }
    }

    private fun deleteFiles(): Boolean {
        val tmpDeleted = deleteFileIfPresent(tmpFile())
        val logDeleted = deleteFileIfPresent(logFile)
        return tmpDeleted && logDeleted
    }

    private fun deleteFileIfPresent(file: File): Boolean {
        if (!file.exists()) return true
        return runCatching {
            deleteFile(file) || !file.exists()
        }.getOrDefault(false)
    }

    private fun tmpFile(): File = File(logFile.parentFile, "${logFile.name}.tmp")

    companion object {
        const val MAX_ENTRIES = 200
        const val LOG_FILE_NAME = "local_error_logs.json"

        internal val ENABLED_KEY = booleanPreferencesKey("local_error_logs_enabled")
        internal val PURGE_PENDING_KEY = booleanPreferencesKey("local_error_logs_purge_pending")

        private val serializerJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}

private val ALLOWED_JMAP_ERROR_TYPES = setOf(
    "accountNotFound",
    "accountNotSupportedByMethod",
    "accountReadOnly",
    "alreadyExists",
    "cannotCalculateChanges",
    "forbidden",
    "invalidArguments",
    "invalidProperties",
    "notFound",
    "overQuota",
    "rateLimit",
    "requestTooLarge",
    "serverFail",
    "serverPartialFail",
    "serverUnavailable",
    "singleton",
    "stateMismatch",
    "tooLarge",
    "unknownMethod",
)

private fun extractHttpStatus(throwable: Throwable?): Int? {
    var current = throwable
    var depth = 0
    while (current != null && depth < 6) {
        if (current is HttpException) return current.code()
        current = current.cause
        depth++
    }
    return when (throwable) {
        is AuthRejectedException -> 401
        is RateLimitedException -> 429
        is ServerErrorException -> 503
        else -> null
    }
}

private fun classifyFailure(
    subsystem: LocalErrorSubsystem,
    throwable: Throwable?,
    httpStatus: Int?,
): Pair<String, Boolean> = when {
    throwable is AuthRejectedException || httpStatus == 401 || httpStatus == 403 ->
        "Token rejected" to false
    throwable is MaskedEmailScopeMissingException ->
        "Permission missing" to false
    throwable is RateLimitedException || httpStatus == 429 ->
        "Rate limited" to false
    throwable is ServerErrorException || (httpStatus != null && httpStatus in 500..599) ->
        "Server unavailable" to false
    throwable is SocketTimeoutException || throwable is InterruptedIOException ->
        "Timeout" to true
    throwable is IOException ->
        "No connection" to true
    throwable is SerializationException ->
        "Invalid response" to false
    throwable is RequestRejectedException || throwable is InvalidRequestException ->
        "Request rejected" to false
    subsystem == LocalErrorSubsystem.BACKUP ->
        "Backup failed" to false
    else ->
        "Operation failed" to false
}

private fun safeMessageFor(
    subsystem: LocalErrorSubsystem,
    throwable: Throwable?,
    httpStatus: Int?,
): String = when {
    throwable is AuthRejectedException || httpStatus == 401 || httpStatus == 403 ->
        "Fastmail rejected the API token"
    throwable is MaskedEmailScopeMissingException ->
        "API token lacks Masked Email permission"
    throwable is RateLimitedException || httpStatus == 429 ->
        "Fastmail throttled requests"
    throwable is ServerErrorException || (httpStatus != null && httpStatus in 500..599) ->
        "Upstream JMAP endpoint returned HTTP ${httpStatus ?: 500}"
    throwable is SocketTimeoutException || throwable is InterruptedIOException ->
        "Network request timed out"
    throwable is IOException ->
        "Network unavailable"
    throwable is SerializationException ->
        "Unexpected response format from server"
    throwable is JmapException -> {
        val allowedType = throwable.errorType?.takeIf { it in ALLOWED_JMAP_ERROR_TYPES }
        if (allowedType != null) {
            "Fastmail rejected the JMAP request ($allowedType)"
        } else {
            "Fastmail rejected the JMAP request"
        }
    }
    throwable is RequestRejectedException || throwable is InvalidRequestException ->
        "Request was rejected"
    subsystem == LocalErrorSubsystem.BACKUP ->
        "Encrypted backup operation failed"
    else ->
        "Operation failed"
}

@Serializable
private data class StoredLocalErrorLog(
    val entries: List<StoredLocalErrorEntry> = emptyList(),
)

@Serializable
private data class StoredLocalErrorEntry(
    val id: String,
    val timestampEpochMs: Long,
    val subsystem: String,
    val source: String,
    val category: String,
    val httpStatus: Int? = null,
    val exceptionClass: String,
    val message: String,
    val isWarning: Boolean = false,
) {
    fun toDomainOrNull(): LocalErrorEntry? {
        val parsedSubsystem = runCatching { LocalErrorSubsystem.valueOf(subsystem) }.getOrNull()
            ?: return null
        return LocalErrorEntry(
            id = id,
            timestampEpochMs = timestampEpochMs,
            subsystem = parsedSubsystem,
            source = source,
            category = category,
            httpStatus = httpStatus,
            exceptionClass = exceptionClass,
            message = message,
            isWarning = isWarning,
        )
    }
}

private fun LocalErrorEntry.toStored(): StoredLocalErrorEntry = StoredLocalErrorEntry(
    id = id,
    timestampEpochMs = timestampEpochMs,
    subsystem = subsystem.name,
    source = source,
    category = category,
    httpStatus = httpStatus,
    exceptionClass = exceptionClass,
    message = message,
    isWarning = isWarning,
)
