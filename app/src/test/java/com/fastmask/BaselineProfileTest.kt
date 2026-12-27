package com.fastmask

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies that FastMask commits release Baseline Profile and Startup Profile rules
 * so CI release builds package ART profiles without needing an emulator.
 */
class BaselineProfileTest {

    private val appDir: File by lazy { locateAppDir() }

    private val baselineProfileFile: File
        get() = File(appDir, "src/release/generated/baselineProfiles/baseline-prof.txt")

    private val startupProfileFile: File
        get() = File(appDir, "src/release/generated/baselineProfiles/startup-prof.txt")

    @Test
    fun `committed release baseline profile exists and includes MainActivity rules`() {
        assertTrue(
            "Expected release baseline profile at ${baselineProfileFile.path}",
            baselineProfileFile.isFile,
        )

        val rules = baselineProfileFile.readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }

        assertTrue(
            "Expected non-empty baseline profile rules in ${baselineProfileFile.path}",
            rules.isNotEmpty(),
        )
        assertTrue(
            "Expected baseline profile rules covering com/fastmask/MainActivity",
            rules.any { it.contains("com/fastmask/MainActivity") },
        )
    }

    @Test
    fun `committed release startup profile exists and is non-empty`() {
        assertTrue(
            "Expected release startup profile at ${startupProfileFile.path}",
            startupProfileFile.isFile,
        )

        val rules = startupProfileFile.readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }

        assertTrue(
            "Expected non-empty startup profile rules in ${startupProfileFile.path}",
            rules.isNotEmpty(),
        )
        assertTrue(
            "Expected startup profile rules covering com/fastmask/MainActivity",
            rules.any { it.contains("com/fastmask/MainActivity") },
        )
    }

    @Test
    fun `baseline profile generator uses stable resource tags without English text selectors`() {
        val repoRoot = appDir.parentFile
        val generatorFile = File(
            repoRoot,
            "baselineprofile/src/main/java/com/fastmask/baselineprofile/BaselineProfileGenerator.kt",
        )
        assertTrue("Expected BaselineProfileGenerator at ${generatorFile.path}", generatorFile.isFile)
        val source = generatorFile.readText()

        val forbiddenSelectors = listOf("By.text(", "By.textContains(", "By.desc(", "By.descContains(")
        val foundForbidden = forbiddenSelectors.filter { source.contains(it) }
        assertTrue(
            "BaselineProfileGenerator must use stable resource tags instead of localized text/desc selectors: $foundForbidden",
            foundForbidden.isEmpty(),
        )

        val requiredTags = listOf(
            "login_screen",
            "login_try_demo",
            "tutorial_overlay",
            "tutorial_skip",
            "email_list_screen",
            "mask_list",
            "create_mask_fab",
            "mask_list_row_",
            "create_email_screen",
            "email_detail_screen",
        )
        val missingTags = requiredTags.filterNot { source.contains("\"$it\"") }
        assertTrue(
            "BaselineProfileGenerator is missing expected resource tags: $missingTags",
            missingTags.isEmpty(),
        )

        val mainActivity = File(appDir, "src/main/java/com/fastmask/MainActivity.kt")
        assertTrue(
            "MainActivity must expose Compose testTag values via testTagsAsResourceId = true",
            mainActivity.readText().contains("testTagsAsResourceId = true"),
        )
    }

    private fun locateAppDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return when {
            File(cwd, "src/main/AndroidManifest.xml").isFile -> cwd
            File(cwd, "app/src/main/AndroidManifest.xml").isFile -> File(cwd, "app")
            else -> error("Could not locate app/ directory from ${cwd.absolutePath}")
        }
    }
}
