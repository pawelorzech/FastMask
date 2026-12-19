package com.fastmask.di

import com.fastmask.data.api.FastmailEndpoints
import com.fastmask.data.api.JmapRequest
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkModuleTest {
    @Test
    fun `provideRetrofit serializes JmapRequest and deserializes JmapResponse`() =
        runTest {
            val json = NetworkModule.provideJson()
            var capturedContentType: String? = null
            var capturedRequestBody: String? = null

            val responseJson =
                """
                {
                  "methodResponses": [
                    [
                      "MaskedEmail/get",
                      {
                        "accountId": "acc-1",
                        "state": "s1",
                        "list": []
                      },
                      "0"
                    ]
                  ],
                  "sessionState": "ignored-extra-field"
                }
                """.trimIndent()

            val client =
                OkHttpClient
                    .Builder()
                    .addInterceptor(
                        Interceptor { chain ->
                            val request = chain.request()
                            capturedContentType = request.body?.contentType()?.toString()
                            capturedRequestBody =
                                Buffer().use { buffer ->
                                    request.body?.writeTo(buffer)
                                    buffer.readUtf8()
                                }
                            Response
                                .Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(responseJson.toResponseBody("application/json".toMediaType()))
                                .build()
                        },
                    ).build()

            val retrofit = NetworkModule.provideRetrofit(client, json)
            val service = NetworkModule.provideJmapService(retrofit)

            val request =
                JmapRequest(
                    using = FastmailEndpoints.CAPABILITIES,
                    methodCalls =
                        listOf(
                            buildJsonArray {
                                add(JsonPrimitive("MaskedEmail/get"))
                                add(buildJsonObject { put("accountId", "acc-1") })
                                add(JsonPrimitive("0"))
                            },
                        ),
                )

            val response =
                service.executeMethod(
                    url = "https://api.fastmail.com/jmap/api/",
                    authHeader = "Bearer test-token",
                    request = request,
                )

            assertNotNull(capturedContentType)
            assertTrue(
                "expected application/json content type, got: $capturedContentType",
                capturedContentType!!.startsWith("application/json"),
            )

            val serialized = json.parseToJsonElement(capturedRequestBody!!).jsonObject
            assertEquals(
                FastmailEndpoints.CAPABILITIES,
                serialized["using"]!!.jsonArray.map { it.jsonPrimitive.content },
            )
            val serializedCall = serialized["methodCalls"]!!.jsonArray.single().jsonArray
            assertEquals("MaskedEmail/get", serializedCall[0].jsonPrimitive.content)
            assertEquals("acc-1", serializedCall[1].jsonObject["accountId"]!!.jsonPrimitive.content)
            assertEquals("0", serializedCall[2].jsonPrimitive.content)

            val methodResponse = response.methodResponses.single()
            assertEquals("MaskedEmail/get", methodResponse[0].jsonPrimitive.content)
            val payload = methodResponse[1] as JsonObject
            assertEquals("acc-1", payload["accountId"]!!.jsonPrimitive.content)
            assertEquals("0", methodResponse[2].jsonPrimitive.content)
        }

    @Test
    fun `provideRetrofit deserializes JmapSession ignoring unknown keys`() =
        runTest {
            val json = NetworkModule.provideJson()
            val sessionJson =
                """
                {
                  "apiUrl": "https://api.fastmail.com/jmap/api/",
                  "primaryAccounts": {
                    "https://www.fastmail.com/dev/maskedemail": "acc-1"
                  },
                  "accounts": {
                    "acc-1": {
                      "name": "user@fastmail.com",
                      "accountCapabilities": {
                        "https://www.fastmail.com/dev/maskedemail": {}
                      }
                    }
                  },
                  "username": "ignored-unknown-field"
                }
                """.trimIndent()

            val client =
                OkHttpClient
                    .Builder()
                    .addInterceptor(
                        Interceptor { chain ->
                            Response
                                .Builder()
                                .request(chain.request())
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(sessionJson.toResponseBody("application/json".toMediaType()))
                                .build()
                        },
                    ).build()

            val retrofit = NetworkModule.provideRetrofit(client, json)
            val service = NetworkModule.provideJmapService(retrofit)

            val session =
                service.getSession(
                    url = FastmailEndpoints.SESSION_URL,
                    authHeader = "Bearer test-token",
                )

            assertEquals("https://api.fastmail.com/jmap/api/", session.apiUrl)
            assertEquals(
                "acc-1",
                session.primaryAccounts[FastmailEndpoints.MASKED_EMAIL_CAPABILITY],
            )
            assertTrue(
                session.accounts
                    .getValue("acc-1")
                    .accountCapabilities
                    .containsKey(FastmailEndpoints.MASKED_EMAIL_CAPABILITY),
            )
        }
}
