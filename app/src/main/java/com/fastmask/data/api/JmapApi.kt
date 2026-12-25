package com.fastmask.data.api

import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.auth.MaskedEmailScopeMissingException
import com.fastmask.domain.error.AuthRejectedException
import com.fastmask.domain.error.InvalidRequestException
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.error.RequestRejectedException
import com.fastmask.domain.error.ServerErrorException
import com.fastmask.domain.model.BatchMutationResult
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
    private val json: Json
) {
    private class CachedSession(
        val token: String,
        val accountId: String,
        val session: JmapSession,
    ) {
        val apiUrl: String get() = session.apiUrl
        @Volatile
        var changesSupported: Boolean = true
    }

    @Volatile
    private var cached: CachedSession? = null
    private val sessionMutex = Mutex()

    private fun bearer(token: String) = "Bearer $token"

    private suspend inline fun <T> remote(block: suspend () -> T): Result<T> =
        runSuspendCatching(block).fold(
            onSuccess = { Result.success(it) },
            onFailure = { Result.failure(it.asDomainFailure()) },
        )

    suspend fun getSession(token: String): Result<JmapSession> = remote { loadSession(token).session }

    suspend fun getAccountId(token: String): Result<String> = remote { ensureSession(token).accountId }

    private suspend fun loadSession(token: String): CachedSession {
        val session = jmapService.getSession(FastmailEndpoints.SESSION_URL, bearer(token))
        if (!FastmailEndpoints.isTrustedHttpsUrl(session.apiUrl)) {
            throw InvalidRequestException("Untrusted apiUrl in session response")
        }
        val accountId = MaskedEmailScope.accountId(session)
            ?: throw MaskedEmailScopeMissingException()
        return CachedSession(token, accountId, session).also { cached = it }
    }

    private suspend fun ensureSession(token: String): CachedSession {
        cached?.takeIf { it.token == token }?.let { return it }
        sessionMutex.withLock {
            cached?.takeIf { it.token == token }?.let { return it }
            return loadSession(token)
        }
    }

    suspend fun getMaskedEmails(token: String): Result<List<MaskedEmailDto>> =
        getMaskedEmailsWithState(token).map { it.list }

    suspend fun getMaskedEmailsWithState(token: String): Result<MaskedEmailGetResponse> = remote {
        fetchMaskedEmails(token, ids = null)
    }

    suspend fun getMaskedEmail(token: String, id: String): Result<MaskedEmailDto?> =
        remote {
            fetchMaskedEmails(token, ids = listOf(id)).list.firstOrNull()
        }

    suspend fun getMaskedEmailChanges(
        token: String,
        sinceState: String,
    ): Result<MaskedEmailChangesResult> = remote {
        val session = ensureSession(token)
        if (!session.changesSupported) {
            return@remote MaskedEmailChangesResult.Unsupported
        }
        val responses = executeBatch(
            token = token,
            calls = listOf(
                JmapMethodCall(
                    method = "MaskedEmail/changes",
                    callId = CHANGES_CALL_ID,
                    args = { put("sinceState", JsonPrimitive(sinceState)) },
                ),
                JmapMethodCall(
                    method = "MaskedEmail/get",
                    callId = CREATED_GET_CALL_ID,
                    args = {
                        put("#ids", resultReference(CHANGES_CALL_ID, "MaskedEmail/changes", "/created"))
                        putProperties()
                    },
                ),
                JmapMethodCall(
                    method = "MaskedEmail/get",
                    callId = UPDATED_GET_CALL_ID,
                    args = {
                        put("#ids", resultReference(CHANGES_CALL_ID, "MaskedEmail/changes", "/updated"))
                        putProperties()
                    },
                ),
            ),
        )

        val changesResponse = responses[CHANGES_CALL_ID]
            ?: throw IllegalStateException("Missing response for call ID: $CHANGES_CALL_ID")
        if (changesResponse.name == "error") {
            val errorType = (changesResponse.data["type"] as? JsonPrimitive)?.content
            when (errorType) {
                ERROR_CANNOT_CALCULATE_CHANGES -> return@remote MaskedEmailChangesResult.CannotCalculateChanges
                ERROR_UNKNOWN_METHOD -> {
                    session.changesSupported = false
                    return@remote MaskedEmailChangesResult.Unsupported
                }
            }
            throw JmapException("JMAP Error: $errorType", errorType)
        }

        val changes = json.decodeFromJsonElement<MaskedEmailChangesResponse>(changesResponse.data)
        val created = responses.decodeCall<MaskedEmailGetResponse>(CREATED_GET_CALL_ID).list
        val updated = responses.decodeCall<MaskedEmailGetResponse>(UPDATED_GET_CALL_ID).list

        MaskedEmailChangesResult.Delta(
            changes = changes,
            created = created,
            updated = updated,
        )
    }

    private suspend fun fetchMaskedEmails(token: String, ids: List<String>?): MaskedEmailGetResponse =
        call<MaskedEmailGetResponse>(token, "MaskedEmail/get") {
            ids?.let { idList ->
                put("ids", buildJsonArray { idList.forEach { add(JsonPrimitive(it)) } })
            }
            putProperties()
        }

    private fun JsonObjectBuilder.putProperties() {
        put("properties", buildJsonArray {
            MASKED_EMAIL_GET_PROPERTIES.forEach { add(JsonPrimitive(it)) }
        })
    }

    private fun resultReference(resultOf: String, name: String, path: String): JsonObject =
        buildJsonObject {
            put("resultOf", JsonPrimitive(resultOf))
            put("name", JsonPrimitive(name))
            put("path", JsonPrimitive(path))
        }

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
    ): Result<MaskedEmailDto?> = remote {
        val updateObject = params.toUpdateJson()

        val responses = executeBatch(
            token = token,
            calls = listOf(
                JmapMethodCall(method = "MaskedEmail/set", callId = SET_CALL_ID) {
                    put("update", buildJsonObject { put(id, updateObject) })
                },
                JmapMethodCall(method = "MaskedEmail/get", callId = GET_CALL_ID) {
                    put("ids", buildJsonArray { add(JsonPrimitive(id)) })
                    putProperties()
                },
            ),
        )

        val setResponse = responses.decodeCall<MaskedEmailSetResponse>(SET_CALL_ID)

        setResponse.notUpdated?.get(id)?.let { error ->
            throw jmapSetException("Failed to update", error)
        }

        if (setResponse.updated?.containsKey(id) != true) {
            throw JmapException("Update not confirmed by server - ID not found in updated response")
        }

        // MaskedEmail/set is confirmed. If the batched MaskedEmail/get failed, was omitted,
        // or did not include the id, degrade safely to null without losing the confirmed mutation.
        val getResponse = responses[GET_CALL_ID] ?: return@remote null
        if (getResponse.name == "error") {
            return@remote null
        }
        runCatching {
            json.decodeFromJsonElement<MaskedEmailGetResponse>(getResponse.data).list.firstOrNull { it.id == id }
        }.getOrNull()
    }

    suspend fun updateMaskedEmails(
        token: String,
        updates: Map<String, UpdateMaskedEmailParams>,
        chunkSize: Int = BATCH_UPDATE_CHUNK_SIZE,
    ): Result<BatchMutationResult> {
        require(chunkSize > 0) { "chunkSize must be positive" }
        if (updates.isEmpty()) {
            return Result.success(BatchMutationResult(emptySet(), emptySet()))
        }
        return remote {
            val succeededIds = LinkedHashSet<String>()
            val failedIds = LinkedHashSet<String>()
            val chunks = updates.entries.chunked(chunkSize)

            for (chunkIndex in chunks.indices) {
                val chunk = chunks[chunkIndex]
                val responseResult = runSuspendCatching {
                    call<MaskedEmailSetResponse>(token, "MaskedEmail/set") {
                        put("update", buildJsonObject {
                            chunk.forEach { (id, params) -> put(id, params.toUpdateJson()) }
                        })
                    }
                }
                val response = responseResult.getOrElse { error ->
                    if (succeededIds.isEmpty()) throw error
                    for (remainingIndex in chunkIndex until chunks.size) {
                        chunks[remainingIndex].forEach { (id, _) -> failedIds += id }
                    }
                    return@remote BatchMutationResult(succeededIds = succeededIds, failedIds = failedIds)
                }

                val chunkUpdated = response.updated.orEmpty()
                val chunkNotUpdated = response.notUpdated.orEmpty()
                val rateLimitError = chunkNotUpdated.values.firstOrNull { it.type == "rateLimit" }

                for ((id, _) in chunk) {
                    when {
                        id in chunkNotUpdated -> failedIds += id
                        id in chunkUpdated -> succeededIds += id
                        else -> failedIds += id
                    }
                }

                if (rateLimitError != null) {
                    if (succeededIds.isEmpty()) {
                        throw jmapSetException("Failed to update", rateLimitError)
                    }
                    for (remainingIndex in (chunkIndex + 1) until chunks.size) {
                        chunks[remainingIndex].forEach { (id, _) -> failedIds += id }
                    }
                    return@remote BatchMutationResult(succeededIds = succeededIds, failedIds = failedIds)
                }
            }

            BatchMutationResult(succeededIds = succeededIds, failedIds = failedIds)
        }
    }

    private fun UpdateMaskedEmailParams.toUpdateJson(): JsonObject = buildJsonObject {
        state?.let { put("state", JsonPrimitive(it.wire)) }
        forDomain?.let { put("forDomain", JsonPrimitive(it)) }
        description?.let { put("description", JsonPrimitive(it)) }
        if (clearsUrl) {
            put("url", JsonNull)
        } else {
            urlToSet?.let { put("url", JsonPrimitive(it)) }
        }
    }

    suspend fun deleteMaskedEmail(
        token: String,
        id: String,
        beforeRemoteCall: (suspend () -> Unit)? = null,
    ): Result<Unit> = remote {
        beforeRemoteCall?.invoke()
        val responseResult = runSuspendCatching {
            call<MaskedEmailSetResponse>(token, "MaskedEmail/set") {
                put("destroy", buildJsonArray { add(JsonPrimitive(id)) })
            }
        }
        val response = responseResult.getOrElse { error ->
            if (isAmbiguousOutcomeFailure(error)) {
                beforeRemoteCall?.invoke()
                val reconciled = reconcileDestroyedChunk(token, listOf(id))
                if (reconciled != null && id in reconciled.first) {
                    return@remote
                }
            }
            throw error
        }

        response.notDestroyed?.get(id)?.let { error ->
            throw jmapSetException("Failed to delete", error)
        }

        if (response.destroyed?.contains(id) != true) {
            throw JmapException("Delete not confirmed by server - ID not found in destroyed response")
        }
    }

    suspend fun deleteMaskedEmails(
        token: String,
        ids: Collection<String>,
        chunkSize: Int = BATCH_UPDATE_CHUNK_SIZE,
        beforeRemoteCall: (suspend () -> Unit)? = null,
    ): Result<BatchMutationResult> {
        require(chunkSize > 0) { "chunkSize must be positive" }
        val uniqueIds = ids.toCollection(LinkedHashSet())
        if (uniqueIds.isEmpty()) {
            return Result.success(BatchMutationResult(emptySet(), emptySet()))
        }
        return remote {
            val succeededIds = LinkedHashSet<String>()
            val failedIds = LinkedHashSet<String>()
            val unknownIds = LinkedHashSet<String>()
            val chunks = uniqueIds.chunked(chunkSize)

            for (chunkIndex in chunks.indices) {
                beforeRemoteCall?.invoke()
                val chunk = chunks[chunkIndex]
                val responseResult = runSuspendCatching {
                    call<MaskedEmailSetResponse>(token, "MaskedEmail/set") {
                        put("destroy", buildJsonArray {
                            chunk.forEach { id -> add(JsonPrimitive(id)) }
                        })
                    }
                }
                val response = responseResult.getOrElse { error ->
                    if (isAmbiguousOutcomeFailure(error)) {
                        beforeRemoteCall?.invoke()
                        val reconciled = reconcileDestroyedChunk(token, chunk)
                        if (reconciled != null) {
                            succeededIds.addAll(reconciled.first)
                            failedIds.addAll(reconciled.second)
                            for (remainingIndex in (chunkIndex + 1) until chunks.size) {
                                failedIds.addAll(chunks[remainingIndex])
                            }
                            if (succeededIds.isEmpty()) throw error
                            return@remote BatchMutationResult(
                                succeededIds = succeededIds,
                                failedIds = failedIds,
                            )
                        }
                        unknownIds.addAll(chunk)
                        for (remainingIndex in (chunkIndex + 1) until chunks.size) {
                            failedIds.addAll(chunks[remainingIndex])
                        }
                        return@remote BatchMutationResult(
                            succeededIds = succeededIds,
                            failedIds = failedIds,
                            unknownIds = unknownIds,
                        )
                    }
                    if (succeededIds.isEmpty()) throw error
                    for (remainingIndex in chunkIndex until chunks.size) {
                        failedIds.addAll(chunks[remainingIndex])
                    }
                    return@remote BatchMutationResult(succeededIds = succeededIds, failedIds = failedIds)
                }

                val chunkDestroyed = response.destroyed.orEmpty().toSet()
                val chunkNotDestroyed = response.notDestroyed.orEmpty()
                val rateLimitError = chunkNotDestroyed.values.firstOrNull { it.type == "rateLimit" }

                for (id in chunk) {
                    when {
                        id in chunkNotDestroyed -> failedIds += id
                        id in chunkDestroyed -> succeededIds += id
                        else -> failedIds += id
                    }
                }

                if (rateLimitError != null) {
                    if (succeededIds.isEmpty()) {
                        throw jmapSetException("Failed to delete", rateLimitError)
                    }
                    for (remainingIndex in (chunkIndex + 1) until chunks.size) {
                        failedIds.addAll(chunks[remainingIndex])
                    }
                    return@remote BatchMutationResult(succeededIds = succeededIds, failedIds = failedIds)
                }
            }

            BatchMutationResult(succeededIds = succeededIds, failedIds = failedIds)
        }
    }

    private fun isAmbiguousOutcomeFailure(error: Throwable): Boolean = when {
        error is java.io.IOException -> true
        error is ServerErrorException -> true
        error is HttpException && error.code() in 500..599 -> true
        else -> false
    }

    private suspend fun reconcileDestroyedChunk(
        token: String,
        chunk: List<String>,
    ): Pair<Set<String>, Set<String>>? = runSuspendCatching {
        val response = fetchMaskedEmails(token, ids = chunk)
        val remainingIds = response.list.mapTo(HashSet(response.list.size)) { it.id }
        val confirmedDestroyed = LinkedHashSet<String>()
        val confirmedPresent = LinkedHashSet<String>()
        for (id in chunk) {
            if (id in remainingIds) {
                confirmedPresent += id
            } else {
                confirmedDestroyed += id
            }
        }
        confirmedDestroyed to confirmedPresent
    }.getOrNull()

    private suspend inline fun <reified T> call(
        token: String,
        method: String,
        noinline args: JsonObjectBuilder.() -> Unit,
    ): T = executeBatch(
        token = token,
        calls = listOf(JmapMethodCall(method = method, callId = SINGLE_CALL_ID, args = args)),
    ).decodeCall(SINGLE_CALL_ID)

    private suspend fun executeBatch(
        token: String,
        calls: List<JmapMethodCall>,
    ): Map<String, JmapMethodResponse> {
        val session = ensureSession(token)

        val methodCalls = calls.map { call ->
            buildJsonArray {
                add(JsonPrimitive(call.method))
                add(buildJsonObject {
                    put("accountId", JsonPrimitive(session.accountId))
                    call.args(this)
                })
                add(JsonPrimitive(call.callId))
            }
        }

        val response = jmapService.executeMethod(
            url = session.apiUrl,
            authHeader = bearer(token),
            request = JmapRequest(
                using = FastmailEndpoints.CAPABILITIES,
                methodCalls = methodCalls,
            ),
        )

        if (response.methodResponses.isEmpty()) {
            throw IllegalStateException("Empty response")
        }

        val byCallId = LinkedHashMap<String, JmapMethodResponse>(response.methodResponses.size)
        for (entry in response.methodResponses) {
            val name = (entry.getOrNull(0) as? JsonPrimitive)?.content
                ?: throw IllegalStateException("Invalid response format")
            val data = entry.getOrNull(1) as? JsonObject
                ?: throw IllegalStateException("Invalid response format")
            val callId = (entry.getOrNull(2) as? JsonPrimitive)?.content
                ?: throw IllegalStateException("Invalid response format")
            byCallId[callId] = JmapMethodResponse(name = name, data = data, callId = callId)
        }
        return byCallId
    }

    private inline fun <reified T> Map<String, JmapMethodResponse>.decodeCall(callId: String): T {
        val response = this[callId]
            ?: throw IllegalStateException("Missing response for call ID: $callId")
        if (response.name == "error") {
            val errorType = (response.data["type"] as? JsonPrimitive)?.content
            throw JmapException("JMAP Error: $errorType", errorType)
        }
        return json.decodeFromJsonElement(response.data)
    }

    private class JmapMethodCall(
        val method: String,
        val callId: String,
        val args: JsonObjectBuilder.() -> Unit,
    )

    private class JmapMethodResponse(
        val name: String,
        val data: JsonObject,
        val callId: String,
    )

    fun clearSession() {
        cached = null
    }

    private fun jmapSetException(operation: String, error: JmapSetError): Exception {
        val message = "$operation: ${error.type} - ${error.description}"
        return if (error.type == "rateLimit") {
            RateLimitedException(message)
        } else {
            JmapException(message, error.type)
        }
    }

    internal companion object {
        const val CREATE_ID = "new1"
        const val BATCH_UPDATE_CHUNK_SIZE = 50
        const val SINGLE_CALL_ID = "0"
        const val SET_CALL_ID = "0"
        const val GET_CALL_ID = "1"
        const val CHANGES_CALL_ID = "c0"
        const val CREATED_GET_CALL_ID = "c1"
        const val UPDATED_GET_CALL_ID = "c2"
        const val ERROR_CANNOT_CALCULATE_CHANGES = "cannotCalculateChanges"
        const val ERROR_UNKNOWN_METHOD = "unknownMethod"

        val MASKED_EMAIL_GET_PROPERTIES = listOf(
            "id",
            "email",
            "state",
            "forDomain",
            "description",
            "createdBy",
            "url",
            "createdAt",
            "lastMessageAt",
        )
    }
}

sealed interface MaskedEmailChangesResult {
    data class Delta(
        val changes: MaskedEmailChangesResponse,
        val created: List<MaskedEmailDto>,
        val updated: List<MaskedEmailDto>,
    ) : MaskedEmailChangesResult

    data object CannotCalculateChanges : MaskedEmailChangesResult

    data object Unsupported : MaskedEmailChangesResult
}

class JmapException(message: String, val errorType: String? = null) : RequestRejectedException(message)


internal fun Throwable.asDomainFailure(): Throwable = when {
    this is HttpException && (code() == 401 || code() == 403) -> AuthRejectedException(this)
    this is HttpException && code() == 429 -> RateLimitedException(cause = this)
    this is HttpException && code() in 500..599 -> ServerErrorException(this)
    else -> this
}
