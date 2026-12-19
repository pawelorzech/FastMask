package com.fastmask.data.api

import com.fastmask.core.runSuspendCatching
import com.fastmask.core.sha256Hex
import com.fastmask.data.local.JmapSessionStore
import com.fastmask.data.local.NoOpJmapSessionStore
import com.fastmask.data.local.PersistedJmapSession
import com.fastmask.domain.auth.MaskedEmailScopeMissingException
import com.fastmask.domain.error.AuthRejectedException
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.error.ServerErrorException
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.UpdateMaskedEmailParams
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import retrofit2.HttpException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class JmapApi @Inject constructor(
    private val jmapService: JmapService,
    private val json: Json,
    private val sessionStore: JmapSessionStore,
) {
    internal constructor(
        jmapService: JmapService,
        json: Json,
    ) : this(jmapService, json, NoOpJmapSessionStore)

    private class CachedSession(
        val ownerHash: String,
        val apiUrl: String,
        val accountId: String,
        val fromPersistedStore: Boolean = false,
    )

    private class StaleSessionException(val original: Throwable) : Exception(original)

    @Volatile
    private var cached: CachedSession? = null
    private val sessionMutex = Mutex()
    // Serializes generation checks, in-memory/persisted session publication, and
    // `clearSession()` invalidation so an in-flight fetch can never write stale
    // metadata after sign-out clears it. Never held across network I/O.
    private val stateLock = Any()
    private var sessionGeneration = 0L

    private fun bearer(token: String) = "Bearer $token"

    private suspend inline fun <T> remote(block: suspend () -> T): Result<T> =
        runSuspendCatching(block).fold(
            onSuccess = { Result.success(it) },
            onFailure = { Result.failure(it.asDomainFailure()) },
        )

    suspend fun getSession(token: String): Result<JmapSession> = remote {
        fetchAndCacheSession(token).second
    }

    private suspend fun fetchAndCacheSession(
        token: String,
        ownerHash: String = token.sha256Hex(),
    ): Pair<CachedSession, JmapSession> {
        val gen = synchronized(stateLock) { sessionGeneration }
        val session = jmapService.getSession(FastmailEndpoints.SESSION_URL, bearer(token))
        require(FastmailEndpoints.isTrustedHttpsUrl(session.apiUrl)) {
            "Untrusted apiUrl in session response"
        }
        val accountId = MaskedEmailScope.accountId(session)
            ?: throw MaskedEmailScopeMissingException()
        val resolved = CachedSession(
            ownerHash = ownerHash,
            apiUrl = session.apiUrl,
            accountId = accountId,
            fromPersistedStore = false,
        )
        publishSession(expectedGeneration = gen, resolved = resolved, persist = true)
        return resolved to session
    }

    private fun publishSession(
        expectedGeneration: Long,
        resolved: CachedSession,
        persist: Boolean,
    ) {
        synchronized(stateLock) {
            if (sessionGeneration != expectedGeneration) return
            cached = resolved
            if (persist) {
                runCatching {
                    sessionStore.write(
                        PersistedJmapSession(
                            ownerHash = resolved.ownerHash,
                            apiUrl = resolved.apiUrl,
                            accountId = resolved.accountId,
                        )
                    )
                }
            }
        }
    }

    private fun loadPersistedSession(ownerHash: String): CachedSession? = synchronized(stateLock) {
        val persisted = runCatching { sessionStore.read() }.getOrNull() ?: return null
        if (persisted.ownerHash != ownerHash) return null
        if (persisted.accountId.isBlank() || !FastmailEndpoints.isTrustedHttpsUrl(persisted.apiUrl)) {
            runCatching { sessionStore.clear() }
            return null
        }
        CachedSession(
            ownerHash = persisted.ownerHash,
            apiUrl = persisted.apiUrl,
            accountId = persisted.accountId,
            fromPersistedStore = true,
        ).also { cached = it }
    }

    private suspend fun ensureSession(token: String): CachedSession {
        val ownerHash = token.sha256Hex()
        cached?.takeIf {
            it.ownerHash == ownerHash && FastmailEndpoints.isTrustedHttpsUrl(it.apiUrl)
        }?.let { return it }
        sessionMutex.withLock {
            cached?.takeIf {
                it.ownerHash == ownerHash && FastmailEndpoints.isTrustedHttpsUrl(it.apiUrl)
            }?.let { return it }
            loadPersistedSession(ownerHash)?.let { return it }
            return fetchAndCacheSession(token, ownerHash).first
        }
    }

    private suspend fun refreshSessionAfterStaleError(
        token: String,
        stale: CachedSession,
    ): CachedSession = sessionMutex.withLock {
        synchronized(stateLock) {
            val current = cached
            if (current != null && !current.fromPersistedStore && current.ownerHash == stale.ownerHash) {
                return current
            }
            if (cached === stale) {
                cached = null
            }
            runCatching { sessionStore.clear() }
        }
        fetchAndCacheSession(token, stale.ownerHash).first
    }

    suspend fun getMaskedEmails(token: String): Result<List<MaskedEmailDto>> = remote {
        fetchMaskedEmails(token, ids = null)
    }

    suspend fun getMaskedEmail(token: String, id: String): Result<MaskedEmailDto?> =
        remote {
            fetchMaskedEmails(token, ids = listOf(id)).firstOrNull()
        }

    private suspend fun fetchMaskedEmails(token: String, ids: List<String>?): List<MaskedEmailDto> =
        call<MaskedEmailGetResponse>(token, "MaskedEmail/get") {
            ids?.let { idList ->
                put("ids", buildJsonArray { idList.forEach { add(JsonPrimitive(it)) } })
            }
        }.list

    suspend fun createMaskedEmail(
        token: String,
        create: CreateMaskedEmailParams
    ): Result<MaskedEmailDto> = remote {
        val createObject = buildJsonObject {
            put("state", JsonPrimitive(create.state.wire))
            create.forDomain?.let { put("forDomain", JsonPrimitive(it)) }
            // Fastmail requires an empty string when the user supplied no
            // description; omitting it leaves interoperability to server defaults.
            put("description", JsonPrimitive(create.description.orEmpty()))
            create.emailPrefix?.let { put("emailPrefix", JsonPrimitive(it)) }
            create.url?.let { put("url", JsonPrimitive(it)) }
        }

        val response = call<MaskedEmailSetResponse>(token, "MaskedEmail/set") {
            put("create", buildJsonObject { put(CREATE_ID, createObject) })
        }

        response.notCreated?.get(CREATE_ID)?.let { error ->
            throw jmapSetException("Failed to create", error)
        }

        // A SetResponse only has to return server-set properties, so what the
        // request supplied may be absent (or an explicit null) and is merged back
        // from the request. `state` has a default on the DTO, so its absence has
        // to be seen on the raw entry: the default would be "pending", not what
        // was asked for.
        val entry = response.created?.get(CREATE_ID)
            ?: throw IllegalStateException("Created email not found in response")
        val created = JsonObject(entry.filterValues { it !is JsonNull })
        val dto = json.decodeFromJsonElement<MaskedEmailDto>(created)
        dto.copy(
            state = if ("state" in created) dto.state else create.state,
            forDomain = dto.forDomain ?: create.forDomain,
            description = dto.description ?: create.description.orEmpty(),
            url = dto.url ?: create.url,
        )
    }

    suspend fun updateMaskedEmail(
        token: String,
        id: String,
        params: UpdateMaskedEmailParams
    ): Result<Unit> = remote {
        val updateObject = buildJsonObject {
            params.state?.let { put("state", JsonPrimitive(it.wire)) }
            params.forDomain?.let { put("forDomain", JsonPrimitive(it)) }
            params.description?.let { put("description", JsonPrimitive(it)) }
            if (params.clearsUrl) {
                put("url", JsonNull)
            } else {
                params.urlToSet?.let { put("url", JsonPrimitive(it)) }
            }
        }

        val response = call<MaskedEmailSetResponse>(token, "MaskedEmail/set") {
            put("update", buildJsonObject { put(id, updateObject) })
        }

        response.notUpdated?.get(id)?.let { error ->
            throw jmapSetException("Failed to update", error)
        }

        if (response.updated?.containsKey(id) != true) {
            throw JmapException("Update not confirmed by server - ID not found in updated response")
        }
    }

    suspend fun deleteMaskedEmail(token: String, id: String): Result<Unit> = remote {
        val response = call<MaskedEmailSetResponse>(token, "MaskedEmail/set") {
            put("destroy", buildJsonArray { add(JsonPrimitive(id)) })
        }

        response.notDestroyed?.get(id)?.let { error ->
            throw jmapSetException("Failed to delete", error)
        }

        if (response.destroyed?.contains(id) != true) {
            throw JmapException("Delete not confirmed by server - ID not found in destroyed response")
        }
    }

    private suspend inline fun <reified T> call(
        token: String,
        method: String,
        noinline args: JsonObjectBuilder.() -> Unit,
    ): T = json.decodeFromJsonElement(callRaw(token, method, args))

    private suspend fun callRaw(
        token: String,
        method: String,
        args: JsonObjectBuilder.() -> Unit,
    ): JsonObject {
        val session = ensureSession(token)
        return try {
            executeMethodCall(token, session, method, args)
        } catch (e: StaleSessionException) {
            if (!session.fromPersistedStore) throw e.original
            val refreshed = refreshSessionAfterStaleError(token, session)
            try {
                executeMethodCall(token, refreshed, method, args)
            } catch (retryError: StaleSessionException) {
                throw retryError.original
            }
        }
    }

    private suspend fun executeMethodCall(
        token: String,
        session: CachedSession,
        method: String,
        args: JsonObjectBuilder.() -> Unit,
    ): JsonObject {
        val methodCall = buildJsonArray {
            add(JsonPrimitive(method))
            add(buildJsonObject {
                put("accountId", JsonPrimitive(session.accountId))
                args()
            })
            add(JsonPrimitive("0"))
        }

        val response = try {
            jmapService.executeMethod(
                url = session.apiUrl,
                authHeader = bearer(token),
                request = JmapRequest(
                    using = FastmailEndpoints.CAPABILITIES,
                    methodCalls = listOf(methodCall),
                ),
            )
        } catch (e: HttpException) {
            if (e.code() == 404 || e.code() == 410) {
                throw StaleSessionException(e)
            }
            throw e
        }

        val methodResponse = response.methodResponses.firstOrNull()
            ?: throw IllegalStateException("Empty response")

        val data = methodResponse[1] as? JsonObject
        if ((methodResponse[0] as? JsonPrimitive)?.content == "error") {
            val errorType = (data?.get("type") as? JsonPrimitive)?.content
            val exception = JmapException("JMAP Error: $errorType")
            if (errorType == "accountNotFound" || errorType == "unknownCapability") {
                throw StaleSessionException(exception)
            }
            throw exception
        }
        return data ?: throw IllegalStateException("Invalid response format")
    }

    fun clearSession() {
        synchronized(stateLock) {
            sessionGeneration++
            cached = null
            runCatching { sessionStore.clear() }
        }
    }

    private fun jmapSetException(operation: String, error: JmapSetError): Exception {
        val message = "$operation: ${error.type} - ${error.description}"
        return if (error.type == "rateLimit") {
            RateLimitedException(message)
        } else {
            JmapException(message)
        }
    }

    private companion object {
        const val CREATE_ID = "new1"
    }
}

class JmapException(message: String) : Exception(message)


internal fun Throwable.asDomainFailure(): Throwable = when {
    this is HttpException && (code() == 401 || code() == 403) -> AuthRejectedException(this)
    this is HttpException && code() == 429 -> RateLimitedException(cause = this)
    this is HttpException && code() in 500..599 -> ServerErrorException(this)
    else -> this
}
