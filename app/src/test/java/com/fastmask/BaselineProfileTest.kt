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

    private fun locateAppDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return when {
            File(cwd, "src/main/AndroidManifest.xml").isFile -> cwd
            File(cwd, "app/src/main/AndroidManifest.xml").isFile -> File(cwd, "app")
            else -> error("Could not locate app/ directory from ${cwd.absolutePath}")
        }
    }
}
