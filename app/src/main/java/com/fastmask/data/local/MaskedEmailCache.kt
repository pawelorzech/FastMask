package com.fastmask.data.local

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.security.crypto.EncryptedFile
import androidx.security.crypto.MasterKey
import com.fastmask.core.ApplicationScope
import com.fastmask.core.IoDispatcher
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Last known good snapshot of the account's masks, so the list is readable
 * without a network.
 *
 * This is the user's full set of masked addresses on disk, so it is encrypted
 * with a Keystore-backed key and dropped on sign-out.
 */
@Singleton
class MaskedEmailCache internal constructor(
    private val filesDirProvider: () -> File,
    private val appScope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val storage: EncryptedFileStorage,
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
        storage = TinkEncryptedFileStorage(context),
    )

    private val file: File get() = File(filesDirProvider(), FILE_NAME)

    /**
     * Staging copy, in its own directory but under the SAME file name.
     *
     * The name is not cosmetic: `EncryptedFile` passes `File.getName()` to Tink
     * as the associated data of the AEAD stream, so a file encrypted as
     * `masked_emails_cache.bin.tmp` and then renamed can never be decrypted
     * again — the AAD no longer matches and every read fails the tag check.
     * Staging in a sibling directory keeps the name identical, so the rename is
     * transparent.
     */
    private val stagingFile: File
        get() = File(File(filesDirProvider(), STAGING_DIR).apply { mkdirs() }, FILE_NAME)

    // Guards in-memory state transitions (generation/ticket checks, memoryCache updates,
    // pendingWrite queue, writerJob lifecycle). Never held across disk I/O or Tink, and
    // never acquired by peekMemory().
    private val stateLock = Any()

    // Serializes disk reads, encrypted disk writes, and clear() file deletions so two
    // writers never interleave on one EncryptedFile and clear() cannot race a write.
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
        val masksById: Map<String, MaskedEmail>,
        val generation: Long,
        val writeSeq: Long,
    )

    private class PendingWrite(
        val masks: List<MaskedEmail>,
        val owner: String,
        val now: Instant,
        val generation: Long,
        val writeSeq: Long,
        val cachedMasks: CachedMasks,
        val masksById: Map<String, MaskedEmail>,
    )

    @Volatile
    private var memoryCache: MemoryEntry? = null

    // Monotonic sequence incremented under stateLock on every accepted publish
    // (refresh or patch) so out-of-order per-record patches still supersede
    // earlier queued disk writes cleanly.
    private var nextWriteSeq = 0L
    private var pendingWrite: PendingWrite? = null
    private var writerJob: Job? = null

    suspend fun refresh(
        owner: String,
        now: Instant = Instant.now(),
        fetch: suspend () -> Result<List<MaskedEmail>>,
    ): Result<List<MaskedEmail>> {
        val generation = guard.current()
        val ticket = guard.nextTicket()
        return fetch().onSuccess { masks ->
            publishAndEnqueue(masks, owner, now, generation, ticket)
        }
    }

    /**
     * Runs a confirmed mutation and patches the existing snapshot for [owner]
     * in place under the same generation guard and async writer as [refresh],
     * ordering concurrent patches per [recordKey] so mutations to different
     * masks do not discard each other when they complete out of start order.
     *
     * When no snapshot exists yet for [owner], nothing is written: a single
     * mutation must not fabricate a partial list as a full offline snapshot.
     */
    suspend fun <T> mutate(
        owner: String,
        recordKey: (T) -> String,
        action: suspend () -> Result<T>,
        patch: (List<MaskedEmail>, T) -> List<MaskedEmail>,
    ): Result<T> {
        val generation = guard.current()
        val ticket = guard.nextTicket()
        return action().onSuccess { value ->
            patchSnapshot(owner, generation, ticket, recordKey(value)) { current -> patch(current, value) }
        }
    }

    private fun patchSnapshot(
        owner: String,
        generation: Long,
        ticket: Long,
        recordKey: String,
        transform: (List<MaskedEmail>) -> List<MaskedEmail>,
    ) {
        if (!guard.isCurrent(generation)) return
        if (tryPatchMemory(owner, generation, ticket, recordKey, transform)) return
        // Memory cache was absent or for a different owner/generation: load from disk
        // outside stateLock (preserving diskLock -> stateLock order). If no snapshot
        // exists on disk for this owner, leave disk untouched without claiming a ticket.
        if (read(owner) == null) return
        tryPatchMemory(owner, generation, ticket, recordKey, transform)
    }

    private fun tryPatchMemory(
        owner: String,
        generation: Long,
        ticket: Long,
        recordKey: String,
        transform: (List<MaskedEmail>) -> List<MaskedEmail>,
    ): Boolean = synchronized(stateLock) {
        if (!guard.isCurrent(generation)) return true
        val existing = memoryCache
        if (existing == null || existing.owner != owner || existing.generation != generation) {
            return false
        }
        if (!guard.claimRecordWrite(recordKey, ticket)) return true
        val patched = transform(existing.masks.masks)
        enqueueLocked(
            masks = patched,
            owner = owner,
            now = existing.masks.cachedAt,
            generation = generation,
            cachedMasks = CachedMasks(masks = patched, cachedAt = existing.masks.cachedAt),
            masksById = patched.associateBy { it.id },
        )
        true
    }

    private fun publishAndEnqueue(
        masks: List<MaskedEmail>,
        owner: String,
        now: Instant,
        generation: Long,
        ticket: Long,
    ) {
        if (!guard.isCurrent(generation)) return
        val cachedMasks = CachedMasks(masks = masks, cachedAt = now)
        val masksById = masks.associateBy { it.id }
        synchronized(stateLock) {
            if (!guard.isCurrent(generation)) return
            if (!guard.claimWrite(ticket)) return
            enqueueLocked(
                masks = masks,
                owner = owner,
                now = now,
                generation = generation,
                cachedMasks = cachedMasks,
                masksById = masksById,
            )
        }
    }

    private fun enqueueLocked(
        masks: List<MaskedEmail>,
        owner: String,
        now: Instant,
        generation: Long,
        cachedMasks: CachedMasks,
        masksById: Map<String, MaskedEmail>,
    ) {
        val writeSeq = ++nextWriteSeq
        memoryCache = MemoryEntry(
            owner = owner,
            fileLength = UNWRITTEN_FILE_STAT,
            lastModified = UNWRITTEN_FILE_STAT,
            masks = cachedMasks,
            masksById = masksById,
            generation = generation,
            writeSeq = writeSeq,
        )
        pendingWrite = PendingWrite(
            masks = masks,
            owner = owner,
            now = now,
            generation = generation,
            writeSeq = writeSeq,
            cachedMasks = cachedMasks,
            masksById = masksById,
        )
        ensureWriterScheduledLocked()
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
                    (pendingWrite != null && pendingWrite!!.writeSeq > pending.writeSeq)
            }
            if (superseded) return

            runCatching {
                val payload = MaskedEmailSnapshotCodec.payload(pending.masks, pending.owner, pending.now)
                val encoded = MaskedEmailSnapshotCodec.encode(payload).toByteArray()
                // EncryptedFile refuses to overwrite in place, hence temp file + rename.
                val staging = stagingFile
                staging.delete()
                storage.write(staging, encoded)
                if (!guard.isCurrent(pending.generation)) {
                    staging.delete()
                    return
                }
                // Atomic replace: delete-then-rename loses the last good snapshot
                // if the process dies between the two.
                val moved = runCatching {
                    Files.move(staging.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
                }.isSuccess
                if (!moved) {
                    staging.delete()
                } else {
                    val target = file
                    val length = target.length()
                    val modified = target.lastModified()
                    synchronized(stateLock) {
                        val current = memoryCache
                        if (
                            guard.isCurrent(pending.generation) &&
                            current != null &&
                            current.generation == pending.generation &&
                            current.writeSeq == pending.writeSeq
                        ) {
                            memoryCache = MemoryEntry(
                                owner = pending.owner,
                                fileLength = length,
                                lastModified = modified,
                                masks = pending.cachedMasks,
                                masksById = pending.masksById,
                                generation = pending.generation,
                                writeSeq = pending.writeSeq,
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
    fun read(owner: String): CachedMasks? = synchronized(diskLock) {
        val (generation, entryBeforeRead) = synchronized(stateLock) {
            guard.current() to memoryCache
        }
        if (
            entryBeforeRead != null &&
            entryBeforeRead.owner == owner &&
            entryBeforeRead.generation == generation &&
            entryBeforeRead.fileLength == UNWRITTEN_FILE_STAT
        ) {
            return@synchronized entryBeforeRead.masks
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
                return@synchronized entryBeforeRead.masks
            }
            val bytes = storage.read(target)
            val snapshot = MaskedEmailSnapshotCodec.decode(String(bytes))
            if (snapshot.owner != owner) {
                return@synchronized null
            }
            val result = snapshot.masks
            val masksById = result.masks.associateBy { it.id }
            synchronized(stateLock) {
                if (guard.isCurrent(generation) && memoryCache === entryBeforeRead) {
                    memoryCache = MemoryEntry(
                        owner = owner,
                        fileLength = currentLength,
                        lastModified = currentModified,
                        masks = result,
                        masksById = masksById,
                        generation = generation,
                        writeSeq = READ_WRITE_SEQ,
                    )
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
                stagingFile.delete()
            }
        }
        jobToCancel?.cancel()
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

    private companion object {
        const val FILE_NAME = "masked_emails_cache.bin"
        const val STAGING_DIR = "cache_staging"
        const val UNWRITTEN_FILE_STAT = -1L
        const val READ_WRITE_SEQ = 0L
    }
}

internal interface EncryptedFileStorage {
    fun write(file: File, bytes: ByteArray)
    fun read(file: File): ByteArray
}

private class TinkEncryptedFileStorage(
    private val context: Context,
) : EncryptedFileStorage {

    private val masterKey: MasterKey by lazy { appMasterKey(context) }

    private fun encryptedFile(target: File): EncryptedFile {
        return EncryptedFile.Builder(
            context,
            target,
            masterKey,
            EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB,
        ).build()
    }

    override fun write(file: File, bytes: ByteArray) {
        encryptedFile(file).openFileOutput().use { out ->
            out.write(bytes)
        }
    }

    override fun read(file: File): ByteArray {
        return encryptedFile(file).openFileInput().use { it.readBytes() }
    }
}

internal class DecodedSnapshot(val owner: String?, val masks: CachedMasks)

/**
 * The on-disk layout is frozen: files written by earlier builds must read back
 * unchanged, so a field is only ever added as optional and never renamed.
 */
internal object MaskedEmailSnapshotCodec {

    private val json = Json { ignoreUnknownKeys = true }

    fun payload(masks: List<MaskedEmail>, owner: String?, now: Instant): CachedSnapshot =
        CachedSnapshot(
            cachedAtEpochMs = now.toEpochMilli(),
            owner = owner,
            masks = masks.map { it.toCached() },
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
    )
}

// `owner` is optional so a snapshot written by an older build still deserializes.
@Serializable
internal data class CachedSnapshot(
    val cachedAtEpochMs: Long,
    val owner: String? = null,
    val masks: List<CachedMask>,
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
