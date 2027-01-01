package com.fastmask.data.local

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Account-scoped encrypted store for recent mask search queries.
 *
 * Queries can reveal sensitive services or notes, so they are stored in a
 * Keystore-backed AES-256-GCM envelope and deleted on sign-out, demo entry,
 * or account switch. Any corrupt or missing-key envelope fails closed to an
 * empty list without crashing startup.
 */
@Singleton
class RecentSearchesStore internal constructor(
    private val filesDirProvider: () -> File?,
    private val crypto: AesGcmCrypto = KeystoreAesGcm,
    private val deleteFile: (File) -> Boolean = File::delete,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        filesDirProvider = { context.filesDir },
        crypto = KeystoreAesGcm,
        deleteFile = File::delete,
    )

    private val diskLock = Any()
    private val revision = MutableStateFlow(0L)

    private class MemoryEntry(
        val owner: String,
        val fileLength: Long,
        val lastModified: Long,
        val queries: List<String>,
    )

    private var memoryCache: MemoryEntry? = null

    fun recentSearches(ownerProvider: () -> String?): Flow<List<String>> = revision
        .map {
            val owner = ownerProvider() ?: return@map emptyList()
            read(owner)
        }
        .distinctUntilChanged()

    fun read(owner: String): List<String> = synchronized(diskLock) {
        readLocked(owner)
    }

    fun record(owner: String, query: String): List<String> = synchronized(diskLock) {
        val existing = readLocked(owner)
        val updated = addQuery(existing, query)
        if (updated == existing && memoryCache?.owner == owner) {
            return@synchronized updated
        }
        if (!persistLocked(owner, updated)) {
            return@synchronized existing
        }
        revision.value = revision.value + 1L
        updated
    }

    fun remove(owner: String, query: String): List<String> = synchronized(diskLock) {
        val existing = readLocked(owner)
        val updated = removeQuery(existing, query)
        if (updated == existing) {
            return@synchronized existing
        }
        if (!persistLocked(owner, updated)) {
            return@synchronized existing
        }
        revision.value = revision.value + 1L
        updated
    }

    fun clear(): Boolean = synchronized(diskLock) {
        val dir = filesDirProvider()
        if (dir == null) {
            memoryCache = null
            revision.value = revision.value + 1L
            return@synchronized true
        }
        val targetDeleted = deleteIfExists(File(dir, FILE_NAME))
        val tempDeleted = deleteIfExists(File(dir, TEMP_FILE_NAME))
        if (targetDeleted && tempDeleted) {
            memoryCache = null
            revision.value = revision.value + 1L
            true
        } else {
            false
        }
    }

    private fun deleteIfExists(file: File): Boolean = runCatching {
        if (!file.exists()) return@runCatching true
        deleteFile(file) && !file.exists()
    }.getOrDefault(false)

    private fun readLocked(owner: String): List<String> {
        val dir = filesDirProvider() ?: return emptyList()
        val target = File(dir, FILE_NAME)
        if (!target.exists()) {
            memoryCache = null
            return emptyList()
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
            return cached.queries
        }

        val decoded = runCatching {
            val rawBytes = target.readBytes()
            if (!crypto.hasEnvelopeHeader(rawBytes)) return@runCatching null
            val plaintext = crypto.decrypt(rawBytes, AAD)
            json.decodeFromString<RecentSearchesPayload>(String(plaintext, Charsets.UTF_8))
        }.getOrNull() ?: return emptyList()

        if (decoded.version != PAYLOAD_VERSION || decoded.owner != owner) {
            return emptyList()
        }

        val normalized = normalizeList(decoded.queries)
        memoryCache = MemoryEntry(
            owner = owner,
            fileLength = currentLength,
            lastModified = currentModified,
            queries = normalized,
        )
        return normalized
    }

    private fun persistLocked(owner: String, queries: List<String>): Boolean {
        val dir = filesDirProvider() ?: return false
        val target = File(dir, FILE_NAME)
        val temp = File(dir, TEMP_FILE_NAME)
        if (queries.isEmpty()) {
            val targetDeleted = deleteIfExists(target)
            val tempDeleted = deleteIfExists(temp)
            if (targetDeleted && tempDeleted) {
                memoryCache = null
                return true
            }
            return false
        }
        val written = runCatching {
            val payload = RecentSearchesPayload(
                version = PAYLOAD_VERSION,
                owner = owner,
                queries = queries,
            )
            val plaintext = json.encodeToString(RecentSearchesPayload.serializer(), payload)
                .toByteArray(Charsets.UTF_8)
            val encrypted = crypto.encrypt(plaintext, AAD)
            writeFileAtomically(target, temp, encrypted)
        }.getOrDefault(false)

        if (written) {
            memoryCache = MemoryEntry(
                owner = owner,
                fileLength = target.length(),
                lastModified = target.lastModified(),
                queries = queries,
            )
        }
        return written
    }

    @Serializable
    private data class RecentSearchesPayload(
        val version: Int = PAYLOAD_VERSION,
        val owner: String,
        val queries: List<String> = emptyList(),
    )

    internal companion object {
        const val FILE_NAME = "recent_searches.bin"
        const val TEMP_FILE_NAME = "recent_searches.bin.tmp"
        const val PAYLOAD_VERSION = 1
        const val MAX_ENTRIES = 25
        const val MAX_QUERY_LENGTH = 256
        val AAD: ByteArray = "fastmask.recent_searches.v1".toByteArray(Charsets.UTF_8)

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        internal fun noOp(): RecentSearchesStore = RecentSearchesStore(filesDirProvider = { null })

        internal fun normalizeQuery(query: String): String? =
            query.trim().take(MAX_QUERY_LENGTH).takeIf { it.isNotEmpty() }

        internal fun addQuery(existing: List<String>, query: String): List<String> {
            val normalized = normalizeQuery(query) ?: return existing
            val deduplicated = existing.filterNot { it.equals(normalized, ignoreCase = true) }
            return (listOf(normalized) + deduplicated).take(MAX_ENTRIES)
        }

        internal fun removeQuery(existing: List<String>, query: String): List<String> {
            val normalized = normalizeQuery(query) ?: return existing
            val filtered = existing.filterNot { it.equals(normalized, ignoreCase = true) }
            return if (filtered.size == existing.size) existing else filtered
        }

        internal fun normalizeList(queries: List<String>): List<String> {
            val result = ArrayList<String>(minOf(queries.size, MAX_ENTRIES))
            for (raw in queries) {
                val normalized = normalizeQuery(raw) ?: continue
                if (result.none { it.equals(normalized, ignoreCase = true) }) {
                    result.add(normalized)
                    if (result.size >= MAX_ENTRIES) break
                }
            }
            return result
        }
    }
}
