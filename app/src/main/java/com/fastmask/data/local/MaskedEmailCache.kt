package com.fastmask.data.local

import android.content.Context
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import dagger.hilt.android.qualifiers.ApplicationContext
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
 * with a Keystore-backed key and dropped on sign-out.
 */
@Singleton
class MaskedEmailCache internal constructor(
    private val filesDir: File,
    private val crypto: AesGcmCrypto,
    private val legacyReader: LegacyCacheReader,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        filesDir = context.filesDir,
        crypto = KeystoreAesGcm,
        legacyReader = LegacyEncryptedFileCacheReader(context),
    )

    private val file: File get() = File(filesDir, FILE_NAME)
    private val tempFile: File get() = File(filesDir, TEMP_FILE_NAME)
    private val legacyStagingDir: File get() = File(filesDir, LEGACY_STAGING_DIR)

    // Serializes disk reads/writes and keeps memoryCache consistent with disk.
    private val lock = Any()

    // Without it a slow fetch re-encrypts the account's masks onto disk after
    // log-out, which `docs/privacy.md` promises removes them.
    private val guard = GenerationGuard()

    private data class MemoryEntry(
        val owner: String,
        val fileLength: Long,
        val lastModified: Long,
        val masks: CachedMasks,
    )

    private var memoryCache: MemoryEntry? = null

    suspend fun refresh(
        owner: String,
        now: Instant = Instant.now(),
        fetch: suspend () -> Result<List<MaskedEmail>>,
    ): Result<List<MaskedEmail>> {
        val generation = guard.current()
        val ticket = guard.nextTicket()
        return fetch().onSuccess { write(it, owner, now, generation, ticket) }
    }

    private fun write(
        masks: List<MaskedEmail>,
        owner: String,
        now: Instant,
        generation: Long,
        ticket: Long,
    ) {
        synchronized(lock) {
            if (!guard.isCurrent(generation)) return
            if (!guard.claimWrite(ticket)) return
            runCatching {
                val payload = MaskedEmailSnapshotCodec.payload(masks, owner, now)
                val plaintext = MaskedEmailSnapshotCodec.encode(payload).toByteArray(Charsets.UTF_8)
                val encrypted = crypto.encrypt(plaintext, AAD)
                // Atomic replace via sibling temp file: purpose-label AAD does not
                // depend on the file name, so no staging directory is needed.
                val moved = writeFileAtomically(file, tempFile, encrypted)
                if (!moved) {
                    memoryCache = null
                } else {
                    runCatching { legacyStagingDir.deleteRecursively() }
                    val target = file
                    memoryCache = MemoryEntry(
                        owner = owner,
                        fileLength = target.length(),
                        lastModified = target.lastModified(),
                        masks = MaskedEmailSnapshotCodec.decoded(payload).masks,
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
    fun read(owner: String): CachedMasks? = synchronized(lock) {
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
                return@synchronized cached.masks
            }

            val rawBytes = target.readBytes()
            if (crypto.hasEnvelopeHeader(rawBytes)) {
                val bytes = crypto.decrypt(rawBytes, AAD)
                val snapshot = MaskedEmailSnapshotCodec.decode(String(bytes, Charsets.UTF_8))
                if (snapshot.owner != owner) {
                    return@synchronized null
                }
                val result = snapshot.masks
                memoryCache = MemoryEntry(
                    owner = owner,
                    fileLength = currentLength,
                    lastModified = currentModified,
                    masks = result,
                )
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
                memoryCache = null
                return@synchronized null
            }

            val migrated = runCatching {
                val encrypted = crypto.encrypt(legacyBytes, AAD)
                if (!writeFileAtomically(target, tempFile, encrypted)) return@runCatching false
                val verified = crypto.decrypt(target.readBytes(), AAD)
                verified.contentEquals(legacyBytes)
            }.getOrDefault(false)

            val result = snapshot.masks
            if (migrated) {
                runCatching { legacyStagingDir.deleteRecursively() }
                memoryCache = MemoryEntry(
                    owner = owner,
                    fileLength = target.length(),
                    lastModified = target.lastModified(),
                    masks = result,
                )
            } else {
                memoryCache = null
            }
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
                tempFile.delete()
                legacyStagingDir.deleteRecursively()
            }
        }
    }

    internal companion object {
        const val FILE_NAME = "masked_emails_cache.bin"
        const val TEMP_FILE_NAME = "masked_emails_cache.bin.tmp"
        const val LEGACY_STAGING_DIR = "cache_staging"
        private val AAD = "com.fastmask.masked_email_cache.v1".toByteArray(Charsets.UTF_8)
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

    fun decoded(payload: CachedSnapshot): DecodedSnapshot = DecodedSnapshot(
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
