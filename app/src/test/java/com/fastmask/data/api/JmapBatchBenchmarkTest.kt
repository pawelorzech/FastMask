@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.fastmask.data.api

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fastmask.data.local.CachedSnapshotState
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.SyncedMasks
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.repository.MaskedEmailRepositoryImpl
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.ui.detail.MaskedEmailDetailEvent
import com.fastmask.ui.detail.MaskedEmailDetailViewModel
import com.fastmask.ui.list.MaskedEmailListViewModel
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.time.Instant

/**
 * Before-and-after benchmark and end-to-end regression test using a real Retrofit + OkHttp +
 * kotlinx.serialization pipeline backed by an in-process mock JMAP server holding 200 masks.
 *
 * Compares:
 *  - Baseline ("before"): 3 sequential HTTP POSTs per detail save + list update
 *    (`MaskedEmail/set`, `MaskedEmail/get(ids=[id])`, `MaskedEmail/get(ids=null)`).
 *  - Optimized ("after"): 1 batched HTTP POST (`MaskedEmail/set` + `MaskedEmail/get(ids=[id])`)
 *    plus typed `MaskedEmailChange.Upserted` delta patching on `MaskedEmailListViewModel`.
 */
class JmapBatchBenchmarkTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    private data class Metrics(
        var postCount: Int = 0,
        var totalPayloadBytes: Long = 0L,
        var wallClockMs: Long = 0L,
    )

    private class MockJmapServerInterceptor(
        private val json: Json,
        maskCount: Int = 200,
        private val simulatedRttMs: Long = 10L,
    ) : Interceptor {

        private val masks = LinkedHashMap<String, MaskedEmailDto>().apply {
            val base = Instant.parse("2026-01-01T00:00:00Z")
            for (i in 1..maskCount) {
                val id = "mask-$i"
                put(
                    id,
                    MaskedEmailDto(
                        id = id,
                        email = "alias.$i@fastmail.com",
                        state = EmailState.ENABLED,
                        forDomain = "https://service$i.example.com",
                        description = "Account mask number $i for service$i.example.com",
                        createdBy = "FastMask",
                        url = "https://service$i.example.com/settings/account/$i",
                        emailPrefix = "alias.$i",
                        createdAt = base.plusSeconds(i * 60L).toString(),
                        lastMessageAt = base.plusSeconds(i * 120L).toString(),
                    ),
                )
            }
        }

        val metrics = Metrics()

        fun resetMetrics() {
            metrics.postCount = 0
            metrics.totalPayloadBytes = 0L
            metrics.wallClockMs = 0L
        }

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            if (request.method == "GET") {
                val sessionBody = """
                    {
                      "apiUrl": "https://api.fastmail.com/jmap/api/",
                      "primaryAccounts": {
                        "https://www.fastmail.com/dev/maskedemail": "acc-200"
                      },
                      "accounts": {}
                    }
                """.trimIndent()
                return jsonResponse(request, sessionBody)
            }

            if (simulatedRttMs > 0) {
                Thread.sleep(simulatedRttMs)
            }

            val reqBuf = Buffer()
            request.body?.writeTo(reqBuf)
            val reqBytes = reqBuf.readByteArray()
            val jmapReq = json.decodeFromString(JmapRequest.serializer(), String(reqBytes))

            val methodResponses = jmapReq.methodCalls.map { call ->
                val method = call[0].jsonPrimitive.content
                val args = call[1].jsonObject
                val callId = call[2].jsonPrimitive.content
                when (method) {
                    "MaskedEmail/set" -> handleSet(args, callId)
                    "MaskedEmail/get" -> handleGet(args, callId)
                    else -> error("Unexpected JMAP method: $method")
                }
            }

            val respJson = json.encodeToString(
                JmapResponse.serializer(),
                JmapResponse(methodResponses = methodResponses),
            )
            val respBytes = respJson.toByteArray()

            metrics.postCount++
            metrics.totalPayloadBytes += reqBytes.size + respBytes.size

            return jsonResponse(request, respJson)
        }

        private fun handleSet(args: JsonObject, callId: String): JsonArray {
            val updates = args["update"]?.jsonObject.orEmpty()
            val updatedIds = mutableListOf<String>()
            for ((id, patchEl) in updates) {
                val patch = patchEl.jsonObject
                val current = masks[id] ?: continue
                val next = current.copy(
                    state = patch["state"]?.jsonPrimitive?.content?.let { wire ->
                        EmailState.entries.first { it.wire == wire }
                    } ?: current.state,
                    forDomain = patch["forDomain"]?.jsonPrimitive?.content ?: current.forDomain,
                    description = patch["description"]?.jsonPrimitive?.content ?: current.description,
                    url = when (val urlEl = patch["url"]) {
                        null -> current.url
                        is JsonNull -> null
                        else -> urlEl.jsonPrimitive.content
                    },
                )
                masks[id] = next
                updatedIds += id
            }
            val payload = buildJsonObject {
                put("accountId", "acc-200")
                putJsonObject("updated") {
                    updatedIds.forEach { put(it, JsonNull) }
                }
            }
            return buildJsonArray {
                add(JsonPrimitive("MaskedEmail/set"))
                add(payload)
                add(JsonPrimitive(callId))
            }
        }

        private fun handleGet(args: JsonObject, callId: String): JsonArray {
            val requestedIds = args["ids"]?.jsonArray?.map { it.jsonPrimitive.content }
            val resultMasks = if (requestedIds == null) {
                masks.values.toList()
            } else {
                requestedIds.mapNotNull { masks[it] }
            }
            val payload = buildJsonObject {
                put("accountId", "acc-200")
                put("state", "s-200")
                put("list", buildJsonArray {
                    resultMasks.forEach { dto ->
                        add(json.encodeToJsonElement(MaskedEmailDto.serializer(), dto))
                    }
                })
            }
            return buildJsonArray {
                add(JsonPrimitive("MaskedEmail/get"))
                add(payload)
                add(JsonPrimitive(callId))
            }
        }

        private fun jsonResponse(request: okhttp3.Request, body: String): Response =
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
    }

    private fun buildClientAndService(interceptor: MockJmapServerInterceptor): Pair<OkHttpClient, JmapService> {
        val client = OkHttpClient.Builder()
            .addInterceptor(interceptor)
            .build()
        val service = Retrofit.Builder()
            .baseUrl("https://api.fastmail.com/")
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(JmapService::class.java)
        return client to service
    }

    @Test
    fun `batched set+get with typed delta reduces 200-mask detail save + list update from 3 requests to 1`() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val interceptor = MockJmapServerInterceptor(json = json, maskCount = 200, simulatedRttMs = 15L)
        val (client, service) = buildClientAndService(interceptor)
        val api = JmapApi(service, json)
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val viewModels = mutableListOf<ViewModel>()

        try {
            // Warm session so both before & after measure only mutation traffic.
            api.getSession("tok").getOrThrow()

            // --- BEFORE (legacy flow: 3 sequential HTTP POSTs) -----------------
            // 1. MaskedEmail/set
            // 2. MaskedEmail/get(ids=[targetId]) on detail screen
            // 3. MaskedEmail/get(ids=null) downloading all 200 masks on list screen
            interceptor.resetMetrics()
            val beforeStart = System.nanoTime()
            service.executeMethod(
                url = "https://api.fastmail.com/jmap/api/",
                authHeader = "Bearer tok",
                request = JmapRequest(
                    using = FastmailEndpoints.CAPABILITIES,
                    methodCalls = listOf(
                        buildJsonArray {
                            add(JsonPrimitive("MaskedEmail/set"))
                            add(buildJsonObject {
                                put("accountId", "acc-200")
                                putJsonObject("update") {
                                    putJsonObject("mask-42") { put("description", "Before edit") }
                                }
                            })
                            add(JsonPrimitive("0"))
                        }
                    ),
                ),
            )
            api.getMaskedEmail("tok", "mask-42").getOrThrow()
            api.getMaskedEmails("tok").getOrThrow()
            val beforeMs = (System.nanoTime() - beforeStart) / 1_000_000L
            val beforePosts = interceptor.metrics.postCount
            val beforeBytes = interceptor.metrics.totalPayloadBytes

            // --- AFTER (batched JMAP set+get + typed delta in ViewModels) -------
            val tokenStorage = mockk<TokenStorage> { every { getToken() } returns "tok" }
            val cache = mockk<MaskedEmailCache>(relaxed = true)
            coEvery { cache.refreshWithState(any(), any(), any()) } coAnswers {
                thirdArg<suspend (CachedSnapshotState?) -> Result<SyncedMasks>>().invoke(null).map { it.masks }
            }
            val reviewTrigger = object : com.fastmask.domain.review.ReviewTrigger {
                override suspend fun onMaskCreated() = Unit
            }
            val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
            val repo = MaskedEmailRepositoryImpl(api, tokenStorage, cache, Dispatchers.IO, appScope, reviewTrigger, sessionRepo)

            val pinnedRepo = FakePinnedMasksRepository()
            val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository()
            val listVm = MaskedEmailListViewModel(
                maskedEmailRepository = repo,
                sessionRepository = sessionRepo,
                maskSortSetting = FakeMaskSortSetting(),
                pinnedMasksRepository = pinnedRepo,
                watchedMasksRepository = watchedRepo,
                swipeActionSetting = FakeSwipeActionSetting(),
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = Dispatchers.Default,
            ).also { viewModels += it }
            val detailVm = MaskedEmailDetailViewModel(
                savedStateHandle = SavedStateHandle(mapOf("emailId" to "mask-42")),
                maskedEmailRepository = repo,
                pinnedMasksRepository = pinnedRepo,
                watchedMasksRepository = watchedRepo,
                watchSettings = com.fastmask.testutil.FakeWatchSettings(),
                confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(),
                sessionRepository = sessionRepo,
                notificationPromptSetting = com.fastmask.testutil.FakeNotificationPromptSetting(),
                notificationStatusProvider = com.fastmask.testutil.FakeNotificationStatusProvider(),
            ).also { viewModels += it }

            withTimeout(5_000L) {
                listVm.uiState.first { it.emails.size == 200 }
                detailVm.uiState.first { it.email?.id == "mask-42" }
            }

            // Measure only the detail save + list update.
            interceptor.resetMetrics()
            val afterStart = System.nanoTime()
            detailVm.onDescriptionChange("After batched edit")
            detailVm.saveChanges()
            val event = withTimeout(5_000L) {
                val updatedEvent = detailVm.events.first()
                listVm.uiState.first { state ->
                    state.emails.first { it.id == "mask-42" }.description == "After batched edit"
                }
                updatedEvent
            }
            val afterMs = (System.nanoTime() - afterStart) / 1_000_000L
            val afterPosts = interceptor.metrics.postCount
            val afterBytes = interceptor.metrics.totalPayloadBytes

            println(
                "JmapBatchBenchmark (200 masks): " +
                    "BEFORE=[posts=$beforePosts, bytes=$beforeBytes, wallMs=$beforeMs] " +
                    "AFTER=[posts=$afterPosts, bytes=$afterBytes, wallMs=$afterMs]"
            )

            // Verify exact functional outcome on both screens.
            assertEquals("After batched edit", detailVm.uiState.value.email?.description)
            assertEquals(false, detailVm.uiState.value.hasChanges)
            assertEquals(MaskedEmailDetailEvent.Updated, event)
            assertEquals(
                "After batched edit",
                listVm.uiState.value.emails.first { it.id == "mask-42" }.description,
            )

            // Verify benchmark improvements.
            assertEquals("baseline should perform 3 sequential HTTP POSTs", 3, beforePosts)
            assertEquals("optimized flow must perform exactly 1 batched HTTP POST", 1, afterPosts)
            assertTrue(
                "payload bytes must drop significantly (before=$beforeBytes, after=$afterBytes)",
                afterBytes * 10 < beforeBytes,
            )
            assertTrue(
                "wall-clock latency must drop measurably (before=${beforeMs}ms, after=${afterMs}ms)",
                afterMs < beforeMs,
            )
        } finally {
            // As when the screens close. Work left on Dispatchers.Default would resume on Main after
            // resetMain() and fail whichever test runs next.
            viewModels.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() }
            appScope.cancel()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
            Dispatchers.resetMain()
        }
    }
}
