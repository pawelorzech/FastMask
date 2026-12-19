package com.fastmask.data.local

import android.content.Context
import androidx.security.crypto.EncryptedFile
import androidx.security.crypto.MasterKey
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import dagger.hilt.android.qualifiers.ApplicationContext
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
class MaskedEmailCache @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val file: File get() = File(context.filesDir, FILE_NAME)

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
        get() = File(File(context.filesDir, STAGING_DIR).apply { mkdirs() }, FILE_NAME)

    // Two writers interleaving on one EncryptedFile produce a file whose GCM tag
    // will not verify.
    private val lock = Any()

    // Without it a slow fetch re-encrypts the account's masks onto disk after
    // log-out, which `docs/privacy.md` promises removes them.
    private val guard = GenerationGuard()

    private data class MemoryEntry(
        val owner: String,
        val fileLength: Long,
        val lastModified: Long,
        val masks: CachedMasks,
        val jmapState: String?,
    )

    private var memoryCache: MemoryEntry? = null

    private val masterKey: MasterKey by lazy { appMasterKey(context) }

    private fun encryptedFile(target: File): EncryptedFile {
        return EncryptedFile.Builder(
            context,
            target,
            masterKey,
            EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB,
        ).build()
    }

    suspend fun refresh(
        owner: String,
        now: Instant = Instant.now(),
        fetch: suspend () -> Result<List<MaskedEmail>>,
    ): Result<List<MaskedEmail>> = refreshWithState(owner, now) {
        fetch().map { SyncedMasks(masks = it, jmapState = null) }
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
            .onSuccess { synced -> write(synced.masks, owner, now, generation, ticket, synced.jmapState) }
            .map { it.masks }
    }

    private fun write(
        masks: List<MaskedEmail>,
        owner: String,
        now: Instant,
        generation: Long,
        ticket: Long,
        jmapState: String?,
    ) {
        synchronized(lock) {
            if (!guard.isCurrent(generation)) return
            if (!guard.claimWrite(ticket)) return
            runCatching {
                val payload = MaskedEmailSnapshotCodec.payload(masks, owner, now, jmapState)
                // EncryptedFile refuses to overwrite in place, hence temp file + rename.
                val staging = stagingFile
                staging.delete()
                encryptedFile(staging).openFileOutput().use { out ->
                    out.write(MaskedEmailSnapshotCodec.encode(payload).toByteArray())
                }
                // Atomic replace: delete-then-rename loses the last good snapshot
                // if the process dies between the two.
                val moved = runCatching {
                    Files.move(staging.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
                }.isSuccess
                if (!moved) {
                    staging.delete()
                    memoryCache = null
                } else {
                    val target = file
                    memoryCache = MemoryEntry(
                        owner = owner,
                        fileLength = target.length(),
                        lastModified = target.lastModified(),
                        masks = MaskedEmailSnapshotCodec.decoded(payload).masks,
                        jmapState = payload.jmapState,
                    )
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

    internal fun readWithState(owner: String): CachedSnapshotState? = synchronized(lock) {
        runCatching {
            val target = file
            if (!target.exists()) {
                memoryCache = null
                return@synchronized null
            }
            val currentLength = target.length()
            val currentModified = target.lastModified()
            val cached = memoryCache
            if (
                cached != null &&
                cached.owner == owner &&
                cached.fileLength == currentLength &&
                cached.lastModified == currentModified
            ) {
                return@synchronized CachedSnapshotState(
                    masks = cached.masks,
                    jmapState = cached.jmapState,
                )
            }
            val bytes = encryptedFile(target).openFileInput().use { it.readBytes() }
            val snapshot = MaskedEmailSnapshotCodec.decode(String(bytes))
            if (snapshot.owner != owner) {
                return@synchronized null
            }
            val result = CachedSnapshotState(
                masks = snapshot.masks,
                jmapState = snapshot.jmapState,
            )
            memoryCache = MemoryEntry(
                owner = owner,
                fileLength = currentLength,
                lastModified = currentModified,
                masks = result.masks,
                jmapState = result.jmapState,
            )
            result
        }.getOrNull()
    }

    fun peekMemory(id: String): MaskedEmail? = synchronized(lock) {
        memoryCache?.masks?.masks?.find { it.id == id }
    }

    fun clear() {
        synchronized(lock) {
            guard.advance()
            memoryCache = null
            runCatching {
                file.delete()
                stagingFile.delete()
            }
        }
    }

    private companion object {
        const val FILE_NAME = "masked_emails_cache.bin"
        const val STAGING_DIR = "cache_staging"
    }
}

internal data class CachedSnapshotState(
    val masks: CachedMasks,
    val jmapState: String?,
)

internal data class SyncedMasks(
    val masks: List<MaskedEmail>,
    val jmapState: String?,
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

    fun decoded(payload: CachedSnapshot): DecodedSnapshot = DecodedSnapshot(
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
