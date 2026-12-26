package com.fastmask.data.diagnostics

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import com.fastmask.core.ApplicationScope
import com.fastmask.core.IoDispatcher
import com.fastmask.core.runSuspendCatching
import com.fastmask.data.local.GenerationGuard
import com.fastmask.data.local.settingsDataStore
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
import kotlinx.serialization.json.Json
import retrofit2.HttpException
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Strictly on-device, opt-in diagnostic error log store.
 *
 * - Preference defaults to `false` (off). When off, [record] is a no-op and writes nothing to disk.
 * - Entries live in `noBackupFilesDir/local_error_logs.json`, excluded from Android Auto Backup
 *   and device transfers, and are never uploaded to any remote server.
 * - Mandatory [LocalErrorRedactor.redact] runs before any entry is persisted.
 * - Bounded to the newest [MAX_ENTRIES] entries with atomic temp-file replacement.
 * - Disabling logging, tapping Clear, or signing out advances [guard] and deletes the file immediately.
 */
@Singleton
class LocalErrorLogStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val logFile: File,
    private val ioDispatcher: CoroutineDispatcher,
    private val appScope: CoroutineScope,
    private val nowEpochMs: () -> Long = System::currentTimeMillis,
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
                dataStore.edit { prefs -> prefs[ENABLED_KEY] = false }
                withContext(ioDispatcher) { deleteFiles() }
                loaded = true
                _entries.value = emptyList()
            } else {
                dataStore.edit { prefs -> prefs[ENABLED_KEY] = true }
                cachedEnabled = true
            }
        }
    }

    override suspend fun clear() {
        mutex.withLock {
            guard.advance()
            withContext(ioDispatcher) { deleteFiles() }
            loaded = true
            _entries.value = emptyList()
        }
    }

    override suspend fun record(
        subsystem: LocalErrorSubsystem,
        source: String,
        throwable: Throwable?,
        messageOverride: String?,
        httpStatusOverride: Int?,
    ) {
        if (!isLoggingEnabled()) return
        val generation = guard.current()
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
                    if (!guard.isCurrent(generation) || !isLoggingEnabledLocked()) {
                        return@withLock
                    }
                    ensureLoadedLocked()
                    val updated = (listOf(entry) + _entries.value).take(MAX_ENTRIES)
                    writeToDiskLocked(updated)
                    _entries.value = updated
                }
            }
        }
    }

    override fun recordAsync(
        subsystem: LocalErrorSubsystem,
        source: String,
        throwable: Throwable?,
        messageOverride: String?,
        httpStatusOverride: Int?,
    ) {
        if (cachedEnabled == false) return
        appScope.launch(ioDispatcher) {
            record(
                subsystem = subsystem,
                source = source,
                throwable = throwable,
                messageOverride = messageOverride,
                httpStatusOverride = httpStatusOverride,
            )
        }
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        withContext(ioDispatcher) {
            mutex.withLock {
                ensureLoadedLocked()
            }
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        _entries.value = readFromDiskLocked()
        loaded = true
    }

    private suspend fun isLoggingEnabled(): Boolean {
        cachedEnabled?.let { return it }
        return withContext(ioDispatcher) {
            isLoggingEnabledLocked()
        }
    }

    private suspend fun isLoggingEnabledLocked(): Boolean {
        cachedEnabled?.let { return it }
        val stored = runSuspendCatching { dataStore.data.first()[ENABLED_KEY] ?: false }
            .getOrDefault(false)
        cachedEnabled = stored
        return stored
    }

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
        val rawMessage = messageOverride?.takeIf { it.isNotBlank() }
            ?: throwable?.message?.takeIf { it.isNotBlank() }
            ?: defaultMessageFor(throwable, httpStatus)
        val redactedSource = LocalErrorRedactor.redact(source).ifEmpty { subsystem.name }
        val redactedMessage = LocalErrorRedactor.redact(rawMessage).ifEmpty { category }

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
            tmpFile.delete()
        }
    }

    private fun deleteFiles() {
        runCatching { tmpFile().delete() }
        runCatching { logFile.delete() }
    }

    private fun tmpFile(): File = File(logFile.parentFile, "${logFile.name}.tmp")

    companion object {
        const val MAX_ENTRIES = 200
        const val LOG_FILE_NAME = "local_error_logs.json"

        internal val ENABLED_KEY = booleanPreferencesKey("local_error_logs_enabled")

        private val serializerJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}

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
    throwable is RateLimitedException || httpStatus == 429 ->
        "Rate limited" to false
    throwable is ServerErrorException || (httpStatus != null && httpStatus in 500..599) ->
        "Server unavailable" to false
    throwable is IOException ->
        "No connection" to true
    throwable is RequestRejectedException || throwable is InvalidRequestException ->
        "Request rejected" to false
    subsystem == LocalErrorSubsystem.BACKUP ->
        "Backup failed" to false
    else ->
        "Operation failed" to false
}

private fun defaultMessageFor(throwable: Throwable?, httpStatus: Int?): String = when {
    throwable is AuthRejectedException || httpStatus == 401 || httpStatus == 403 ->
        "Fastmail rejected the API token"
    throwable is RateLimitedException || httpStatus == 429 ->
        "Fastmail throttled requests"
    throwable is ServerErrorException || (httpStatus != null && httpStatus in 500..599) ->
        "Upstream JMAP endpoint returned HTTP ${httpStatus ?: 500}"
    throwable is IOException ->
        "Network unavailable"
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
