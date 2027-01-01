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
import com.fastmask.domain.repository.CachedSnapshotUpdate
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
import java.security.MessageDigest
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
    private val freshnessFile: File get() = File(filesDirProvider(), FRESHNESS_FILE_NAME)
    private val freshnessTempFile: File get() = File(filesDirProvider(), FRESHNESS_TEMP_FILE_NAME)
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
        val snapshotTicket: Long,
        val persistedSnapshotSha256: String?,
    )

    private class PendingWrite(
        val masks: List<MaskedEmail>,
        val owner: String,
        val cachedAt: Instant,
        val contentUpdatedAt: Instant,
        val generation: Long,
        val ticket: Long,
        val cachedMasks: CachedMasks,
        val jmapState: String?,
        val masksById: Map<String, MaskedEmail>,
    )

    private class PendingFreshnessWrite(
        val owner: String,
        val validatedAt: Instant,
        val jmapState: String?,
        val snapshotTicket: Long,
        val generation: Long,
        val ticket: Long,
    )

    private sealed interface PendingDiskWork {
        class Snapshot(val write: PendingWrite) : PendingDiskWork
        class Freshness(val write: PendingFreshnessWrite) : PendingDiskWork
    }

    @Volatile
    private var memoryCache: MemoryEntry? = null

    private var pendingWrite: PendingWrite? = null
    private var pendingFreshnessWrite: PendingFreshnessWrite? = null
    private var writerJob: Job? = null

    private val _snapshotUpdateEvents = MutableSharedFlow<CachedSnapshotUpdate>(
        extraBufferCapacity = SNAPSHOT_EVENTS_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * Emits a typed event whenever the cached snapshot changes content ([CachedSnapshotUpdate.CONTENT])
     * or has its freshness timestamp validated without content changes ([CachedSnapshotUpdate.FRESHNESS]).
     */
    val snapshotUpdateEvents: Flow<CachedSnapshotUpdate> = _snapshotUpdateEvents.asSharedFlow()

    private val _snapshotUpdates = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Emits whenever the cached snapshot is refreshed, patched, or cleared. */
    val snapshotUpdates: Flow<Unit> = _snapshotUpdates.asSharedFlow()

    private fun emitSnapshotUpdate(event: CachedSnapshotUpdate) {
        _snapshotUpdateEvents.tryEmit(event)
        _snapshotUpdates.tryEmit(Unit)
    }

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
                } else {
                    recordValidated(owner, now, generation, ticket)
                }
            }
            .map { it.masks }
    }

    private fun recordValidated(
        owner: String,
        now: Instant,
        generation: Long,
        ticket: Long,
    ) {
        if (!guard.isCurrent(generation)) return
        val updated = synchronized(stateLock) {
            if (!guard.isCurrent(generation)) return@synchronized false
            val current = memoryCache
            if (current == null || current.owner != owner || current.generation != generation) {
                return@synchronized false
            }
            if (!guard.claimWrite(ticket)) return@synchronized false
            val nextValidatedAt = maxOf(current.masks.cachedAt, now)
            val updatedMasks = current.masks.copy(cachedAt = nextValidatedAt)
            memoryCache = MemoryEntry(
                owner = current.owner,
                fileLength = current.fileLength,
                lastModified = current.lastModified,
                masks = updatedMasks,
                jmapState = current.jmapState,
                masksById = current.masksById,
                generation = generation,
                ticket = ticket,
                snapshotTicket = current.snapshotTicket,
                persistedSnapshotSha256 = current.persistedSnapshotSha256,
            )
            // Only queue a freshness sidecar write when this snapshot is already persisted on disk
            // or has a matching full snapshot write in flight that may persist it first.
            val canPersistFreshness = current.persistedSnapshotSha256 != null ||
                (pendingWrite != null && pendingWrite!!.ticket == current.snapshotTicket) ||
                writerJob != null
            if (canPersistFreshness) {
                pendingFreshnessWrite = PendingFreshnessWrite(
                    owner = owner,
                    validatedAt = nextValidatedAt,
                    jmapState = current.jmapState,
                    snapshotTicket = current.snapshotTicket,
                    generation = generation,
                    ticket = ticket,
                )
                ensureWriterScheduledLocked()
            }
            true
        }
        if (updated) {
            emitSnapshotUpdate(CachedSnapshotUpdate.FRESHNESS)
        }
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
        val cachedMasks = CachedMasks(masks = masks, cachedAt = now, contentUpdatedAt = now)
        val masksById = masks.associateBy { it.id }
        synchronized(stateLock) {
            if (!guard.isCurrent(generation)) return
            if (!guard.claimWrite(ticket)) return
            enqueueLocked(
                masks = masks,
                owner = owner,
                cachedAt = now,
                contentUpdatedAt = now,
                generation = generation,
                ticket = ticket,
                jmapState = jmapState,
                cachedMasks = cachedMasks,
                masksById = masksById,
            )
        }
    }

    private fun enqueueLocked(
        masks: List<MaskedEmail>,
        owner: String,
        cachedAt: Instant,
        contentUpdatedAt: Instant = cachedAt,
        generation: Long,
        ticket: Long,
        jmapState: String?,
        cachedMasks: CachedMasks = CachedMasks(
            masks = masks,
            cachedAt = cachedAt,
            contentUpdatedAt = contentUpdatedAt,
        ),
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
            snapshotTicket = ticket,
            persistedSnapshotSha256 = null,
        )
        pendingWrite = PendingWrite(
            masks = masks,
            owner = owner,
            cachedAt = cachedAt,
            contentUpdatedAt = contentUpdatedAt,
            generation = generation,
            ticket = ticket,
            cachedMasks = cachedMasks,
            jmapState = jmapState,
            masksById = masksById,
        )
        pendingFreshnessWrite = null
        ensureWriterScheduledLocked()
        emitSnapshotUpdate(CachedSnapshotUpdate.CONTENT)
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

    /**
     * Removes multiple destroyed masks from an existing cached snapshot for [owner] in one pass.
     */
    fun removeAll(owner: String, ids: Set<String>) {
        if (ids.isEmpty()) return
        patch(owner) { masks ->
            val filtered = masks.filterNot { it.id in ids }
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
                enqueueLocked(
                    masks = updated,
                    owner = owner,
                    cachedAt = current.masks.cachedAt,
                    contentUpdatedAt = current.masks.contentUpdatedAt,
                    generation = generation,
                    ticket = ticket,
                    jmapState = current.jmapState,
                )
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
                    enqueueLocked(
                        masks = updated,
                        owner = owner,
                        cachedAt = current.masks.cachedAt,
                        contentUpdatedAt = current.masks.contentUpdatedAt,
                        generation = gen,
                        ticket = ticket,
                        jmapState = current.jmapState,
                    )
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
                enqueueLocked(
                    masks = updated,
                    owner = owner,
                    cachedAt = baseMasks.cachedAt,
                    contentUpdatedAt = baseMasks.contentUpdatedAt,
                    generation = generation,
                    ticket = ticket,
                    jmapState = baseJmapState,
                )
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
                val next: PendingDiskWork = synchronized(stateLock) {
                    if (writerJob !== myJob) return
                    val snapshot = pendingWrite
                    if (snapshot != null) {
                        pendingWrite = null
                        PendingDiskWork.Snapshot(snapshot)
                    } else {
                        val freshness = pendingFreshnessWrite
                        if (freshness != null) {
                            pendingFreshnessWrite = null
                            PendingDiskWork.Freshness(freshness)
                        } else {
                            writerJob = null
                            return
                        }
                    }
                }
                when (next) {
                    is PendingDiskWork.Snapshot -> writeToDisk(next.write)
                    is PendingDiskWork.Freshness -> writeFreshnessToDisk(next.write)
                }
            }
        } finally {
            synchronized(stateLock) {
                if (writerJob === myJob) {
                    writerJob = null
                }
            }
        }
    }

    private fun writeFreshnessToDisk(pending: PendingFreshnessWrite) {
        synchronized(diskLock) {
            val targetEntry = synchronized(stateLock) {
                val superseded = !guard.isCurrent(pending.generation) ||
                    (pendingWrite != null && pendingWrite!!.ticket > pending.ticket) ||
                    (pendingFreshnessWrite != null && pendingFreshnessWrite!!.ticket > pending.ticket)
                if (superseded) return@synchronized null
                val current = memoryCache ?: return@synchronized null
                if (
                    current.generation != pending.generation ||
                    current.owner != pending.owner ||
                    current.snapshotTicket != pending.snapshotTicket ||
                    current.jmapState != pending.jmapState ||
                    current.persistedSnapshotSha256 == null
                ) {
                    return@synchronized null
                }
                current
            } ?: return

            val snapshotSha256 = targetEntry.persistedSnapshotSha256 ?: return
            val target = file
            if (
                !target.exists() ||
                target.length() != targetEntry.fileLength ||
                target.lastModified() != targetEntry.lastModified
            ) {
                return
            }

            runCatching {
                val bytes = MaskedEmailSnapshotCodec.encodeFreshness(
                    CachedFreshness(
                        owner = pending.owner,
                        validatedAtEpochMs = pending.validatedAt.toEpochMilli(),
                        snapshotSha256 = snapshotSha256,
                        jmapState = pending.jmapState,
                    ),
                ).toByteArray(Charsets.UTF_8)
                if (!guard.isCurrent(pending.generation)) {
                    freshnessTempFile.delete()
                    return
                }
                writeFileAtomically(freshnessFile, freshnessTempFile, bytes)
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
                    masks = pending.masks,
                    owner = pending.owner,
                    now = pending.cachedAt,
                    jmapState = pending.jmapState,
                    contentUpdatedAt = pending.contentUpdatedAt,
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
                    val snapshotSha256 = sha256Hex(encrypted)
                    val shouldClearFreshness = synchronized(stateLock) {
                        val current = memoryCache
                        if (
                            guard.isCurrent(pending.generation) &&
                            current != null &&
                            current.generation == pending.generation &&
                            current.snapshotTicket == pending.ticket
                        ) {
                            memoryCache = MemoryEntry(
                                owner = pending.owner,
                                fileLength = length,
                                lastModified = modified,
                                masks = current.masks,
                                jmapState = pending.jmapState,
                                masksById = pending.masksById,
                                generation = pending.generation,
                                ticket = current.ticket,
                                snapshotTicket = current.snapshotTicket,
                                persistedSnapshotSha256 = snapshotSha256,
                            )
                        }
                        pendingFreshnessWrite == null &&
                            (current == null || current.ticket <= pending.ticket)
                    }
                    if (shouldClearFreshness) {
                        runCatching {
                            freshnessFile.delete()
                            freshnessTempFile.delete()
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
                val snapshotSha256 = sha256Hex(rawBytes)
                val result = CachedSnapshotState(
                    masks = applyFreshnessLocked(snapshot.masks, owner, snapshotSha256, snapshot.jmapState),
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
                            snapshotTicket = READ_TICKET,
                            persistedSnapshotSha256 = snapshotSha256,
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
            val migratedEncrypted = runCatching {
                val encrypted = crypto.encrypt(legacyBytes, AAD)
                if (!writeFileAtomically(target, tempFile, encrypted)) return@runCatching null
                val verified = crypto.decrypt(target.readBytes(), AAD)
                if (verified.contentEquals(legacyBytes)) encrypted else null
            }.getOrNull()

            val result = CachedSnapshotState(
                masks = applyFreshnessLocked(snapshot.masks, owner, sha256Hex(rawBytes), snapshot.jmapState),
                jmapState = snapshot.jmapState,
            )
            if (migratedEncrypted != null) {
                runCatching { legacyStagingDir.deleteRecursively() }
                val newLength = target.length()
                val newModified = target.lastModified()
                val migratedSha256 = sha256Hex(migratedEncrypted)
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
                            snapshotTicket = READ_TICKET,
                            persistedSnapshotSha256 = migratedSha256,
                        )
                    }
                }
            }
            result
        }.getOrNull()
    }

    private fun applyFreshnessLocked(
        masks: CachedMasks,
        owner: String,
        snapshotSha256: String,
        jmapState: String?,
    ): CachedMasks {
        val validatedAt = readFreshnessLocked(owner, snapshotSha256, jmapState) ?: return masks
        return if (validatedAt.isAfter(masks.cachedAt)) {
            masks.copy(cachedAt = validatedAt)
        } else {
            masks
        }
    }

    private fun readFreshnessLocked(
        owner: String,
        snapshotSha256: String,
        jmapState: String?,
    ): Instant? = runCatching {
        val target = freshnessFile
        if (!target.exists()) return@runCatching null
        val decoded = MaskedEmailSnapshotCodec.decodeFreshness(target.readText(Charsets.UTF_8))
        if (
            decoded.owner != owner ||
            decoded.snapshotSha256 != snapshotSha256 ||
            decoded.jmapState != jmapState
        ) {
            return@runCatching null
        }
        Instant.ofEpochMilli(decoded.validatedAtEpochMs)
    }.getOrNull()

    fun peekMemory(id: String): MaskedEmail? = memoryCache?.masksById?.get(id)

    fun clear() {
        val jobToCancel: Job?
        synchronized(diskLock) {
            synchronized(stateLock) {
                guard.advance()
                memoryCache = null
                pendingWrite = null
                pendingFreshnessWrite = null
                jobToCancel = writerJob
                writerJob = null
            }
            runCatching {
                file.delete()
                tempFile.delete()
                freshnessFile.delete()
                freshnessTempFile.delete()
                legacyStagingDir.deleteRecursively()
            }
        }
        jobToCancel?.cancel()
        emitSnapshotUpdate(CachedSnapshotUpdate.CONTENT)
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
        private const val SNAPSHOT_EVENTS_BUFFER_CAPACITY = 64
        const val FILE_NAME = "masked_emails_cache.bin"
        const val TEMP_FILE_NAME = "masked_emails_cache.bin.tmp"
        const val FRESHNESS_FILE_NAME = "masked_emails_cache.freshness.json"
        const val FRESHNESS_TEMP_FILE_NAME = "masked_emails_cache.freshness.json.tmp"
        const val LEGACY_STAGING_DIR = "cache_staging"
        private const val UNWRITTEN_FILE_STAT = -1L
        private const val READ_TICKET = 0L
        private val AAD = "com.fastmask.masked_email_cache.v1".toByteArray(Charsets.UTF_8)
        private val HEX_CHARS = "0123456789abcdef".toCharArray()

        private fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val chars = CharArray(digest.size * 2)
            for (i in digest.indices) {
                val value = digest[i].toInt() and 0xFF
                chars[i * 2] = HEX_CHARS[value ushr 4]
                chars[i * 2 + 1] = HEX_CHARS[value and 0x0F]
            }
            return String(chars)
        }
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
        contentUpdatedAt: Instant = now,
    ): CachedSnapshot =
        CachedSnapshot(
            cachedAtEpochMs = now.toEpochMilli(),
            owner = owner,
            masks = masks.map { it.toCached() },
            jmapState = jmapState,
            contentUpdatedAtEpochMs = contentUpdatedAt.takeIf { it != now }?.toEpochMilli(),
        )

    fun encode(payload: CachedSnapshot): String =
        json.encodeToString(CachedSnapshot.serializer(), payload)

    fun decode(text: String): DecodedSnapshot =
        decoded(json.decodeFromString(CachedSnapshot.serializer(), text))

    fun encodeFreshness(freshness: CachedFreshness): String =
        json.encodeToString(CachedFreshness.serializer(), freshness)

    fun decodeFreshness(text: String): CachedFreshness =
        json.decodeFromString(CachedFreshness.serializer(), text)

    private fun decoded(payload: CachedSnapshot): DecodedSnapshot {
        val cachedAt = Instant.ofEpochMilli(payload.cachedAtEpochMs)
        val contentUpdatedAt = payload.contentUpdatedAtEpochMs?.let(Instant::ofEpochMilli) ?: cachedAt
        return DecodedSnapshot(
            owner = payload.owner,
            masks = CachedMasks(
                masks = payload.masks.map { it.toDomain() },
                cachedAt = cachedAt,
                contentUpdatedAt = contentUpdatedAt,
            ),
            jmapState = payload.jmapState,
        )
    }
}

// `owner`, `jmapState`, and `contentUpdatedAtEpochMs` are optional so snapshots written by older builds still deserialize.
@Serializable
internal data class CachedSnapshot(
    val cachedAtEpochMs: Long,
    val owner: String? = null,
    val masks: List<CachedMask>,
    val jmapState: String? = null,
    val contentUpdatedAtEpochMs: Long? = null,
)

@Serializable
internal data class CachedFreshness(
    val owner: String,
    val validatedAtEpochMs: Long,
    val snapshotSha256: String,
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
