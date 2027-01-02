package com.fastmask.data.local

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Account-scoped encrypted store for recent alias search queries.
 *
 * Persists up to [MAX_ENTRIES] deduplicated queries in a versioned JSON payload
 * encrypted with [KeystoreAesGcm] (AES-256-GCM) and written atomically.
 * Corrupt or missing-key envelopes fail closed to an empty list rather than
 * crashing startup.
 */
@Singleton
class RecentSearchesStore internal constructor(
    private val filesDirProvider: (() -> File)?,
    private val crypto: AesGcmCrypto?,
    private val deleteFile: (File) -> Boolean = { it.delete() },
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        filesDirProvider = { context.filesDir },
        crypto = KeystoreAesGcm,
    )

    private val diskLock = Any()
    private val revisions = MutableStateFlow(0L)

    private data class CachedEntry(
        val owner: String,
        val queries: List<String>,
        val fileLength: Long,
        val lastModified: Long,
    )

    private var memoryCache: CachedEntry? = null

    private fun targetFile(): File? = filesDirProvider?.invoke()?.let { File(it, FILE_NAME) }
    private fun tempFile(): File? = filesDirProvider?.invoke()?.let { File(it, TEMP_FILE_NAME) }

    fun recentSearches(ownerProvider: () -> String?): Flow<List<String>> =
        revisions
            .map {
                val owner = ownerProvider() ?: return@map emptyList()
                read(owner)
            }
            .distinctUntilChanged()

    fun read(owner: String): List<String> = synchronized(diskLock) {
        readLocked(owner)
    }

    fun record(owner: String, query: String) {
        val normalized = normalizeQuery(query) ?: return
        val file = targetFile() ?: return
        val temp = tempFile() ?: return
        val cipher = crypto ?: return

        synchronized(diskLock) {
            val existing = readLocked(owner)
            val updated = addQuery(existing, normalized)
            if (updated == existing && memoryCache?.owner == owner && file.exists()) {
                return
            }
            if (writeLocked(file, temp, cipher, owner, updated)) {
                revisions.update { it + 1L }
            }
        }
    }

    fun remove(owner: String, query: String) {
        val normalized = normalizeQuery(query) ?: return
        val file = targetFile() ?: return
        val temp = tempFile() ?: return
        val cipher = crypto ?: return

        synchronized(diskLock) {
            val existing = readLocked(owner)
            val updated = removeQuery(existing, normalized)
            if (updated == existing) return
            if (updated.isEmpty()) {
                val targetDeleted = deleteIfExists(file)
                val tempDeleted = deleteIfExists(temp)
                if (targetDeleted && tempDeleted) {
                    memoryCache = null
                    revisions.update { it + 1L }
                }
            } else if (writeLocked(file, temp, cipher, owner, updated)) {
                revisions.update { it + 1L }
            }
        }
    }

    fun clear(): Boolean {
        val file = targetFile()
        val temp = tempFile()
        return synchronized(diskLock) {
            val targetDeleted = deleteIfExists(file)
            val tempDeleted = deleteIfExists(temp)
            if (targetDeleted && tempDeleted) {
                memoryCache = null
                revisions.update { it + 1L }
                true
            } else {
                false
            }
        }
    }

    private fun deleteIfExists(file: File?): Boolean {
        if (file == null || !file.exists()) return true
        return runCatching { deleteFile(file) && !file.exists() }.getOrDefault(false)
    }

    private fun readLocked(owner: String): List<String> {
        val file = targetFile() ?: return emptyList()
        val cipher = crypto ?: return emptyList()
        if (!file.exists()) {
            memoryCache = null
            return emptyList()
        }
        val length = file.length()
        val modified = file.lastModified()
        val cached = memoryCache
        if (cached != null && cached.fileLength == length && cached.lastModified == modified) {
            return if (cached.owner == owner) cached.queries else emptyList()
        }
        return runCatching {
            val envelope = file.readBytes()
            val plaintext = cipher.decrypt(envelope, AAD).toString(Charsets.UTF_8)
            val payload = json.decodeFromString<RecentSearchesPayload>(plaintext)
            if (payload.version != PAYLOAD_VERSION) {
                memoryCache = null
                return@runCatching emptyList()
            }
            val sanitized = sanitizeQueries(payload.queries)
            memoryCache = CachedEntry(
                owner = payload.owner,
                queries = sanitized,
                fileLength = length,
                lastModified = modified,
            )
            if (payload.owner == owner) sanitized else emptyList()
        }.getOrElse {
            // CorruptEnvelopeException, KeyMissingException, or malformed JSON fail closed.
            memoryCache = null
            emptyList()
        }
    }

    private fun writeLocked(
        file: File,
        temp: File,
        cipher: AesGcmCrypto,
        owner: String,
        queries: List<String>,
    ): Boolean = runCatching {
        val payload = RecentSearchesPayload(
            version = PAYLOAD_VERSION,
            owner = owner,
            queries = queries,
        )
        val plaintext = json.encodeToString(RecentSearchesPayload.serializer(), payload)
            .toByteArray(Charsets.UTF_8)
        val encrypted = cipher.encrypt(plaintext, AAD)
        val written = writeFileAtomically(file, temp, encrypted)
        if (written) {
            memoryCache = CachedEntry(
                owner = owner,
                queries = queries,
                fileLength = file.length(),
                lastModified = file.lastModified(),
            )
        }
        written
    }.getOrDefault(false)

    @Serializable
    private data class RecentSearchesPayload(
        val version: Int = PAYLOAD_VERSION,
        val owner: String,
        val queries: List<String> = emptyList(),
    )

    companion object {
        internal const val FILE_NAME = "recent_searches.enc"
        internal const val TEMP_FILE_NAME = "recent_searches.enc.tmp"
        internal const val PAYLOAD_VERSION = 1
        internal const val MAX_ENTRIES = 25
        internal const val MAX_QUERY_LENGTH = 256
        internal val AAD: ByteArray = "fastmask.recent_searches.v1".toByteArray(Charsets.UTF_8)

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        internal fun noOp(): RecentSearchesStore = RecentSearchesStore(
            filesDirProvider = null,
            crypto = null,
        )

        internal fun normalizeQuery(raw: String): String? =
            raw.trim()
                .take(MAX_QUERY_LENGTH)
                .trim()
                .takeIf { it.isNotEmpty() }

        internal fun addQuery(existing: List<String>, rawQuery: String): List<String> {
            val normalized = normalizeQuery(rawQuery) ?: return existing
            val key = normalized.lowercase(Locale.ROOT)
            val result = ArrayList<String>(minOf(existing.size + 1, MAX_ENTRIES))
            result.add(normalized)
            for (item in existing) {
                if (result.size >= MAX_ENTRIES) break
                val clean = normalizeQuery(item) ?: continue
                if (clean.lowercase(Locale.ROOT) != key) {
                    result.add(clean)
                }
            }
            return result
        }

        internal fun removeQuery(existing: List<String>, rawQuery: String): List<String> {
            val normalized = normalizeQuery(rawQuery) ?: return existing
            val key = normalized.lowercase(Locale.ROOT)
            val updated = existing.filterNot { it.lowercase(Locale.ROOT) == key }
            return if (updated.size == existing.size) existing else updated
        }

        internal fun sanitizeQueries(queries: List<String>): List<String> {
            val seen = HashSet<String>()
            val result = ArrayList<String>(minOf(queries.size, MAX_ENTRIES))
            for (item in queries) {
                if (result.size >= MAX_ENTRIES) break
                val clean = normalizeQuery(item) ?: continue
                if (seen.add(clean.lowercase(Locale.ROOT))) {
                    result.add(clean)
                }
            }
            return result
        }
    }
}
