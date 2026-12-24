package com.fastmask.data.local

import android.content.Context
import androidx.annotation.VisibleForTesting
import com.fastmask.core.ApplicationScope
import com.fastmask.core.IoDispatcher
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.model.applyUpdate
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Last known good snapshot of the account's masks, so the list is readable
 * without a network.
 *
 * This is the user's full set of masked addresses on disk, so it is encrypted
 * with a Keystore-backed AES-256-GCM key and dropped on sign-out.
 */
@Singleton
class MaskedEmailCache internal constructor(
    private val filesDirProvider: () -> File,
    private val appScope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val crypto: AesGcmCrypto,
    private val legacyReader: LegacyCacheReader,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @ApplicationScope appScope: CoroutineScope,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(
        filesDirProvider = { context.filesDir },
        appScope = appScope,
        ioDispatcher = ioDispatcher,
        crypto = KeystoreAesGcm,
        legacyReader = LegacyEncryptedFileCacheReader(context),
    )

    private val file: File get() = File(filesDirProvider(), FILE_NAME)
    private val tempFile: File get() = File(filesDirProvider(), TEMP_FILE_NAME)
    private val legacyStagingDir: File get() = File(filesDirProvider(), LEGACY_STAGING_DIR)

    // Guards in-memory state transitions (generation/ticket checks, memoryCache updates,
    // pendingWrite queue, writerJob lifecycle). Never held across disk I/O or crypto, and
    // never acquired by peekMemory().
    private val stateLock = Any()

    // Serializes disk reads, encrypted disk writes, and clear() file deletions so two
    // writers never interleave on disk and clear() cannot race a write.
    // Lock order if ever nested: always diskLock -> stateLock.
    private val diskLock = Any()

    // Without it a slow fetch re-encrypts the account's masks onto disk after
    // log-out, which `docs/privacy.md` promises removes them.
    private val guard = GenerationGuard()

    private class MemoryEntry(
        val owner: String,
        val fileLength: Long,
        val lastModified: Long,
        val masks: CachedMasks,
        val jmapState: String?,
        val masksById: Map<String, MaskedEmail>,
        val generation: Long,
        val ticket: Long,
    )

    private class PendingWrite(
        val masks: List<MaskedEmail>,
        val owner: String,
        val now: Instant,
        val generation: Long,
        val ticket: Long,
        val cachedMasks: CachedMasks,
        val jmapState: String?,
        val masksById: Map<String, MaskedEmail>,
    )

    @Volatile
    private var memoryCache: MemoryEntry? = null

    private var pendingWrite: PendingWrite? = null
    private var writerJob: Job? = null

    private val _snapshotUpdates = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Emits whenever the cached snapshot is refreshed, patched, or cleared. */
    val snapshotUpdates: Flow<Unit> = _snapshotUpdates.asSharedFlow()

    suspend fun refresh(
        owner: String,
        now: Instant = Instant.now(),
        fetch: suspend () -> Result<List<MaskedEmail>>,
    ): Result<List<MaskedEmail>> {
        val generation = guard.current()
        val ticket = guard.nextTicket()
        return fetch().onSuccess { masks ->
            publishAndEnqueue(masks, owner, now, generation, ticket, jmapState = null)
        }
    }

    internal suspend fun refreshWithState(
        owner: String,
        now: Instant = Instant.now(),
        fetch: suspend (CachedSnapshotState?) -> Result<SyncedMasks>,
    ): Result<List<MaskedEmail>> {
        val generation = guard.current()
        val ticket = guard.nextTicket()
        val current = readWithState(owner)
        return fetch(current)
            .onSuccess { synced ->
                if (!synced.unchanged || current == null) {
                    publishAndEnqueue(synced.masks, owner, now, generation, ticket, synced.jmapState)
                }
            }
            .map { it.masks }
    }

    private fun publishAndEnqueue(
        masks: List<MaskedEmail>,
        owner: String,
        now: Instant,
        generation: Long,
        ticket: Long,
        jmapState: String?,
    ) {
        if (!guard.isCurrent(generation)) return
        val cachedMasks = CachedMasks(masks = masks, cachedAt = now)
        val masksById = masks.associateBy { it.id }
        synchronized(stateLock) {
            if (!guard.isCurrent(generation)) return
            if (!guard.claimWrite(ticket)) return
            enqueueLocked(masks, owner, now, generation, ticket, jmapState, cachedMasks, masksById)
        }
    }

    private fun enqueueLocked(
        masks: List<MaskedEmail>,
        owner: String,
        now: Instant,
        generation: Long,
        ticket: Long,
        jmapState: String?,
        cachedMasks: CachedMasks = CachedMasks(masks = masks, cachedAt = now),
        masksById: Map<String, MaskedEmail> = masks.associateBy { it.id },
    ) {
        memoryCache = MemoryEntry(
            owner = owner,
            fileLength = UNWRITTEN_FILE_STAT,
            lastModified = UNWRITTEN_FILE_STAT,
            masks = cachedMasks,
            jmapState = jmapState,
            masksById = masksById,
            generation = generation,
            ticket = ticket,
        )
        pendingWrite = PendingWrite(
            masks = masks,
            owner = owner,
            now = now,
            generation = generation,
            ticket = ticket,
            cachedMasks = cachedMasks,
            jmapState = jmapState,
            masksById = masksById,
        )
        ensureWriterScheduledLocked()
        _snapshotUpdates.tryEmit(Unit)
    }

    /**
     * Patches a single mask into an existing cached snapshot for [owner] without
     * fabricating a partial snapshot when none exists yet.
     */
    fun upsert(owner: String, mask: MaskedEmail) {
        patch(owner) { masks ->
            val index = masks.indexOfFirst { it.id == mask.id }
            if (index >= 0) {
                masks.toMutableList().apply { set(index, mask) }
            } else {
                masks + mask
            }
        }
    }

    /**
     * Applies [patches] to matching masks in an existing cached snapshot for [owner] in one pass,
     * preserving `jmapState` and `cachedAt`. Returns the patched masks when every patched ID exists
     * in the snapshot, or `null` without mutating the snapshot when the cache is empty, belongs to
     * another owner, or misses any ID in [patches].
     */
    fun patchAll(
        owner: String,
        patches: Map<String, UpdateMaskedEmailParams>,
    ): List<MaskedEmail>? {
        if (patches.isEmpty()) return emptyList()
        var patchedMasks: List<MaskedEmail>? = null
        val applied = patch(owner) { masks ->
            val updated = ArrayList<MaskedEmail>(masks.size)
            val patched = ArrayList<MaskedEmail>(patches.size)
            for (mask in masks) {
                val params = patches[mask.id]
                if (params != null) {
                    val next = mask.applyUpdate(params)
                    updated.add(next)
                    patched.add(next)
                } else {
                    updated.add(mask)
                }
            }
            if (patched.size != patches.size) {
                patchedMasks = null
                null
            } else {
                patchedMasks = patched
                updated
            }
        }
        return if (applied) patchedMasks else null
    }

    /**
     * Removes a destroyed mask from an existing cached snapshot for [owner].
     */
    fun remove(owner: String, id: String) {
        patch(owner) { masks ->
            val filtered = masks.filterNot { it.id == id }
            if (filtered.size == masks.size) null else filtered
        }
    }

    private fun patch(owner: String, transform: (List<MaskedEmail>) -> List<MaskedEmail>?): Boolean {
        synchronized(stateLock) {
            val generation = guard.current()
            val current = memoryCache
            if (current != null && current.owner == owner && current.generation == generation) {
                val updated = transform(current.masks.masks) ?: return false
                val ticket = guard.nextTicket()
                if (!guard.claimWrite(ticket)) return false
                enqueueLocked(updated, owner, current.masks.cachedAt, generation, ticket, current.jmapState)
                return true
            }
        }

        synchronized(diskLock) {
            val generation = synchronized(stateLock) {
                val gen = guard.current()
                val current = memoryCache
                if (current != null && current.owner == owner && current.generation == gen) {
                    val updated = transform(current.masks.masks) ?: return false
                    val ticket = guard.nextTicket()
                    if (!guard.claimWrite(ticket)) return false
                    enqueueLocked(updated, owner, current.masks.cachedAt, gen, ticket, current.jmapState)
                    return true
                }
                gen
            }

            val diskState = readWithState(owner) ?: return false

            synchronized(stateLock) {
                if (!guard.isCurrent(generation)) return false
                val current = memoryCache
                val baseMasks: CachedMasks
                val baseJmapState: String?
                if (current != null && current.owner == owner && current.generation == generation) {
                    baseMasks = current.masks
                    baseJmapState = current.jmapState
                } else {
                    baseMasks = diskState.masks
                    baseJmapState = diskState.jmapState
                }
                val updated = transform(baseMasks.masks) ?: return false
                val ticket = guard.nextTicket()
                if (!guard.claimWrite(ticket)) return false
                enqueueLocked(updated, owner, baseMasks.cachedAt, generation, ticket, baseJmapState)
                return true
            }
        }
    }

    private fun ensureWriterScheduledLocked() {
        if (writerJob != null) return
        val job = appScope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
            drainPendingWrites()
        }
        writerJob = job
        job.start()
    }

    private suspend fun drainPendingWrites() {
        val myJob = currentCoroutineContext()[Job]
        try {
            while (true) {
                val next = synchronized(stateLock) {
                    if (writerJob !== myJob) return
                    val candidate = pendingWrite
                    if (candidate == null) {
                        writerJob = null
                        return
                    }
                    pendingWrite = null
                    candidate
                }
                writeToDisk(next)
            }
        } finally {
            synchronized(stateLock) {
                if (writerJob === myJob) {
                    writerJob = null
                }
            }
        }
    }

    private fun writeToDisk(pending: PendingWrite) {
        synchronized(diskLock) {
            val superseded = synchronized(stateLock) {
                !guard.isCurrent(pending.generation) ||
                    (pendingWrite != null && pendingWrite!!.ticket > pending.ticket)
            }
            if (superseded) return

            runCatching {
                val payload = MaskedEmailSnapshotCodec.payload(
                    pending.masks,
                    pending.owner,
                    pending.now,
                    pending.jmapState,
                )
                val plaintext = MaskedEmailSnapshotCodec.encode(payload).toByteArray(Charsets.UTF_8)
                val encrypted = crypto.encrypt(plaintext, AAD)
                if (!guard.isCurrent(pending.generation)) {
                    tempFile.delete()
                    return
                }
                // Atomic replace via sibling temp file: purpose-label AAD does not
                // depend on the file name, so no staging directory is needed.
                val moved = writeFileAtomically(file, tempFile, encrypted)
                if (moved) {
                    runCatching { legacyStagingDir.deleteRecursively() }
                    val target = file
                    val length = target.length()
                    val modified = target.lastModified()
                    synchronized(stateLock) {
                        val current = memoryCache
                        if (
                            guard.isCurrent(pending.generation) &&
                            current != null &&
                            current.generation == pending.generation &&
                            current.ticket == pending.ticket
                        ) {
                            memoryCache = MemoryEntry(
                                owner = pending.owner,
                                fileLength = length,
                                lastModified = modified,
                                masks = pending.cachedMasks,
                                jmapState = pending.jmapState,
                                masksById = pending.masksById,
                                generation = pending.generation,
                                ticket = pending.ticket,
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * A snapshot written for a different owner, or by an older build that wrote
     * none, is treated as absent. The file name is fixed and the snapshot carries
     * no addresses of its own to give a mismatch away, so this check is what keeps
     * account A's masks from being shown to account B if a sign-out cleanup failed.
     */
    fun read(owner: String): CachedMasks? = readWithState(owner)?.masks

    internal fun readWithState(owner: String): CachedSnapshotState? = synchronized(diskLock) {
        val (generation, entryBeforeRead) = synchronized(stateLock) {
            guard.current() to memoryCache
        }
        if (
            entryBeforeRead != null &&
            entryBeforeRead.owner == owner &&
            entryBeforeRead.generation == generation &&
            entryBeforeRead.fileLength == UNWRITTEN_FILE_STAT
        ) {
            return@synchronized CachedSnapshotState(
                masks = entryBeforeRead.masks,
                jmapState = entryBeforeRead.jmapState,
            )
        }

        runCatching {
            val target = file
            if (!target.exists()) {
                synchronized(stateLock) {
                    val current = memoryCache
                    if (current != null && current.fileLength != UNWRITTEN_FILE_STAT && current === entryBeforeRead) {
                        memoryCache = null
                    }
                }
                return@synchronized null
            }
            val currentLength = target.length()
            val currentModified = target.lastModified()
            if (
                entryBeforeRead != null &&
                entryBeforeRead.owner == owner &&
                entryBeforeRead.generation == generation &&
                entryBeforeRead.fileLength == currentLength &&
                entryBeforeRead.lastModified == currentModified
            ) {
                return@synchronized CachedSnapshotState(
                    masks = entryBeforeRead.masks,
                    jmapState = entryBeforeRead.jmapState,
                )
            }

            val rawBytes = target.readBytes()
            if (crypto.hasEnvelopeHeader(rawBytes)) {
                val bytes = crypto.decrypt(rawBytes, AAD)
                val snapshot = MaskedEmailSnapshotCodec.decode(String(bytes, Charsets.UTF_8))
                if (snapshot.owner != owner) {
                    return@synchronized null
                }
                val result = CachedSnapshotState(
                    masks = snapshot.masks,
                    jmapState = snapshot.jmapState,
                )
                val masksById = result.masks.masks.associateBy { it.id }
                synchronized(stateLock) {
                    if (guard.isCurrent(generation) && memoryCache === entryBeforeRead) {
                        memoryCache = MemoryEntry(
                            owner = owner,
                            fileLength = currentLength,
                            lastModified = currentModified,
                            masks = result.masks,
                            jmapState = result.jmapState,
                            masksById = masksById,
                            generation = generation,
                            ticket = READ_TICKET,
                        )
                    }
                }
                return@synchronized result
            }

            // Release 1 lazy migration: file does not carry the new envelope
            // header, so attempt a read-only decrypt via legacy EncryptedFile.
            val legacyBytes = legacyReader.readBytes(target)
            val snapshot = MaskedEmailSnapshotCodec.decode(String(legacyBytes, Charsets.UTF_8))
            if (snapshot.owner == null || snapshot.owner != owner) {
                // Legacy snapshot with no owner or a different owner must be
                // treated as absent and deleted without exposing masks.
                runCatching {
                    target.delete()
                    tempFile.delete()
                    legacyStagingDir.deleteRecursively()
                }
                synchronized(stateLock) {
                    val current = memoryCache
                    if (current != null && current.fileLength != UNWRITTEN_FILE_STAT && current === entryBeforeRead) {
                        memoryCache = null
                    }
                }
                return@synchronized null
            }
            val migrated = runCatching {
                val encrypted = crypto.encrypt(legacyBytes, AAD)
                if (!writeFileAtomically(target, tempFile, encrypted)) return@runCatching false
                val verified = crypto.decrypt(target.readBytes(), AAD)
                verified.contentEquals(legacyBytes)
            }.getOrDefault(false)

            val result = CachedSnapshotState(
                masks = snapshot.masks,
                jmapState = snapshot.jmapState,
            )
            if (migrated) {
                runCatching { legacyStagingDir.deleteRecursively() }
                val newLength = target.length()
                val newModified = target.lastModified()
                val masksById = result.masks.masks.associateBy { it.id }
                synchronized(stateLock) {
                    if (guard.isCurrent(generation) && memoryCache === entryBeforeRead) {
                        memoryCache = MemoryEntry(
                            owner = owner,
                            fileLength = newLength,
                            lastModified = newModified,
                            masks = result.masks,
                            jmapState = result.jmapState,
                            masksById = masksById,
                            generation = generation,
                            ticket = READ_TICKET,
                        )
                    }
                }
            }
            result
        }.getOrNull()
    }

    fun peekMemory(id: String): MaskedEmail? = memoryCache?.masksById?.get(id)

    fun clear() {
        val jobToCancel: Job?
        synchronized(diskLock) {
            synchronized(stateLock) {
                guard.advance()
                memoryCache = null
                pendingWrite = null
                jobToCancel = writerJob
                writerJob = null
            }
            runCatching {
                file.delete()
                tempFile.delete()
                legacyStagingDir.deleteRecursively()
            }
        }
        jobToCancel?.cancel()
        _snapshotUpdates.tryEmit(Unit)
    }

    /**
     * Suspends until all currently queued or in-flight background disk writes finish.
     */
    @VisibleForTesting
    suspend fun awaitPendingWrites() {
        while (true) {
            val job = synchronized(stateLock) { writerJob } ?: return
            job.join()
        }
    }

    internal companion object {
        const val FILE_NAME = "masked_emails_cache.bin"
        const val TEMP_FILE_NAME = "masked_emails_cache.bin.tmp"
        const val LEGACY_STAGING_DIR = "cache_staging"
        private const val UNWRITTEN_FILE_STAT = -1L
        private const val READ_TICKET = 0L
        private val AAD = "com.fastmask.masked_email_cache.v1".toByteArray(Charsets.UTF_8)
    }
}

internal data class CachedSnapshotState(
    val masks: CachedMasks,
    val jmapState: String?,
)

internal data class SyncedMasks(
    val masks: List<MaskedEmail>,
    val jmapState: String?,
    val unchanged: Boolean = false,
)

internal class DecodedSnapshot(
    val owner: String?,
    val masks: CachedMasks,
    val jmapState: String? = null,
)

/**
 * The on-disk layout is frozen: files written by earlier builds must read back
 * unchanged, so a field is only ever added as optional and never renamed.
 */
internal object MaskedEmailSnapshotCodec {

    private val json = Json { ignoreUnknownKeys = true }

    fun payload(
        masks: List<MaskedEmail>,
        owner: String?,
        now: Instant,
        jmapState: String? = null,
    ): CachedSnapshot =
        CachedSnapshot(
            cachedAtEpochMs = now.toEpochMilli(),
            owner = owner,
            masks = masks.map { it.toCached() },
            jmapState = jmapState,
        )

    fun encode(payload: CachedSnapshot): String =
        json.encodeToString(CachedSnapshot.serializer(), payload)

    fun decode(text: String): DecodedSnapshot =
        decoded(json.decodeFromString(CachedSnapshot.serializer(), text))

    private fun decoded(payload: CachedSnapshot): DecodedSnapshot = DecodedSnapshot(
        owner = payload.owner,
        masks = CachedMasks(
            masks = payload.masks.map { it.toDomain() },
            cachedAt = Instant.ofEpochMilli(payload.cachedAtEpochMs),
        ),
        jmapState = payload.jmapState,
    )
}

// `owner` and `jmapState` are optional so snapshots written by older builds still deserialize.
@Serializable
internal data class CachedSnapshot(
    val cachedAtEpochMs: Long,
    val owner: String? = null,
    val masks: List<CachedMask>,
    val jmapState: String? = null,
)

@Serializable
internal data class CachedMask(
    val id: String,
    val email: String,
    val state: String,
    val forDomain: String? = null,
    val description: String? = null,
    val createdBy: String? = null,
    val url: String? = null,
    val emailPrefix: String? = null,
    val createdAtEpochMs: Long? = null,
    val lastMessageAtEpochMs: Long? = null,
)

private fun MaskedEmail.toCached() = CachedMask(
    id = id,
    email = email,
    state = state.name,
    forDomain = forDomain,
    description = description,
    createdBy = createdBy,
    url = url,
    emailPrefix = emailPrefix,
    createdAtEpochMs = createdAt?.toEpochMilli(),
    lastMessageAtEpochMs = lastMessageAt?.toEpochMilli(),
)

private fun CachedMask.toDomain() = MaskedEmail(
    id = id,
    email = email,
    // An unknown state name (older or newer app version) degrades to DISABLED
    // rather than throwing: showing a mask as off is safe, losing the whole
    // cache because of one row is not. (The wire DTO differs on purpose: an
    // absent state there is PENDING, Fastmail's documented default.)
    state = EmailState.entries.firstOrNull { it.name == state } ?: EmailState.DISABLED,
    forDomain = forDomain,
    description = description,
    createdBy = createdBy,
    url = url,
    emailPrefix = emailPrefix,
    createdAt = createdAtEpochMs?.let(Instant::ofEpochMilli),
    lastMessageAt = lastMessageAtEpochMs?.let(Instant::ofEpochMilli),
)
