package com.fastmask.data.api

import com.fastmask.core.sha256Hex
import com.fastmask.data.local.JmapSessionStore
import com.fastmask.data.local.PersistedJmapSession
import com.fastmask.domain.auth.MaskedEmailScopeMissingException
import com.fastmask.domain.error.AuthRejectedException
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.error.ServerErrorException
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.testutil.rawHttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [JmapApi]: session apiUrl validation (token must never be sent to a
 * non-Fastmail host) and defensive parsing of JMAP set/get responses.
 */
class JmapApiTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }

    private class FakeJmapService(
        var session: JmapSession? = null,
        var response: JmapResponse? = null,
        var sessionFailure: Throwable? = null,
        var executeFailure: Throwable? = null,
        var onGetSession: (suspend () -> Unit)? = null,
        var onExecute: (suspend (Int, String, JmapRequest) -> JmapResponse?)? = null,
    ) : JmapService {
        var lastMethodUrl: String? = null
        var executeCount = 0
        var sessionFetches = 0
        var lastRequest: JmapRequest? = null
        var lastAuthHeader: String? = null

        override suspend fun getSession(url: String, authHeader: String): JmapSession {
            sessionFetches++
            onGetSession?.invoke()
            return sessionFailure?.let { throw it } ?: session ?: error("no session configured")
        }

        override suspend fun executeMethod(
            url: String,
            authHeader: String,
            request: JmapRequest
        ): JmapResponse {
            executeCount++
            lastMethodUrl = url
            lastRequest = request
            lastAuthHeader = authHeader
            onExecute?.invoke(executeCount, url, request)?.let { return it }
            executeFailure?.let { throw it }
            return response ?: error("no response configured")
        }
    }

    private class FakeJmapSessionStore(
        @Volatile var stored: PersistedJmapSession? = null,
        var onWrite: (() -> Unit)? = null,
        var onClear: (() -> Unit)? = null,
    ) : JmapSessionStore {
        @Volatile var clearCalls = 0
        @Volatile var writeCalls = 0
        override fun read(): PersistedJmapSession? = stored
        override fun write(session: PersistedJmapSession) {
            onWrite?.invoke()
            writeCalls++
            stored = session
        }
        override fun clear() {
            onClear?.invoke()
            clearCalls++
            stored = null
        }
    }

    private fun session(
        apiUrl: String,
        primaryAccounts: Map<String, String> =
            mapOf(FastmailEndpoints.MASKED_EMAIL_CAPABILITY to "acc-1"),
        accounts: Map<String, JmapAccount> = emptyMap(),
    ) = JmapSession(
        apiUrl = apiUrl,
        primaryAccounts = primaryAccounts,
        accounts = accounts,
    )

    private fun methodResponse(name: String, payload: JsonObject): JmapResponse =
        JmapResponse(
            methodResponses = listOf(
                buildJsonArray {
                    add(JsonPrimitive(name))
                    add(payload)
                    add(JsonPrimitive("0"))
                }
            )
        )

    // --- apiUrl validation -------------------------------------------------

    @Test
    fun `session cancellation is rethrown instead of wrapped as a failure`() = runTest {
        val api = JmapApi(
            FakeJmapService(sessionFailure = CancellationException("screen closed")),
            json,
        )

        try {
            api.getSession("tok")
            throw AssertionError("CancellationException should escape")
        } catch (_: CancellationException) {
            // Expected: structured cancellation is not an ordinary API error.
        }
    }

    @Test
    fun `method cancellation is rethrown instead of mutating stale UI state`() = runTest {
        val api = JmapApi(
            FakeJmapService(
                session = session("https://api.fastmail.com/jmap/api/"),
                executeFailure = CancellationException("screen closed"),
            ),
            json,
        )

        try {
            api.getMaskedEmails("tok")
            throw AssertionError("CancellationException should escape")
        } catch (_: CancellationException) {
            // Expected.
        }
    }

    private suspend fun failureOf(code: Int): Throwable? = JmapApi(
        FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            executeFailure = rawHttpException(code),
        ),
        json,
    ).getMaskedEmails("tok").exceptionOrNull()

    @Test
    fun `http statuses reach callers as domain failures not retrofit exceptions`() = runTest {
        assertTrue(failureOf(401) is AuthRejectedException)
        assertTrue(failureOf(403) is AuthRejectedException)
        assertTrue(failureOf(429) is RateLimitedException)
        assertTrue(failureOf(500) is ServerErrorException)
        assertTrue(failureOf(503) is ServerErrorException)
        // Anything else is not ours to name; it stays as it came.
        assertTrue(failureOf(400) is retrofit2.HttpException)
    }

    @Test
    fun `valid fastmail apiUrl is accepted and cached`() = runTest {
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/get", singleGetPayload("m1")),
        )
        val api = JmapApi(service, json)

        val result = api.getSession("tok")
        api.getMaskedEmails("tok").getOrThrow()

        assertTrue(result.isSuccess)
        assertEquals("the call reuses the cached session", 1, service.sessionFetches)
        assertEquals("acc-1", accountIdOfLastCall(service))
        assertEquals("https://api.fastmail.com/jmap/api/", service.lastMethodUrl)
    }

    @Test
    fun `attacker apiUrl is rejected and nothing is cached`() = runTest {
        val service = FakeJmapService(
            session = session("https://attacker.example/jmap/"),
            response = methodResponse("MaskedEmail/get", singleGetPayload("m1")),
        )
        val api = JmapApi(service, json)

        val result = api.getSession("tok")
        val call = api.getMaskedEmails("tok")

        assertTrue(result.isFailure)
        assertTrue("a rejected session must not be used for requests", call.isFailure)
        assertEquals("nothing was cached, so the call fetched again", 2, service.sessionFetches)
        assertEquals("no request was sent to the untrusted host", 0, service.executeCount)
    }

    private fun accountIdOfLastCall(service: FakeJmapService): String? {
        val arguments = service.lastRequest!!.methodCalls.single()[1] as JsonObject
        return (arguments["accountId"] as? JsonPrimitive)?.content
    }

    // --- get parsing -------------------------------------------------------

    @Test
    fun `getMaskedEmails parses list from server response`() = runTest {
        val payload = buildJsonObject {
            put("accountId", "acc-1")
            put("state", "s2")
            putJsonObject("ignoredExtra") { }
            put("list", buildJsonArray {
                add(buildJsonObject {
                    put("id", "m1")
                    put("email", "quiet.harbor123@fastmail.com")
                    put("state", "enabled")
                })
            })
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/get", payload)
        )
        val api = JmapApi(service, json)

        val result = api.getMaskedEmails("tok")

        assertTrue(result.isSuccess)
        val list = result.getOrThrow()
        assertEquals(1, list.size)
        assertEquals("m1", list[0].id)
        assertEquals(EmailState.ENABLED, list[0].state)
    }

    @Test
    fun `every method call carries the bearer header, capabilities and account id`() = runTest {
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse(
                "MaskedEmail/get",
                buildJsonObject { put("list", buildJsonArray { }) },
            ),
        )

        JmapApi(service, json).getMaskedEmails("tok").getOrThrow()

        assertEquals("Bearer tok", service.lastAuthHeader)
        assertEquals(FastmailEndpoints.CAPABILITIES, service.lastRequest!!.using)
        val call = service.lastRequest!!.methodCalls.single()
        assertEquals("MaskedEmail/get", (call[0] as JsonPrimitive).content)
        assertEquals("acc-1", ((call[1] as JsonObject)["accountId"] as JsonPrimitive).content)
        assertEquals("0", (call[2] as JsonPrimitive).content)
    }

    @Test
    fun `missing state uses Fastmail documented pending default`() = runTest {
        val payload = buildJsonObject {
            put("accountId", "acc-1")
            put("state", "s2")
            put("list", buildJsonArray {
                add(buildJsonObject {
                    put("id", "m1")
                    put("email", "pending@fastmail.com")
                })
            })
        }
        val api = JmapApi(
            FakeJmapService(
                session = session("https://api.fastmail.com/jmap/api/"),
                response = methodResponse("MaskedEmail/get", payload),
            ),
            json,
        )

        assertEquals(EmailState.PENDING, api.getMaskedEmails("tok").getOrThrow().single().state)
    }

    @Test
    fun `jmap error method response surfaces as failure not crash`() = runTest {
        val payload = buildJsonObject { put("type", "unknownAccountId") }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("error", payload)
        )
        val api = JmapApi(service, json)

        val result = api.getMaskedEmails("tok")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is JmapException)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("unknownAccountId"))
    }

    // --- single-mask get (detail screen stale-while-revalidate) -------------

    private fun singleGetPayload(vararg ids: String) = buildJsonObject {
        put("accountId", "acc-1")
        put("state", "s2")
        put("list", buildJsonArray {
            ids.forEach { id ->
                add(buildJsonObject {
                    put("id", id)
                    put("email", "$id@fastmail.com")
                    put("state", "enabled")
                })
            }
        })
    }

    @Test
    fun `getMaskedEmail restricts the fetch with the ids argument`() = runTest {
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/get", singleGetPayload("m1"))
        )
        val api = JmapApi(service, json)

        val result = api.getMaskedEmail("tok", "m1")

        assertTrue(result.isSuccess)
        assertEquals("m1", result.getOrThrow()?.id)
        // The whole point of this endpoint: the server only returns ONE mask.
        val invocation = service.lastRequest!!.methodCalls.single()
        val arguments = invocation[1] as JsonObject
        val ids = arguments["ids"] as JsonArray
        assertEquals(listOf(JsonPrimitive("m1")), ids)
    }

    @Test
    fun `getMaskedEmail maps an unknown id to success null`() = runTest {
        // Server answers a well-formed get whose list simply does not contain
        // the requested mask (deleted elsewhere / stale deep link).
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/get", singleGetPayload())
        )
        val api = JmapApi(service, json)

        val result = api.getMaskedEmail("tok", "gone")

        assertTrue(result.isSuccess)
        assertNull(result.getOrThrow())
    }

    // --- set parsing: create ----------------------------------------------

    @Test
    fun `create success returns dto from created map`() = runTest {
        val payload = buildJsonObject {
            put("accountId", "acc-1")
            putJsonObject("created") {
                putJsonObject("new1") {
                    put("id", "m9")
                    put("email", "calm.bridge500@fastmail.com")
                }
            }
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/set", payload)
        )
        val api = JmapApi(service, json)

        val result = api.createMaskedEmail("tok", CreateMaskedEmailParams())

        assertEquals("m9", result.getOrThrow().id)
        assertEquals(
            "a partial SetResponse must retain the state sent in the request",
            EmailState.ENABLED,
            result.getOrThrow().state,
        )
    }

    @Test
    fun `create merges request values over absent or null response fields and keeps server values`() = runTest {
        val payload = buildJsonObject {
            put("accountId", "acc-1")
            putJsonObject("created") {
                putJsonObject("new1") {
                    put("id", "m9")
                    put("email", "calm.bridge500@fastmail.com")
                    put("state", JsonNull)
                    put("description", JsonNull)
                    put("createdBy", "Server")
                    put("url", "https://server.example/")
                }
            }
        }
        val api = JmapApi(
            FakeJmapService(
                session = session("https://api.fastmail.com/jmap/api/"),
                response = methodResponse("MaskedEmail/set", payload),
            ),
            json,
        )

        val dto = api.createMaskedEmail(
            "tok",
            CreateMaskedEmailParams(state = EmailState.PENDING, forDomain = "example.com", url = "https://request.example/"),
        ).getOrThrow()

        assertEquals(EmailState.PENDING, dto.state)
        assertEquals("example.com", dto.forDomain)
        assertEquals("", dto.description)
        assertEquals("Server", dto.createdBy)
        assertEquals("the server's own value wins", "https://server.example/", dto.url)
    }

    @Test
    fun `create sends empty description instead of repurposing another metadata field`() = runTest {
        val payload = buildJsonObject {
            put("accountId", "acc-1")
            putJsonObject("created") {
                putJsonObject("new1") {
                    put("id", "m9")
                    put("email", "calm.bridge500@fastmail.com")
                }
            }
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/set", payload),
        )
        val api = JmapApi(service, json)

        api.createMaskedEmail("tok", CreateMaskedEmailParams()).getOrThrow()

        val arguments = service.lastRequest!!.methodCalls.single()[1] as JsonObject
        val create = arguments["create"] as JsonObject
        val newMask = create["new1"] as JsonObject
        assertEquals(JsonPrimitive(""), newMask["description"])
        assertFalse(newMask.containsKey("url"))
        assertFalse(newMask.containsKey("forDomain"))
    }

    @Test
    fun `create rejected via notCreated surfaces error type`() = runTest {
        val payload = buildJsonObject {
            put("accountId", "acc-1")
            putJsonObject("notCreated") {
                putJsonObject("new1") {
                    put("type", "invalidProperties")
                    put("description", "bad prefix")
                }
            }
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/set", payload)
        )
        val api = JmapApi(service, json)

        val result = api.createMaskedEmail("tok", CreateMaskedEmailParams())

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("invalidProperties"))
    }

    @Test
    fun `create rate limit is exposed as a typed retryable failure`() = runTest {
        val payload = buildJsonObject {
            put("accountId", "acc-1")
            putJsonObject("notCreated") {
                putJsonObject("new1") { put("type", "rateLimit") }
            }
        }
        val api = JmapApi(
            FakeJmapService(
                session = session("https://api.fastmail.com/jmap/api/"),
                response = methodResponse("MaskedEmail/set", payload),
            ),
            json,
        )

        val result = api.createMaskedEmail("tok", CreateMaskedEmailParams())

        assertTrue(result.exceptionOrNull() is RateLimitedException)
    }

    // --- set parsing: update ----------------------------------------------

    @Test
    fun `update not confirmed by server is a failure`() = runTest {
        // Server responds without the id under `updated` — silent no-op.
        val payload = buildJsonObject { put("accountId", "acc-1") }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/set", payload)
        )
        val api = JmapApi(service, json)

        val result = api.updateMaskedEmail("tok", "m1", UpdateMaskedEmailParams(description = "x"))

        assertTrue(result.isFailure)
    }

    @Test
    fun `update confirmed under updated map succeeds`() = runTest {
        val payload = buildJsonObject {
            put("accountId", "acc-1")
            putJsonObject("updated") { put("m1", JsonPrimitive(null as String?)) }
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/set", payload)
        )
        val api = JmapApi(service, json)

        assertTrue(api.updateMaskedEmail("tok", "m1", UpdateMaskedEmailParams(description = "x")).isSuccess)
    }

    @Test
    fun `clearing url sends explicit json null`() = runTest {
        val payload = buildJsonObject {
            put("accountId", "acc-1")
            putJsonObject("updated") { put("m1", JsonPrimitive(null as String?)) }
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/set", payload),
        )
        val api = JmapApi(service, json)

        api.updateMaskedEmail("tok", "m1", UpdateMaskedEmailParams(url = "")).getOrThrow()

        val arguments = service.lastRequest!!.methodCalls.single()[1] as JsonObject
        val update = arguments["update"] as JsonObject
        val patch = update["m1"] as JsonObject
        assertEquals(kotlinx.serialization.json.JsonNull, patch["url"])
    }

    @Test
    fun `update patch carries exactly the supplied fields and omits the rest`() = runTest {
        val payload = buildJsonObject {
            put("accountId", "acc-1")
            putJsonObject("updated") { put("m1", JsonPrimitive(null as String?)) }
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/set", payload),
        )
        val api = JmapApi(service, json)

        api.updateMaskedEmail(
            "tok",
            "m1",
            UpdateMaskedEmailParams(
                state = EmailState.DELETED,
                forDomain = "example.com",
                description = "d",
                url = "https://example.com",
            ),
        ).getOrThrow()
        val full = (service.lastRequest!!.methodCalls.single()[1] as JsonObject)["update"] as JsonObject
        assertEquals(
            buildJsonObject {
                put("state", "deleted")
                put("forDomain", "example.com")
                put("description", "d")
                put("url", "https://example.com")
            },
            full["m1"],
        )

        api.updateMaskedEmail("tok", "m1", UpdateMaskedEmailParams(description = "x")).getOrThrow()
        val partial = (service.lastRequest!!.methodCalls.single()[1] as JsonObject)["update"] as JsonObject
        assertEquals(buildJsonObject { put("description", "x") }, partial["m1"])
    }

    // --- set parsing: destroy (regression for silent no-op delete) ---------

    @Test
    fun `delete confirmed under destroyed succeeds`() = runTest {
        val payload = buildJsonObject {
            put("accountId", "acc-1")
            put("destroyed", buildJsonArray { add(JsonPrimitive("m1")) })
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/set", payload)
        )
        val api = JmapApi(service, json)

        assertTrue(api.deleteMaskedEmail("tok", "m1").isSuccess)
    }

    @Test
    fun `delete not confirmed by server is a failure`() = runTest {
        // Regression: previously a response with no `destroyed` entry was
        // treated as success (silent no-op archive).
        val payload = buildJsonObject { put("accountId", "acc-1") }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/set", payload)
        )
        val api = JmapApi(service, json)

        val result = api.deleteMaskedEmail("tok", "m1")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("not confirmed"))
    }

    @Test
    fun `delete rejected via notDestroyed surfaces error`() = runTest {
        val payload = buildJsonObject {
            put("accountId", "acc-1")
            putJsonObject("notDestroyed") {
                putJsonObject("m1") { put("type", "notFound") }
            }
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/set", payload)
        )
        val api = JmapApi(service, json)

        val result = api.deleteMaskedEmail("tok", "m1")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("notFound"))
    }

    // --- session lifecycle -------------------------------------------------

    @Test
    fun `clearSession drops the cached session`() = runTest {
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/get", singleGetPayload("m1")),
        )
        val api = JmapApi(service, json)
        api.getSession("tok")
        api.getMaskedEmails("tok").getOrThrow()
        assertEquals("cached after the first fetch", 1, service.sessionFetches)

        api.clearSession()
        api.getMaskedEmails("tok").getOrThrow()

        assertEquals("the next call had to fetch the session again", 2, service.sessionFetches)
    }

    @Test
    fun `ensureSession re-fetches session when token changes without clearSession`() = runTest {
        val service = FakeJmapService(
            session = session(
                apiUrl = "https://api.fastmail.com/jmap/api/",
                primaryAccounts = mapOf(FastmailEndpoints.MASKED_EMAIL_CAPABILITY to "acc-first"),
            ),
            response = methodResponse("MaskedEmail/get", singleGetPayload("m1")),
        )
        val api = JmapApi(service, json)
        api.getMaskedEmails("token-1").getOrThrow()
        assertEquals("acc-first", accountIdOfLastCall(service))

        service.session = session(
            apiUrl = "https://api.fastmail.com/jmap/api/",
            primaryAccounts = mapOf(FastmailEndpoints.MASKED_EMAIL_CAPABILITY to "acc-second"),
        )
        api.getMaskedEmails("token-2").getOrThrow()

        assertEquals("acc-second", accountIdOfLastCall(service))
        val arguments = service.lastRequest!!.methodCalls.single()[1] as JsonObject
        assertEquals(JsonPrimitive("acc-second"), arguments["accountId"])
    }

    // --- masked email scope diagnosis (regression: silent account fallback) --

    /**
     * A token granted only Mail scope authenticates fine, so `getSession`
     * used to succeed and quietly cache the *mail* account id. Every masked
     * address call then failed with an opaque JMAP error, several screens
     * later, with nothing telling the user their token scope was wrong.
     *
     * The diagnosis belongs at login: fail here, precisely.
     */
    @Test
    fun `getSession fails when the token has no masked email scope`() = runTest {
        val service = FakeJmapService(
            session = session(
                apiUrl = "https://api.fastmail.com/jmap/api/",
                primaryAccounts = mapOf("urn:ietf:params:jmap:mail" to "acc-mail"),
            )
        )
        val api = JmapApi(service, json)

        val result = api.getSession("tok")

        assertTrue("login must not succeed on a scopeless token", result.isFailure)
        assertTrue(
            "expected a scope-specific failure, got: ${result.exceptionOrNull()}",
            result.exceptionOrNull() is MaskedEmailScopeMissingException,
        )
    }

    @Test
    fun `a scopeless session caches no account id`() = runTest {
        val service = FakeJmapService(
            session = session(
                apiUrl = "https://api.fastmail.com/jmap/api/",
                primaryAccounts = mapOf("urn:ietf:params:jmap:mail" to "acc-mail"),
            )
        )
        val api = JmapApi(service, json)

        api.getSession("tok")
        val call = api.getMaskedEmails("tok")

        assertTrue(call.exceptionOrNull() is MaskedEmailScopeMissingException)
        assertEquals("nothing was cached, so the call fetched again", 2, service.sessionFetches)
        assertEquals(0, service.executeCount)
    }

    @Test
    fun `empty method responses fail gracefully`() = runTest {
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = JmapResponse(methodResponses = emptyList())
        )
        val api = JmapApi(service, json)

        val result = api.getMaskedEmails("tok")

        assertTrue(result.isFailure)
        assertFalse(result.exceptionOrNull() is NullPointerException)
    }

    // --- persisted session metadata, validation & single-retry recovery ----

    @Test
    fun `cold start reuses persisted session metadata without calling getSession`() = runTest {
        val store = FakeJmapSessionStore()
        val firstService = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/get", singleGetPayload("m1")),
        )
        JmapApi(firstService, json, store).getMaskedEmails("tok").getOrThrow()
        assertEquals(1, firstService.sessionFetches)
        assertEquals(
            PersistedJmapSession(
                ownerHash = "tok".sha256Hex(),
                apiUrl = "https://api.fastmail.com/jmap/api/",
                accountId = "acc-1",
            ),
            store.stored,
        )

        // Simulate a cold start with a brand-new JmapApi instance sharing only the persisted store.
        val coldService = FakeJmapService(
            response = methodResponse("MaskedEmail/get", singleGetPayload("m1")),
        )
        val coldApi = JmapApi(coldService, json, store)

        val masks = coldApi.getMaskedEmails("tok").getOrThrow()

        assertEquals(listOf("m1"), masks.map { it.id })
        assertEquals("cold start must skip GET /jmap/session", 0, coldService.sessionFetches)
        assertEquals(1, coldService.executeCount)
        assertEquals("https://api.fastmail.com/jmap/api/", coldService.lastMethodUrl)
        assertEquals("acc-1", accountIdOfLastCall(coldService))
    }

    @Test
    fun `persisted session with untrusted apiUrl is rejected cleared and refetched`() = runTest {
        val store = FakeJmapSessionStore(
            stored = PersistedJmapSession(
                ownerHash = "tok".sha256Hex(),
                apiUrl = "https://attacker.example/jmap/api/",
                accountId = "acc-evil",
            ),
        )
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/get", singleGetPayload("m1")),
        )
        val api = JmapApi(service, json, store)

        api.getMaskedEmails("tok").getOrThrow()

        assertEquals(1, service.sessionFetches)
        assertEquals(1, store.clearCalls)
        assertEquals("https://api.fastmail.com/jmap/api/", service.lastMethodUrl)
        assertEquals("acc-1", accountIdOfLastCall(service))
        assertEquals("https://api.fastmail.com/jmap/api/", store.stored?.apiUrl)
    }

    @Test
    fun `persisted session with mismatched ownerHash is rejected and refetched for new token`() = runTest {
        val store = FakeJmapSessionStore(
            stored = PersistedJmapSession(
                ownerHash = "account-a-token".sha256Hex(),
                apiUrl = "https://api.fastmail.com/jmap/api/",
                accountId = "acc-a",
            ),
        )
        val service = FakeJmapService(
            session = session(
                apiUrl = "https://api.fastmail.com/jmap/api/",
                primaryAccounts = mapOf(FastmailEndpoints.MASKED_EMAIL_CAPABILITY to "acc-b"),
            ),
            response = methodResponse("MaskedEmail/get", singleGetPayload("m1")),
        )
        val api = JmapApi(service, json, store)

        api.getMaskedEmails("account-b-token").getOrThrow()

        assertEquals(1, service.sessionFetches)
        assertEquals("acc-b", accountIdOfLastCall(service))
        assertEquals("account-b-token".sha256Hex(), store.stored?.ownerHash)
        assertEquals("acc-b", store.stored?.accountId)
    }

    @Test
    fun `stale persisted session recovers once on accountNotFound and unknownCapability`() = runTest {
        for (errorType in listOf("accountNotFound", "unknownCapability")) {
            val store = FakeJmapSessionStore(
                stored = PersistedJmapSession(
                    ownerHash = "tok".sha256Hex(),
                    apiUrl = "https://old.fastmail.com/jmap/api/",
                    accountId = "acc-old",
                ),
            )
            val service = FakeJmapService(
                session = session(
                    apiUrl = "https://api.fastmail.com/jmap/api/",
                    primaryAccounts = mapOf(FastmailEndpoints.MASKED_EMAIL_CAPABILITY to "acc-new"),
                ),
                onExecute = { attempt, _, _ ->
                    if (attempt == 1) {
                        methodResponse("error", buildJsonObject { put("type", errorType) })
                    } else {
                        methodResponse("MaskedEmail/get", singleGetPayload("m1"))
                    }
                },
            )
            val api = JmapApi(service, json, store)

            val result = api.getMaskedEmails("tok")

            assertTrue("expected recovery for $errorType", result.isSuccess)
            assertEquals(1, store.clearCalls)
            assertEquals(1, service.sessionFetches)
            assertEquals(2, service.executeCount)
            assertEquals("https://api.fastmail.com/jmap/api/", service.lastMethodUrl)
            assertEquals("acc-new", accountIdOfLastCall(service))
            assertEquals("acc-new", store.stored?.accountId)
        }
    }

    @Test
    fun `stale persisted session recovers once on HTTP 404 and 410`() = runTest {
        for (status in listOf(404, 410)) {
            val store = FakeJmapSessionStore(
                stored = PersistedJmapSession(
                    ownerHash = "tok".sha256Hex(),
                    apiUrl = "https://old.fastmail.com/jmap/api/",
                    accountId = "acc-old",
                ),
            )
            val service = FakeJmapService(
                session = session(
                    apiUrl = "https://api.fastmail.com/jmap/api/",
                    primaryAccounts = mapOf(FastmailEndpoints.MASKED_EMAIL_CAPABILITY to "acc-new"),
                ),
                onExecute = { attempt, _, _ ->
                    if (attempt == 1) throw rawHttpException(status)
                    methodResponse("MaskedEmail/get", singleGetPayload("m1"))
                },
            )
            val api = JmapApi(service, json, store)

            val result = api.getMaskedEmails("tok")

            assertTrue("expected recovery for HTTP $status", result.isSuccess)
            assertEquals(1, store.clearCalls)
            assertEquals(1, service.sessionFetches)
            assertEquals(2, service.executeCount)
            assertEquals("https://api.fastmail.com/jmap/api/", service.lastMethodUrl)
            assertEquals("acc-new", store.stored?.accountId)
        }
    }

    @Test
    fun `stale session recovery retries only once when error persists`() = runTest {
        val store = FakeJmapSessionStore(
            stored = PersistedJmapSession(
                ownerHash = "tok".sha256Hex(),
                apiUrl = "https://old.fastmail.com/jmap/api/",
                accountId = "acc-old",
            ),
        )
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("error", buildJsonObject { put("type", "accountNotFound") }),
        )
        val api = JmapApi(service, json, store)

        val result = api.getMaskedEmails("tok")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is JmapException)
        assertEquals(1, service.sessionFetches)
        assertEquals(2, service.executeCount)
    }

    @Test
    fun `clearSession clears persisted store and blocks in-flight session writeback`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val store = FakeJmapSessionStore(
            stored = PersistedJmapSession(
                ownerHash = "tok".sha256Hex(),
                apiUrl = "https://api.fastmail.com/jmap/api/",
                accountId = "acc-1",
            ),
        )
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            onGetSession = { gate.await() },
        )
        val api = JmapApi(service, json, store)

        val job = launch { api.getSession("tok") }
        runCurrent()
        api.clearSession()
        assertNull(store.stored)

        gate.complete(Unit)
        job.join()

        assertNull("in-flight session fetch must not resurrect cleared store", store.stored)
    }

    @Test
    fun `clearSession is serialized with in-flight session publication so stale metadata cannot survive sign-out`() {
        val writeEntered = CountDownLatch(1)
        val allowWriteToFinish = CountDownLatch(1)
        val clearFinished = CountDownLatch(1)

        val store = FakeJmapSessionStore(
            onWrite = {
                writeEntered.countDown()
                assertTrue("timed out waiting to finish write", allowWriteToFinish.await(5, TimeUnit.SECONDS))
            },
        )
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/get", singleGetPayload("m1")),
        )
        val api = JmapApi(service, json, store)

        val fetchThread = thread {
            runBlocking { api.getSession("tok").getOrThrow() }
        }
        assertTrue("fetch should enter sessionStore.write", writeEntered.await(5, TimeUnit.SECONDS))

        val clearThread = thread {
            api.clearSession()
            clearFinished.countDown()
        }

        // Because publication and invalidation share stateLock, clearSession() must wait
        // until the in-flight write releases the lock instead of clearing before write finishes.
        assertFalse(
            "clearSession must not interleave ahead of in-flight publication",
            clearFinished.await(100, TimeUnit.MILLISECONDS),
        )

        allowWriteToFinish.countDown()
        fetchThread.join(5_000)
        clearThread.join(5_000)

        assertNull("persisted store must remain cleared after serialized clearSession", store.stored)

        // Verify the in-memory cache was also cleared (not left populated by the earlier fetch).
        store.onWrite = null
        runBlocking { api.getMaskedEmails("tok").getOrThrow() }
        assertEquals("in-memory cache must also have been cleared", 2, service.sessionFetches)
    }

    @Test
    fun `in-flight fetch arriving while clearSession holds lock sees bumped generation and drops write`() {
        val fetchArrived = CountDownLatch(1)
        val allowFetchToPublish = CountDownLatch(1)
        val clearEntered = CountDownLatch(1)
        val allowClearToFinish = CountDownLatch(1)

        val store = FakeJmapSessionStore(
            stored = PersistedJmapSession(
                ownerHash = "tok".sha256Hex(),
                apiUrl = "https://api.fastmail.com/jmap/api/",
                accountId = "acc-old",
            ),
            onClear = {
                clearEntered.countDown()
                assertTrue("timed out waiting to finish clear", allowClearToFinish.await(5, TimeUnit.SECONDS))
            },
        )
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/get", singleGetPayload("m1")),
            onGetSession = {
                fetchArrived.countDown()
                assertTrue("timed out waiting to publish", allowFetchToPublish.await(5, TimeUnit.SECONDS))
            },
        )
        val api = JmapApi(service, json, store)

        val fetchThread = thread {
            runBlocking { api.getSession("tok").getOrThrow() }
        }
        assertTrue(fetchArrived.await(5, TimeUnit.SECONDS))

        val clearThread = thread {
            api.clearSession()
        }
        assertTrue(clearEntered.await(5, TimeUnit.SECONDS))

        // Let the fetch attempt to publish while clearSession() is mid-flight, then finish clearSession().
        allowFetchToPublish.countDown()
        Thread.sleep(50)
        allowClearToFinish.countDown()

        fetchThread.join(5_000)
        clearThread.join(5_000)

        assertEquals("stale fetch must not write to store after clearSession", 0, store.writeCalls)
        assertNull(store.stored)

        // Verify in-memory cache is also empty by confirming a subsequent call fetches again.
        service.onGetSession = null
        store.onClear = null
        runBlocking { api.getMaskedEmails("tok").getOrThrow() }
        assertEquals(2, service.sessionFetches)
    }
}
