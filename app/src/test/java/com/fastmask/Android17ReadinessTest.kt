package com.fastmask

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.fastmask.data.api.FastmailEndpoints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

/**
 * Verifies Android 17 (API 37) target SDK readiness:
 * - Application targets API 37 while keeping minSdk at 26.
 * - Network security config blocks cleartext traffic and trusts only system CAs
 *   (compatible with Android 17 default Certificate Transparency and ECH).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class Android17ReadinessTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `application targets Android 17 (API 37) and preserves minSdk 26`() {
        val appInfo = context.applicationInfo
        assertEquals(37, appInfo.targetSdkVersion)
        assertEquals(26, appInfo.minSdkVersion)
    }

    @Test
    fun `network security config blocks cleartext and restricts trust to system CAs`() {
        val parser = context.resources.getXml(R.xml.network_security_config)
        var currentSection: String? = null
        var sawDomainConfig = false
        var sawBaseConfig = false
        var sawDebugOverrides = false

        val domainConfigCleartext = mutableListOf<Boolean>()
        val baseConfigCleartext = mutableListOf<Boolean>()
        val configuredDomains = mutableListOf<String>()
        val domainTrustSources = mutableListOf<String>()
        val baseTrustSources = mutableListOf<String>()

        parser.use { xml ->
            var event = xml.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (xml.name) {
                        "domain-config" -> {
                            sawDomainConfig = true
                            currentSection = "domain-config"
                            val cleartext = xml.getAttributeValue(null, "cleartextTrafficPermitted")
                            assertNotNull(
                                "domain-config must explicitly declare cleartextTrafficPermitted",
                                cleartext,
                            )
                            domainConfigCleartext += cleartext.toBooleanStrict()
                        }

                        "base-config" -> {
                            sawBaseConfig = true
                            currentSection = "base-config"
                            val cleartext = xml.getAttributeValue(null, "cleartextTrafficPermitted")
                            assertNotNull(
                                "base-config must explicitly declare cleartextTrafficPermitted",
                                cleartext,
                            )
                            baseConfigCleartext += cleartext.toBooleanStrict()
                        }

                        "debug-overrides" -> {
                            sawDebugOverrides = true
                        }

                        "domain" -> {
                            val includeSubdomains = xml.getAttributeValue(null, "includeSubdomains")
                            assertEquals("false", includeSubdomains)
                            configuredDomains += xml.nextText().trim()
                        }

                        "certificates" -> {
                            val src = xml.getAttributeValue(null, "src")
                            assertNotNull("certificates element must declare src", src)
                            when (currentSection) {
                                "domain-config" -> domainTrustSources += src!!
                                "base-config" -> baseTrustSources += src!!
                            }
                        }
                    }

                    XmlPullParser.END_TAG -> {
                        if (xml.name == "domain-config" || xml.name == "base-config") {
                            currentSection = null
                        }
                    }
                }
                event = xml.next()
            }
        }

        assertTrue("Expected a <domain-config> entry", sawDomainConfig)
        assertTrue("Expected a <base-config> entry", sawBaseConfig)
        assertFalse("Must not declare <debug-overrides> in network_security_config", sawDebugOverrides)

        assertTrue(
            "All <domain-config> blocks must forbid cleartext traffic",
            domainConfigCleartext.all { !it },
        )
        assertTrue(
            "All <base-config> blocks must forbid cleartext traffic",
            baseConfigCleartext.all { !it },
        )
        assertEquals(listOf(FastmailEndpoints.API_HOST), configuredDomains)
        assertEquals(listOf("system"), domainTrustSources)
        assertEquals(listOf("system"), baseTrustSources)
    }
}
