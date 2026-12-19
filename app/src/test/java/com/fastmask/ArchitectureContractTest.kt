package com.fastmask

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Automated architecture guardrails for FastMask's layer boundaries and main-thread hygiene.
 */
class ArchitectureContractTest {
    private val mainJavaDir: File by lazy {
        val candidates = listOf(File("src/main/java"), File("app/src/main/java"))
        candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate app/src/main/java from ${File(".").absolutePath}")
    }

    private fun kotlinFilesIn(relativePackagePath: String): List<File> {
        val root = File(mainJavaDir, relativePackagePath)
        assertTrue("Expected directory to exist: ${root.path}", root.isDirectory)
        return root
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .toList()
    }

    private fun importsOf(file: File): List<String> =
        file
            .readLines()
            .map { it.trim() }
            .filter { it.startsWith("import ") }
            .map { it.removePrefix("import ").substringBefore(" as ").trim() }

    private fun stripComments(source: String): String {
        val withoutBlock = source.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        return withoutBlock.lines().joinToString("\n") { line -> line.substringBefore("//") }
    }

    @Test
    fun `app main contains zero runBlocking calls`() {
        val runBlockingCall = Regex("\\brunBlocking\\s*[({<]")
        val violations =
            kotlinFilesIn("com/fastmask").mapNotNull { file ->
                val code = stripComments(file.readText())
                val hasImport = importsOf(file).any { it == "kotlinx.coroutines.runBlocking" }
                val hasCall = runBlockingCall.containsMatchIn(code)
                if (hasImport || hasCall) file.relativeTo(mainJavaDir).path else null
            }

        assertTrue(
            "Found forbidden runBlocking usage in app/src/main: $violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun `SettingsViewModel does not import com_fastmask_data`() {
        val file = File(mainJavaDir, "com/fastmask/ui/settings/SettingsViewModel.kt")
        assertTrue("Expected ${file.path} to exist", file.isFile)

        val forbidden = importsOf(file).filter { it.startsWith("com.fastmask.data.") }
        assertTrue(
            "SettingsViewModel must depend on domain interfaces, not com.fastmask.data.*: $forbidden",
            forbidden.isEmpty(),
        )
    }

    @Test
    fun `domain layer does not import android_app_Activity or Android framework types`() {
        val violations =
            kotlinFilesIn("com/fastmask/domain").flatMap { file ->
                importsOf(file)
                    .filter { it == "android.app.Activity" || it.startsWith("android.") }
                    .map { imp -> "${file.relativeTo(mainJavaDir).path}: $imp" }
            }

        assertTrue(
            "Domain layer must not import Android framework types: $violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun `quickmask package does not import com_fastmask_ui`() {
        val violations =
            kotlinFilesIn("com/fastmask/quickmask").flatMap { file ->
                importsOf(file)
                    .filter { it.startsWith("com.fastmask.ui.") }
                    .map { imp -> "${file.relativeTo(mainJavaDir).path}: $imp" }
            }

        assertTrue(
            "quickmask must not depend on com.fastmask.ui.*: $violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun `data package declares no UiState types and does not import com_fastmask_ui`() {
        val uiStateDeclaration = Regex("\\b(class|interface|object)\\s+\\w*UiState\\b")
        val violations =
            kotlinFilesIn("com/fastmask/data").flatMap { file ->
                val rel = file.relativeTo(mainJavaDir).path
                val uiImports =
                    importsOf(file)
                        .filter { it.startsWith("com.fastmask.ui.") }
                        .map { imp -> "$rel imports $imp" }
                val uiStateTypes =
                    if (uiStateDeclaration.containsMatchIn(stripComments(file.readText()))) {
                        listOf("$rel declares a UiState type")
                    } else {
                        emptyList()
                    }
                uiImports + uiStateTypes
            }

        assertTrue(
            "data layer must not define UiState types or import com.fastmask.ui.*: $violations",
            violations.isEmpty(),
        )
    }
}
