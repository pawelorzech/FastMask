package com.fastmask.data.api

import com.fastmask.domain.auth.MaskedEmailScopeMissingException
import com.fastmask.domain.error.AuthRejectedException
import com.fastmask.domain.error.InvalidRequestException
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.error.ServerErrorException
import com.fastmask.domain.error.isDefinitiveRejection
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.testutil.rawHttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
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
        var responses: ArrayDeque<JmapResponse> = ArrayDeque(),
        var sessionFailure: Throwable? = null,
        var executeFailure: Throwable? = null,
    ) : JmapService {
        var lastMethodUrl: String? = null
        var executeCount = 0
        var sessionFetches = 0
        var lastRequest: JmapRequest? = null
        val requests = mutableListOf<JmapRequest>()
        var lastAuthHeader: String? = null

        override suspend fun getSession(url: String, authHeader: String): JmapSession {
            sessionFetches++
            return sessionFailure?.let { throw it } ?: session ?: error("no session configured")
        }

        override suspend fun executeMethod(
            url: String,
            authHeader: String,
            request: JmapRequest
        ): JmapResponse {
            executeFailure?.let { throw it }
            lastMethodUrl = url
            lastRequest = request
            requests += request
            lastAuthHeader = authHeader
            executeCount++
            if (responses.isNotEmpty()) return responses.removeFirst()
            return response ?: error("no response configured")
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
        assertTrue(result.exceptionOrNull() is InvalidRequestException)
        assertTrue(result.exceptionOrNull()!!.isDefinitiveRejection())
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

    @Test
    fun `create with malformed created dto fails with SerializationException that is not a definitive rejection`() = runTest {
        val payload = buildJsonObject {
            put("accountId", "acc-1")
            putJsonObject("created") {
                putJsonObject("new1") {
                    put("id", "m9")
                    // Omit required `email` field so decodeFromJsonElement throws MissingFieldException.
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

        val result = api.createMaskedEmail("tok", CreateMaskedEmailParams())

        val error = result.exceptionOrNull()
        assertTrue("expected SerializationException, got $error", error is SerializationException)
        assertFalse(
            "decoding a committed create response must not be classified as a definitive rejection",
            error!!.isDefinitiveRejection(),
        )
    }

    // --- set parsing: update ----------------------------------------------

    private fun batchedUpdateResponse(
        setPayload: JsonObject,
        getPayload: JsonObject? = null,
        getMethodName: String = "MaskedEmail/get",
    ): JmapResponse = JmapResponse(
        methodResponses = buildList {
            add(buildJsonArray {
                add(JsonPrimitive("MaskedEmail/set"))
                add(setPayload)
                add(JsonPrimitive("0"))
            })
            if (getPayload != null) {
                add(buildJsonArray {
                    add(JsonPrimitive(getMethodName))
                    add(getPayload)
                    add(JsonPrimitive("1"))
                })
            }
        }
    )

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
    fun `update sends batched set and get in one HTTP POST and returns authoritative dto`() = runTest {
        val setPayload = buildJsonObject {
            put("accountId", "acc-1")
            putJsonObject("updated") { put("m1", JsonPrimitive(null as String?)) }
        }
        val getPayload = buildJsonObject {
            put("accountId", "acc-1")
            put("state", "s3")
            put("list", buildJsonArray {
                add(buildJsonObject {
                    put("id", "m1")
                    put("email", "m1@fastmail.com")
                    put("state", "disabled")
                    put("forDomain", "https://figma.com")
                    put("description", "Normalized note")
                })
            })
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = batchedUpdateResponse(setPayload, getPayload)
        )
        val api = JmapApi(service, json)

        val result = api.updateMaskedEmail(
            "tok",
            "m1",
            UpdateMaskedEmailParams(state = EmailState.DISABLED, forDomain = "figma.com", description = "Normalized note"),
        )

        assertTrue(result.isSuccess)
        assertEquals("must send exactly one HTTP POST", 1, service.executeCount)
        val calls = service.lastRequest!!.methodCalls
        assertEquals(2, calls.size)
        assertEquals("MaskedEmail/set", (calls[0][0] as JsonPrimitive).content)
        assertEquals("0", (calls[0][2] as JsonPrimitive).content)
        assertEquals("MaskedEmail/get", (calls[1][0] as JsonPrimitive).content)
        assertEquals("1", (calls[1][2] as JsonPrimitive).content)
        val getArgs = calls[1][1] as JsonObject
        assertEquals(listOf(JsonPrimitive("m1")), getArgs["ids"] as JsonArray)

        val dto = result.getOrThrow()!!
        assertEquals("m1", dto.id)
        assertEquals(EmailState.DISABLED, dto.state)
        assertEquals("https://figma.com", dto.forDomain)
        assertEquals("Normalized note", dto.description)
    }

    @Test
    fun `update confirmed under updated map succeeds even if batched get is omitted`() = runTest {
        val payload = buildJsonObject {
            put("accountId", "acc-1")
            putJsonObject("updated") { put("m1", JsonPrimitive(null as String?)) }
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/set", payload)
        )
        val api = JmapApi(service, json)

        val result = api.updateMaskedEmail("tok", "m1", UpdateMaskedEmailParams(description = "x"))
        assertTrue(result.isSuccess)
        assertNull(result.getOrThrow())
    }

    @Test
    fun `update falls back to null without failing when batched get returns jmap error or omits id`() = runTest {
        val setPayload = buildJsonObject {
            put("accountId", "acc-1")
            putJsonObject("updated") { put("m1", JsonPrimitive(null as String?)) }
        }
        val errorGetService = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = batchedUpdateResponse(
                setPayload = setPayload,
                getPayload = buildJsonObject { put("type", "serverFail") },
                getMethodName = "error",
            ),
        )
        val errorGetResult = JmapApi(errorGetService, json)
            .updateMaskedEmail("tok", "m1", UpdateMaskedEmailParams(description = "x"))
        assertTrue(errorGetResult.isSuccess)
        assertNull(errorGetResult.getOrThrow())

        val omittedIdService = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = batchedUpdateResponse(
                setPayload = setPayload,
                getPayload = singleGetPayload("other"),
            ),
        )
        val omittedIdResult = JmapApi(omittedIdService, json)
            .updateMaskedEmail("tok", "m1", UpdateMaskedEmailParams(description = "x"))
        assertTrue(omittedIdResult.isSuccess)
        assertNull(omittedIdResult.getOrThrow())
    }

    @Test
    fun `update rejected via notUpdated fails even if batched get succeeds`() = runTest {
        val setPayload = buildJsonObject {
            put("accountId", "acc-1")
            putJsonObject("notUpdated") {
                putJsonObject("m1") {
                    put("type", "rateLimit")
                    put("description", "slow down")
                }
            }
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = batchedUpdateResponse(setPayload, singleGetPayload("m1")),
        )

        val result = JmapApi(service, json)
            .updateMaskedEmail("tok", "m1", UpdateMaskedEmailParams(description = "x"))

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is RateLimitedException)
    }

    @Test
    fun `clearing url sends explicit json null`() = runTest {
        val payload = buildJsonObject {
            put("accountId", "acc-1")
            putJsonObject("updated") { put("m1", JsonPrimitive(null as String?)) }
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = batchedUpdateResponse(payload, singleGetPayload("m1")),
        )
        val api = JmapApi(service, json)

        api.updateMaskedEmail("tok", "m1", UpdateMaskedEmailParams(url = "")).getOrThrow()

        val arguments = service.lastRequest!!.methodCalls[0][1] as JsonObject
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
            response = batchedUpdateResponse(payload, singleGetPayload("m1")),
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
        val full = (service.lastRequest!!.methodCalls[0][1] as JsonObject)["update"] as JsonObject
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
        val partial = (service.lastRequest!!.methodCalls[0][1] as JsonObject)["update"] as JsonObject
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

    // --- batched updateMaskedEmails ---------------------------------------

    @Test
    fun `updateMaskedEmails sends all ids in one MaskedEmail set request`() = runTest {
        val payload = buildJsonObject {
            put("updated", buildJsonObject {
                put("m1", JsonNull)
                put("m2", JsonNull)
                put("m3", JsonNull)
            })
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/set", payload),
        )
        val api = JmapApi(service, json)
        val updates = mapOf(
            "m1" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            "m2" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            "m3" to UpdateMaskedEmailParams(state = EmailState.DELETED),
        )

        val result = api.updateMaskedEmails("tok", updates).getOrThrow()

        assertEquals(1, service.executeCount)
        assertEquals(setOf("m1", "m2", "m3"), result.succeededIds)
        assertTrue(result.failedIds.isEmpty())
        val callArgs = service.lastRequest!!.methodCalls.single()[1] as JsonObject
        val updateArg = callArgs["update"] as JsonObject
        assertEquals(setOf("m1", "m2", "m3"), updateArg.keys)
        assertEquals(JsonPrimitive("disabled"), (updateArg["m1"] as JsonObject)["state"])
        assertEquals(JsonPrimitive("deleted"), (updateArg["m3"] as JsonObject)["state"])
    }

    @Test
    fun `updateMaskedEmails parses partial notUpdated alongside updated`() = runTest {
        val payload = buildJsonObject {
            put("updated", buildJsonObject {
                put("m1", JsonNull)
                put("m3", JsonNull)
            })
            put("notUpdated", buildJsonObject {
                put("m2", buildJsonObject {
                    put("type", "notFound")
                    put("description", "Mask does not exist")
                })
            })
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/set", payload),
        )
        val api = JmapApi(service, json)
        val updates = mapOf(
            "m1" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            "m2" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            "m3" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
        )

        val result = api.updateMaskedEmails("tok", updates).getOrThrow()

        assertEquals(setOf("m1", "m3"), result.succeededIds)
        assertEquals(setOf("m2"), result.failedIds)
        assertTrue(result.hasSuccesses)
        assertTrue(result.hasFailures)
    }

    @Test
    fun `updateMaskedEmails maps jmap rateLimit notUpdated to RateLimitedException`() = runTest {
        val payload = buildJsonObject {
            put("notUpdated", buildJsonObject {
                put("m1", buildJsonObject {
                    put("type", "rateLimit")
                    put("description", "Too many requests")
                })
            })
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/set", payload),
        )
        val api = JmapApi(service, json)

        val result = api.updateMaskedEmails(
            "tok",
            mapOf("m1" to UpdateMaskedEmailParams(state = EmailState.DISABLED)),
        )

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is RateLimitedException)
    }

    @Test
    fun `updateMaskedEmails chunks requests exceeding 50 ids`() = runTest {
        val ids = (1..120).map { "m$it" }
        val responses = ArrayDeque(
            ids.chunked(JmapApi.BATCH_UPDATE_CHUNK_SIZE).map { chunk ->
                methodResponse(
                    "MaskedEmail/set",
                    buildJsonObject {
                        put("updated", buildJsonObject { chunk.forEach { put(it, JsonNull) } })
                    },
                )
            }
        )
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            responses = responses,
        )
        val api = JmapApi(service, json)
        val updates = ids.associateWith { UpdateMaskedEmailParams(state = EmailState.DISABLED) }

        val result = api.updateMaskedEmails("tok", updates).getOrThrow()

        assertEquals(3, service.executeCount)
        assertEquals(listOf(50, 50, 20), service.requests.map { req ->
            val args = req.methodCalls.single()[1] as JsonObject
            (args["update"] as JsonObject).size
        })
        assertEquals(ids.toSet(), result.succeededIds)
        assertTrue(result.failedIds.isEmpty())
    }

    @Test
    fun `updateMaskedEmails with empty map makes no network call`() = runTest {
        val service = FakeJmapService(session = session("https://api.fastmail.com/jmap/api/"))
        val api = JmapApi(service, json)

        val result = api.updateMaskedEmails("tok", emptyMap()).getOrThrow()

        assertEquals(0, service.executeCount)
        assertEquals(0, service.sessionFetches)
        assertTrue(result.succeededIds.isEmpty())
        assertTrue(result.failedIds.isEmpty())
    }

    // --- properties projection & state token -------------------------------

    @Test
    fun `getMaskedEmailsWithState sends projected properties omitting emailPrefix and returns state`() = runTest {
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/get", singleGetPayload("m1")),
        )
        val api = JmapApi(service, json)

        val response = api.getMaskedEmailsWithState("tok").getOrThrow()

        assertEquals("s2", response.state)
        assertEquals(listOf("m1"), response.list.map { it.id })

        val arguments = service.lastRequest!!.methodCalls.single()[1] as JsonObject
        val properties = (arguments["properties"] as JsonArray).map { (it as JsonPrimitive).content }
        assertEquals(
            listOf(
                "id",
                "email",
                "state",
                "forDomain",
                "description",
                "createdBy",
                "url",
                "createdAt",
                "lastMessageAt",
            ),
            properties,
        )
        assertFalse("emailPrefix must be omitted from properties", "emailPrefix" in properties)
    }

    @Test
    fun `getMaskedEmail single fetch also sends projected properties`() = runTest {
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/get", singleGetPayload("m1")),
        )
        val api = JmapApi(service, json)

        api.getMaskedEmail("tok", "m1").getOrThrow()

        val arguments = service.lastRequest!!.methodCalls.single()[1] as JsonObject
        val properties = (arguments["properties"] as JsonArray).map { (it as JsonPrimitive).content }
        assertEquals(JmapApi.MASKED_EMAIL_GET_PROPERTIES, properties)
    }

    // --- delta sync (MaskedEmail/changes + chained #ids) -------------------

    private fun batchResponse(vararg entries: Triple<String, JsonObject, String>): JmapResponse =
        JmapResponse(
            methodResponses = entries.map { (name, payload, callId) ->
                buildJsonArray {
                    add(JsonPrimitive(name))
                    add(payload)
                    add(JsonPrimitive(callId))
                }
            }
        )

    @Test
    fun `getMaskedEmailChanges batches changes with chained created and updated gets in one request`() = runTest {
        val changesPayload = buildJsonObject {
            put("accountId", "acc-1")
            put("oldState", "s10")
            put("newState", "s11")
            put("hasMoreChanges", false)
            put("created", buildJsonArray { add(JsonPrimitive("m2")) })
            put("updated", buildJsonArray { add(JsonPrimitive("m1")) })
            put("destroyed", buildJsonArray { add(JsonPrimitive("m0")) })
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = batchResponse(
                Triple("MaskedEmail/changes", changesPayload, "c0"),
                Triple("MaskedEmail/get", singleGetPayload("m2"), "c1"),
                Triple("MaskedEmail/get", singleGetPayload("m1"), "c2"),
            ),
        )
        val api = JmapApi(service, json)

        val result = api.getMaskedEmailChanges("tok", sinceState = "s10").getOrThrow()

        assertEquals("delta sync must be a single HTTP round trip", 1, service.executeCount)
        assertEquals(FastmailEndpoints.CAPABILITIES, service.lastRequest!!.using)

        val calls = service.lastRequest!!.methodCalls
        assertEquals(3, calls.size)

        // c0: MaskedEmail/changes
        assertEquals("MaskedEmail/changes", (calls[0][0] as JsonPrimitive).content)
        val c0Args = calls[0][1] as JsonObject
        assertEquals(JsonPrimitive("acc-1"), c0Args["accountId"])
        assertEquals(JsonPrimitive("s10"), c0Args["sinceState"])
        assertEquals("c0", (calls[0][2] as JsonPrimitive).content)

        // c1: MaskedEmail/get with #ids -> c0 /created + properties
        assertEquals("MaskedEmail/get", (calls[1][0] as JsonPrimitive).content)
        val c1Args = calls[1][1] as JsonObject
        assertEquals(
            buildJsonObject {
                put("resultOf", "c0")
                put("name", "MaskedEmail/changes")
                put("path", "/created")
            },
            c1Args["#ids"],
        )
        assertEquals(
            JmapApi.MASKED_EMAIL_GET_PROPERTIES,
            (c1Args["properties"] as JsonArray).map { (it as JsonPrimitive).content },
        )
        assertEquals("c1", (calls[1][2] as JsonPrimitive).content)

        // c2: MaskedEmail/get with #ids -> c0 /updated + properties
        assertEquals("MaskedEmail/get", (calls[2][0] as JsonPrimitive).content)
        val c2Args = calls[2][1] as JsonObject
        assertEquals(
            buildJsonObject {
                put("resultOf", "c0")
                put("name", "MaskedEmail/changes")
                put("path", "/updated")
            },
            c2Args["#ids"],
        )
        assertEquals(
            JmapApi.MASKED_EMAIL_GET_PROPERTIES,
            (c2Args["properties"] as JsonArray).map { (it as JsonPrimitive).content },
        )
        assertEquals("c2", (calls[2][2] as JsonPrimitive).content)

        val delta = result as MaskedEmailChangesResult.Delta
        assertEquals("s10", delta.changes.oldState)
        assertEquals("s11", delta.changes.newState)
        assertFalse(delta.changes.hasMoreChanges)
        assertEquals(listOf("m0"), delta.changes.destroyed)
        assertEquals(listOf("m2"), delta.created.map { it.id })
        assertEquals(listOf("m1"), delta.updated.map { it.id })
    }

    @Test
    fun `getMaskedEmailChanges maps cannotCalculateChanges even when chained calls fail with resultReference`() = runTest {
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = batchResponse(
                Triple("error", buildJsonObject { put("type", "cannotCalculateChanges") }, "c0"),
                Triple("error", buildJsonObject { put("type", "resultReference") }, "c1"),
                Triple("error", buildJsonObject { put("type", "resultReference") }, "c2"),
            ),
        )
        val api = JmapApi(service, json)

        val result = api.getMaskedEmailChanges("tok", sinceState = "stale").getOrThrow()

        assertEquals(MaskedEmailChangesResult.CannotCalculateChanges, result)
    }

    @Test
    fun `getMaskedEmailChanges maps unknownMethod to Unsupported even when chained calls fail with resultReference`() = runTest {
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = batchResponse(
                Triple("error", buildJsonObject { put("type", "unknownMethod") }, "c0"),
                Triple("error", buildJsonObject { put("type", "resultReference") }, "c1"),
                Triple("error", buildJsonObject { put("type", "resultReference") }, "c2"),
            ),
        )
        val api = JmapApi(service, json)

        val result = api.getMaskedEmailChanges("tok", sinceState = "s1").getOrThrow()

        assertEquals(MaskedEmailChangesResult.Unsupported, result)
    }

    @Test
    fun `getMaskedEmailChanges remembers unknownMethod for the session until clearSession`() = runTest {
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = batchResponse(
                Triple("error", buildJsonObject { put("type", "unknownMethod") }, "c0"),
                Triple("error", buildJsonObject { put("type", "resultReference") }, "c1"),
                Triple("error", buildJsonObject { put("type", "resultReference") }, "c2"),
            ),
        )
        val api = JmapApi(service, json)

        assertEquals(MaskedEmailChangesResult.Unsupported, api.getMaskedEmailChanges("tok", "s1").getOrThrow())
        assertEquals(1, service.executeCount)

        // Subsequent calls on the same session skip the network round trip.
        assertEquals(MaskedEmailChangesResult.Unsupported, api.getMaskedEmailChanges("tok", "s2").getOrThrow())
        assertEquals(1, service.executeCount)

        // Clearing the session resets the capability probe.
        api.clearSession()
        assertEquals(MaskedEmailChangesResult.Unsupported, api.getMaskedEmailChanges("tok", "s2").getOrThrow())
        assertEquals(2, service.executeCount)
    }

    @Test
    fun `getMaskedEmailChanges surfaces non-cannotCalculateChanges errors as failure`() = runTest {
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = batchResponse(
                Triple("error", buildJsonObject { put("type", "serverFail") }, "c0"),
            ),
        )
        val api = JmapApi(service, json)

        val result = api.getMaskedEmailChanges("tok", sinceState = "s1")

        assertTrue(result.isFailure)
        val ex = result.exceptionOrNull() as JmapException
        assertEquals("serverFail", ex.errorType)
    }

    @Test
    fun `getMaskedEmailChanges surfaces chained get error as failure`() = runTest {
        val changesPayload = buildJsonObject {
            put("accountId", "acc-1")
            put("oldState", "s10")
            put("newState", "s11")
            put("hasMoreChanges", false)
            put("created", buildJsonArray { })
            put("updated", buildJsonArray { })
            put("destroyed", buildJsonArray { })
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = batchResponse(
                Triple("MaskedEmail/changes", changesPayload, "c0"),
                Triple("MaskedEmail/get", singleGetPayload(), "c1"),
                Triple("error", buildJsonObject { put("type", "serverFail") }, "c2"),
            ),
        )
        val api = JmapApi(service, json)

        val result = api.getMaskedEmailChanges("tok", sinceState = "s10")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is JmapException)
    }

    @Test
    fun `getAccountId returns masked email account id and reuses cached session for same token`() = runTest {
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = batchResponse(),
        )
        val api = JmapApi(service, json)

        assertEquals("acc-1", api.getAccountId("tok").getOrThrow())
        assertEquals("acc-1", api.getAccountId("tok").getOrThrow())
        assertEquals(1, service.sessionFetches)
    }

    // --- batch permanent delete (MaskedEmail/set destroy) ------------------

    @Test
    fun `deleteMaskedEmails with empty ids makes no network call`() = runTest {
        val service = FakeJmapService(session = session("https://api.fastmail.com/jmap/api/"))
        val api = JmapApi(service, json)

        val result = api.deleteMaskedEmails("tok", emptyList()).getOrThrow()

        assertEquals(0, service.executeCount)
        assertEquals(0, service.sessionFetches)
        assertTrue(result.succeededIds.isEmpty())
        assertTrue(result.failedIds.isEmpty())
    }

    @Test
    fun `deleteMaskedEmails chunks requests exceeding 50 ids and deduplicates`() = runTest {
        val ids = (1..120).map { "m$it" }
        val responses = ArrayDeque(
            ids.chunked(JmapApi.BATCH_UPDATE_CHUNK_SIZE).map { chunk ->
                methodResponse(
                    "MaskedEmail/set",
                    buildJsonObject {
                        put("destroyed", buildJsonArray { chunk.forEach { add(JsonPrimitive(it)) } })
                    },
                )
            },
        )
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            responses = responses,
        )
        val api = JmapApi(service, json)

        val result = api.deleteMaskedEmails("tok", ids + listOf("m1", "m2")).getOrThrow()

        assertEquals(3, service.executeCount)
        assertEquals(
            listOf(50, 50, 20),
            service.requests.map { req ->
                val args = req.methodCalls.single()[1] as JsonObject
                (args["destroy"] as JsonArray).size
            },
        )
        assertEquals(ids.toSet(), result.succeededIds)
        assertTrue(result.failedIds.isEmpty())
    }

    @Test
    fun `deleteMaskedEmails parses partial notDestroyed alongside destroyed`() = runTest {
        val payload = buildJsonObject {
            put("destroyed", buildJsonArray {
                add(JsonPrimitive("m1"))
                add(JsonPrimitive("m3"))
            })
            put("notDestroyed", buildJsonObject {
                put("m2", buildJsonObject {
                    put("type", "forbidden")
                    put("description", "Mask has received mail")
                })
            })
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/set", payload),
        )
        val api = JmapApi(service, json)

        val result = api.deleteMaskedEmails("tok", listOf("m1", "m2", "m3")).getOrThrow()

        assertEquals(setOf("m1", "m3"), result.succeededIds)
        assertEquals(setOf("m2"), result.failedIds)
        assertTrue(result.hasSuccesses)
        assertTrue(result.hasFailures)
    }

    @Test
    fun `deleteMaskedEmails maps jmap rateLimit notDestroyed to RateLimitedException`() = runTest {
        val payload = buildJsonObject {
            put("notDestroyed", buildJsonObject {
                put("m1", buildJsonObject {
                    put("type", "rateLimit")
                    put("description", "Too many requests")
                })
            })
        }
        val service = FakeJmapService(
            session = session("https://api.fastmail.com/jmap/api/"),
            response = methodResponse("MaskedEmail/set", payload),
        )
        val api = JmapApi(service, json)

        val result = api.deleteMaskedEmails("tok", listOf("m1"))

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is RateLimitedException)
    }

    @Test
    fun `deleteMaskedEmails reconciles timed-out chunk via MaskedEmail get instead of asserting all failed`() = runTest {
        var callIndex = 0
        val service = object : JmapService {
            override suspend fun getSession(url: String, authHeader: String): JmapSession =
                session("https://api.fastmail.com/jmap/api/")

            override suspend fun executeMethod(
                url: String,
                authHeader: String,
                request: JmapRequest,
            ): JmapResponse {
                return when (callIndex++) {
                    // Chunk 0 (m1, m2) succeeds.
                    0 -> methodResponse(
                        "MaskedEmail/set",
                        buildJsonObject {
                            put("destroyed", buildJsonArray {
                                add(JsonPrimitive("m1"))
                                add(JsonPrimitive("m2"))
                            })
                        },
                    )
                    // Chunk 1 (m3, m4) times out after server actually destroyed m3.
                    1 -> throw java.net.SocketTimeoutException("read timed out")
                    // Reconciliation MaskedEmail/get returns only m4 (m3 is gone).
                    2 -> methodResponse("MaskedEmail/get", singleGetPayload("m4"))
                    else -> error("unexpected call $callIndex")
                }
            }
        }
        val api = JmapApi(service, json)

        val result = api.deleteMaskedEmails(
            token = "tok",
            ids = listOf("m1", "m2", "m3", "m4", "m5"),
            chunkSize = 2,
        ).getOrThrow()

        assertEquals(setOf("m1", "m2", "m3"), result.succeededIds)
        assertEquals(setOf("m4", "m5"), result.failedIds)
        assertTrue(result.unknownIds.isEmpty())
    }

    @Test
    fun `deleteMaskedEmails records timed-out chunk as unknownIds when reconciliation also fails`() = runTest {
        var callIndex = 0
        val service = object : JmapService {
            override suspend fun getSession(url: String, authHeader: String): JmapSession =
                session("https://api.fastmail.com/jmap/api/")

            override suspend fun executeMethod(
                url: String,
                authHeader: String,
                request: JmapRequest,
            ): JmapResponse {
                return when (callIndex++) {
                    // Chunk 0 (m1, m2) succeeds.
                    0 -> methodResponse(
                        "MaskedEmail/set",
                        buildJsonObject {
                            put("destroyed", buildJsonArray {
                                add(JsonPrimitive("m1"))
                                add(JsonPrimitive("m2"))
                            })
                        },
                    )
                    // Chunk 1 (m3, m4) times out.
                    1 -> throw java.net.SocketTimeoutException("read timed out")
                    // Reconciliation MaskedEmail/get also times out.
                    2 -> throw java.net.SocketTimeoutException("reconcile timed out")
                    else -> error("unexpected call $callIndex")
                }
            }
        }
        val api = JmapApi(service, json)

        val result = api.deleteMaskedEmails(
            token = "tok",
            ids = listOf("m1", "m2", "m3", "m4", "m5"),
            chunkSize = 2,
        ).getOrThrow()

        assertEquals(setOf("m1", "m2"), result.succeededIds)
        // Unsent chunk 2 (m5) is known not to have run; timed-out chunk 1 (m3, m4) is unknown, not failed.
        assertEquals(setOf("m5"), result.failedIds)
        assertEquals(setOf("m3", "m4"), result.unknownIds)
        assertTrue(result.hasUnknowns)
    }

    @Test
    fun `deleteMaskedEmails returns unknownIds even with zero successes when first chunk and reconciliation time out`() = runTest {
        var callIndex = 0
        val service = object : JmapService {
            override suspend fun getSession(url: String, authHeader: String): JmapSession =
                session("https://api.fastmail.com/jmap/api/")

            override suspend fun executeMethod(
                url: String,
                authHeader: String,
                request: JmapRequest,
            ): JmapResponse {
                return when (callIndex++) {
                    // Chunk 0 (m1, m2) times out.
                    0 -> throw java.net.SocketTimeoutException("read timed out")
                    // Reconciliation MaskedEmail/get also times out.
                    1 -> throw java.net.SocketTimeoutException("reconcile timed out")
                    else -> error("unexpected call $callIndex (m3 must remain undispatched)")
                }
            }
        }
        val api = JmapApi(service, json)

        val result = api.deleteMaskedEmails(
            token = "tok",
            ids = listOf("m1", "m2", "m3"),
            chunkSize = 2,
        ).getOrThrow()

        assertEquals(2, callIndex)
        assertTrue(result.succeededIds.isEmpty())
        assertEquals(setOf("m1", "m2"), result.unknownIds)
        assertEquals(setOf("m3"), result.failedIds)
        assertTrue(result.hasUnknowns)
    }

    @Test
    fun `deleteMaskedEmail reconciles timed-out response when server already destroyed mask`() = runTest {
        var callIndex = 0
        val service = object : JmapService {
            override suspend fun getSession(url: String, authHeader: String): JmapSession =
                session("https://api.fastmail.com/jmap/api/")

            override suspend fun executeMethod(
                url: String,
                authHeader: String,
                request: JmapRequest,
            ): JmapResponse {
                return when (callIndex++) {
                    0 -> throw java.net.SocketTimeoutException("read timed out")
                    1 -> methodResponse(
                        "MaskedEmail/get",
                        buildJsonObject {
                            put("state", "s3")
                            put("list", buildJsonArray {})
                            put("notFound", buildJsonArray { add(JsonPrimitive("m1")) })
                        },
                    )
                    else -> error("unexpected call $callIndex")
                }
            }
        }
        val api = JmapApi(service, json)

        assertTrue(api.deleteMaskedEmail("tok", "m1").isSuccess)
    }
}
