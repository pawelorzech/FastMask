package com.fastmask.appfunctions

import android.app.Application
import android.content.Context
import androidx.appfunctions.AppFunctionData
import androidx.appfunctions.AppFunctionSearchSpec
import androidx.appfunctions.ExecuteAppFunctionRequest
import androidx.appfunctions.ExecuteAppFunctionResponse
import androidx.appfunctions.metadata.AppFunctionObjectTypeMetadata
import androidx.appfunctions.metadata.AppFunctionReferenceTypeMetadata
import androidx.appfunctions.testing.AppFunctionTestRule
import androidx.test.core.app.ApplicationProvider
import com.fastmask.domain.model.Session
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakeSessionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class TestAppFunctionApplication : Application(), MaskedEmailAppFunctionProvider {
    var sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT)
    var appLockSetting = FakeAppLockSetting(enabled = false)
    var maskedEmailRepository = FakeMaskedEmailRepository()

    override val maskedEmailAppFunctionHandler: MaskedEmailAppFunctionHandler
        get() = MaskedEmailAppFunctionHandler(
            sessionRepository = sessionRepository,
            appLockSetting = appLockSetting,
            maskedEmailRepository = maskedEmailRepository,
            ioDispatcher = Dispatchers.Unconfined,
        )
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestAppFunctionApplication::class)
class FastMaskAppFunctionServiceTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val testApp: TestAppFunctionApplication
        get() = ApplicationProvider.getApplicationContext()

    @get:Rule
    val appFunctionTestRule: AppFunctionTestRule by lazy { AppFunctionTestRule(context) }

    @Before
    fun resetFakes() {
        testApp.sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT)
        testApp.appLockSetting = FakeAppLockSetting(enabled = false)
        testApp.maskedEmailRepository = FakeMaskedEmailRepository()
    }

    @Test
    fun `exposes only createMaskedEmail with KDoc descriptions and optional parameters`() =
        runBlocking {
            val manager = appFunctionTestRule.getAppFunctionManager()
            val functions = manager.searchAppFunctions(
                AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
            )

            assertEquals("Only createMaskedEmail should be exposed", 1, functions.size)
            val metadata = functions.single()
            assertEquals(FastMaskAppFunctionService.FUNCTION_ID_CREATE_MASKED_EMAIL, metadata.id)

            val schemaXml = context.assets.open("fastmask_app_functions.xml")
                .bufferedReader()
                .use { it.readText() }
            assertTrue(
                "Generated schema XML should contain createMaskedEmail function ID",
                schemaXml.contains(FastMaskAppFunctionService.FUNCTION_ID_CREATE_MASKED_EMAIL),
            )
            assertTrue(
                "Generated schema XML should contain function KDoc description",
                schemaXml.contains("Creates a new enabled FastMask masked email address"),
            )

            val paramsByName = metadata.parameters.associateBy { it.name }
            assertEquals(setOf("forDomain", "description"), paramsByName.keys)
            val forDomainParam = requireNotNull(paramsByName["forDomain"])
            val descriptionParam = requireNotNull(paramsByName["description"])
            assertFalse("forDomain must be optional", forDomainParam.isRequired)
            assertFalse("description must be optional", descriptionParam.isRequired)
            assertTrue(forDomainParam.description.contains("domain", ignoreCase = true))
            assertTrue(descriptionParam.description.contains("note", ignoreCase = true))

            assertTrue(
                "Response KDoc description should be populated",
                metadata.response.description.contains("status", ignoreCase = true),
            )
            val responseRef = metadata.response.valueType as? AppFunctionReferenceTypeMetadata
            assertNotNull("Response should reference CreatedMaskResult", responseRef)
            val resultType = metadata.components.dataTypes[responseRef!!.referenceDataType]
                as? AppFunctionObjectTypeMetadata
            assertNotNull("CreatedMaskResult object metadata should be present", resultType)
            assertEquals(
                setOf("status", "email", "id", "forDomain", "description"),
                resultType!!.properties.keys,
            )
            assertTrue(resultType.description.contains("masked email", ignoreCase = true))
        }

    @Test
    fun `executes createMaskedEmail happy path end-to-end through AppFunctionManager`() =
        runBlocking {
            val manager = appFunctionTestRule.getAppFunctionManager()
            val metadata = manager.searchAppFunctions(
                AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
            ).single()

            val response = manager.executeAppFunction(
                ExecuteAppFunctionRequest(
                    targetPackageName = context.packageName,
                    functionIdentifier = metadata.id,
                    functionParameters = AppFunctionData.Builder(
                        metadata.parameters,
                        metadata.components,
                    )
                        .setString("forDomain", "shop.example.com")
                        .setString("description", "Online store")
                        .build(),
                ),
            )

            assertTrue("Expected Success response, got $response", response is ExecuteAppFunctionResponse.Success)
            val success = response as ExecuteAppFunctionResponse.Success
            val returnData = requireNotNull(
                success.returnValue.getAppFunctionData(
                    ExecuteAppFunctionResponse.Success.PROPERTY_RETURN_VALUE,
                ),
            )
            val result = returnData.deserialize(CreatedMaskResult::class.java)
            assertEquals(CreatedMaskStatus.CREATED, result.status)
            assertEquals("created@fastmail.com", result.email)
            assertEquals("created", result.id)
            assertEquals("https://shop.example.com", result.forDomain)
            assertEquals("Online store", result.description)
            assertEquals(1, testApp.maskedEmailRepository.createCalls)
        }

    @Test
    fun `fails closed when app lock is armed`() = runBlocking {
        testApp.appLockSetting = FakeAppLockSetting(enabled = true)
        val result = executeCreateMaskedEmail()

        assertEquals(CreatedMaskStatus.LOCKED, result.status)
        assertNull(result.email)
        assertNull(result.id)
        assertEquals(0, testApp.maskedEmailRepository.createCalls)
    }

    @Test
    fun `fails closed when session is signed out`() = runBlocking {
        testApp.sessionRepository = FakeSessionRepository(initial = Session.SIGNED_OUT)
        val result = executeCreateMaskedEmail()

        assertEquals(CreatedMaskStatus.SIGNED_OUT, result.status)
        assertNull(result.email)
        assertNull(result.id)
        assertEquals(0, testApp.maskedEmailRepository.createCalls)
    }

    @Test
    fun `fails closed when session is demo mode`() = runBlocking {
        testApp.sessionRepository = FakeSessionRepository(initial = Session.DEMO)
        val result = executeCreateMaskedEmail()

        assertEquals(CreatedMaskStatus.DEMO_MODE, result.status)
        assertNull(result.email)
        assertNull(result.id)
        assertEquals(0, testApp.maskedEmailRepository.createCalls)
    }

    private suspend fun executeCreateMaskedEmail(): CreatedMaskResult {
        val manager = appFunctionTestRule.getAppFunctionManager()
        val metadata = manager.searchAppFunctions(
            AppFunctionSearchSpec(packageNames = setOf(context.packageName)),
        ).single()

        val response = manager.executeAppFunction(
            ExecuteAppFunctionRequest(
                targetPackageName = context.packageName,
                functionIdentifier = metadata.id,
                functionParameters = AppFunctionData.Builder(
                    metadata.parameters,
                    metadata.components,
                ).build(),
            ),
        )
        assertTrue("Expected Success response, got $response", response is ExecuteAppFunctionResponse.Success)
        val returnData = requireNotNull(
            (response as ExecuteAppFunctionResponse.Success).returnValue.getAppFunctionData(
                ExecuteAppFunctionResponse.Success.PROPERTY_RETURN_VALUE,
            ),
        )
        return returnData.deserialize(CreatedMaskResult::class.java)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], application = TestAppFunctionApplication::class)
class FastMaskAppFunctionPreApi36CompatTest {

    @Test
    fun `app initializes cleanly on API 26 without loading API 36 AppFunctions classes`() {
        val app = ApplicationProvider.getApplicationContext<TestAppFunctionApplication>()
        assertNotNull(app.maskedEmailAppFunctionHandler)
    }
}
