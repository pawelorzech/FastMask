package com.fastmask

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Automated architecture guardrails for FastMask's layer boundaries, main-thread hygiene,
 * non-UI isolation from Compose/UI, and circular package dependency ratchets.
 */
class ArchitectureContractTest {

    private val appDir: File by lazy { locateAppDir() }
    private val mainJavaDir: File by lazy { File(appDir, "src/main/java") }
    private val fastmaskPackageDir: File by lazy { File(mainJavaDir, "com/fastmask") }

    private fun kotlinFilesIn(relativePackagePath: String): List<File> {
        val root = File(mainJavaDir, relativePackagePath)
        assertTrue("Expected directory to exist: ${root.path}", root.isDirectory)
        return root.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }.toList()
    }

    private fun importsOf(file: File): List<String> =
        file.readLines()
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
        val violations = kotlinFilesIn("com/fastmask").mapNotNull { file ->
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
    fun `ui package does not import com_fastmask_data`() {
        val violations = kotlinFilesIn("com/fastmask/ui").flatMap { file ->
            importsOf(file)
                .filter { it.startsWith("com.fastmask.data.") }
                .map { imp -> "${file.relativeTo(mainJavaDir).path}: $imp" }
        }

        assertTrue(
            "UI layer must depend on domain interfaces, not com.fastmask.data.*: $violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun `domain layer does not import android_app_Activity or Android framework types`() {
        val violations = kotlinFilesIn("com/fastmask/domain").flatMap { file ->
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
        val violations = kotlinFilesIn("com/fastmask/quickmask").flatMap { file ->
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
        val violations = kotlinFilesIn("com/fastmask/data").flatMap { file ->
            val rel = file.relativeTo(mainJavaDir).path
            val uiImports = importsOf(file)
                .filter { it.startsWith("com.fastmask.ui.") }
                .map { imp -> "$rel imports $imp" }
            val uiStateTypes = if (uiStateDeclaration.containsMatchIn(stripComments(file.readText()))) {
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

    @Test
    fun `ui_adaptive package has zero internal com_fastmask imports`() {
        val violations = kotlinFilesIn("com/fastmask/ui/adaptive").flatMap { file ->
            importsOf(file)
                .filter { it.startsWith("com.fastmask.") }
                .map { imp -> "${file.relativeTo(mainJavaDir).path}: $imp" }
        }

        assertTrue(
            "ui.adaptive must remain a leaf package with zero com.fastmask.* imports: $violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun `ui_routes package does not import com_fastmask_ui`() {
        val violations = kotlinFilesIn("com/fastmask/ui/routes").flatMap { file ->
            importsOf(file)
                .filter { it.startsWith("com.fastmask.ui.") }
                .map { imp -> "${file.relativeTo(mainJavaDir).path}: $imp" }
        }

        assertTrue(
            "ui.routes must remain a leaf route contract without com.fastmask.ui.* imports: $violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun nonUiPackagesNeverDependOnUiOrCompose() {
        val nonUiPackages = fastmaskPackageDir
            .listFiles()
            ?.filter { it.isDirectory && it.name != "ui" }
            ?.map { it.name }
            .orEmpty()
            .sorted()

        val violationsByKey = linkedMapOf<String, String>()
        for (pkg in nonUiPackages) {
            val dir = File(fastmaskPackageDir, pkg)
            for (file in dir.walkTopDown().filter { it.extension == "kt" }.sortedBy { it.invariantSeparatorsPath }) {
                val relativePath = file.relativeTo(fastmaskPackageDir).invariantSeparatorsPath
                file.readLines().forEachIndexed { idx, line ->
                    val trimmed = line.substringBefore("//").trim()
                    if (trimmed.startsWith("import com.fastmask.ui.") ||
                        trimmed.startsWith("import androidx.compose.")
                    ) {
                        val key = "$relativePath -> $trimmed"
                        violationsByKey[key] = "$relativePath:${idx + 1}: $trimmed"
                    }
                }
            }
        }

        assertMatchesAllowlist(
            rule = "Non-UI packages must not depend on UI/Compose",
            actual = violationsByKey,
            allowed = LEGACY_NON_UI_IMPORTS,
        )
    }

    @Test
    fun topLevelPackagesHaveNoCircularDependencies() {
        val cyclicEdges = findCyclicPackageEdges(
            pkgRegex = Regex("""^package\s+com\.fastmask\.([a-z0-9_]+)"""),
            importRegex = Regex("""^import\s+com\.fastmask\.([a-z0-9_]+)\."""),
        )
        assertMatchesAllowlist(
            rule = "Top-level packages must have no circular dependencies",
            actual = cyclicEdges.associateWith { it },
            allowed = LEGACY_TOP_LEVEL_CYCLIC_EDGES,
        )
    }

    @Test
    fun secondLevelPackagesHaveNoCircularDependencies() {
        val cyclicEdges = findCyclicPackageEdges(
            pkgRegex = Regex("""^package\s+com\.fastmask\.([a-z0-9_]+(?:\.[a-z0-9_]+)?)"""),
            importRegex = Regex("""^import\s+com\.fastmask\.([a-z0-9_]+(?:\.[a-z0-9_]+)?)\."""),
        )
        assertMatchesAllowlist(
            rule = "Second-level packages must have no circular dependencies",
            actual = cyclicEdges.associateWith { it },
            allowed = LEGACY_SECOND_LEVEL_CYCLIC_EDGES,
        )
    }

    @Test
    fun settingsPackageFilesStayUnderLineCap() {
        val violationsByKey = linkedMapOf<String, String>()
        for (file in kotlinFilesIn("com/fastmask/ui/settings")) {
            val lineCount = file.readLines().size
            if (lineCount > MAX_SETTINGS_FILE_LINES) {
                val relativePath = file.relativeTo(fastmaskPackageDir).invariantSeparatorsPath
                violationsByKey[relativePath] =
                    "$relativePath has $lineCount lines (cap: $MAX_SETTINGS_FILE_LINES)"
            }
        }

        assertMatchesAllowlist(
            rule = "Kotlin files in com.fastmask.ui.settings must stay at or under $MAX_SETTINGS_FILE_LINES lines",
            actual = violationsByKey,
            allowed = LEGACY_OVERSIZED_SETTINGS_FILES,
        )
    }

    @Test
    fun stronglyConnectedEdgesDetectSecondCycleAddedToAllowlistedGroup() {
        // Regression test: sorted DFS back-edge enumeration misses adding c -> d when
        // a -> b -> d -> a is already allowlisted and a -> c exists, because d is already
        // finished via b before c is explored.
        val baselineGraph = mapOf(
            "a" to setOf("b", "c"),
            "b" to setOf("d"),
            "d" to setOf("a"),
        )
        val allowlist = findStronglyConnectedEdges(baselineGraph)
        assertEquals(setOf("a -> b", "b -> d", "d -> a"), allowlist)

        val graphWithSecondCycle = mapOf(
            "a" to setOf("b", "c"),
            "b" to setOf("d"),
            "c" to setOf("d"),
            "d" to setOf("a"),
        )
        val updatedEdges = findStronglyConnectedEdges(graphWithSecondCycle)
        assertEquals(
            setOf("a -> b", "a -> c", "b -> d", "c -> d", "d -> a"),
            updatedEdges,
        )

        val error = runCatching {
            assertMatchesAllowlist(
                rule = "Synthetic cycle check",
                actual = updatedEdges.associateWith { it },
                allowed = allowlist,
            )
        }.exceptionOrNull()
        assertTrue("Expected ratchet failure when adding c -> d", error is AssertionError)
        assertTrue(error?.message.orEmpty().contains("a -> c"))
        assertTrue(error?.message.orEmpty().contains("c -> d"))
    }

    @Test
    fun stronglyConnectedEdgesDetectNewChordInsideExistingCyclicGroup() {
        val baselineGraph = mapOf(
            "a" to setOf("b"),
            "b" to setOf("d"),
            "d" to setOf("a"),
        )
        val allowlist = findStronglyConnectedEdges(baselineGraph)
        assertEquals(setOf("a -> b", "b -> d", "d -> a"), allowlist)

        val graphWithChord = mapOf(
            "a" to setOf("b"),
            "b" to setOf("a", "d"),
            "d" to setOf("a"),
        )
        val updatedEdges = findStronglyConnectedEdges(graphWithChord)
        assertEquals(setOf("a -> b", "b -> a", "b -> d", "d -> a"), updatedEdges)

        val error = runCatching {
            assertMatchesAllowlist(
                rule = "Synthetic chord check",
                actual = updatedEdges.associateWith { it },
                allowed = allowlist,
            )
        }.exceptionOrNull()
        assertTrue("Expected ratchet failure when adding internal chord b -> a", error is AssertionError)
        assertTrue(error?.message.orEmpty().contains("b -> a"))
    }

    @Test
    fun stronglyConnectedEdgesIgnoreAcyclicAndBridgeEdges() {
        val graph = mapOf(
            "a" to setOf("b"),
            "b" to setOf("a", "c"),
            "c" to setOf("d"),
            "d" to setOf("c", "e"),
        )
        assertEquals(
            setOf("a -> b", "b -> a", "c -> d", "d -> c"),
            findStronglyConnectedEdges(graph),
        )
    }

    private fun findCyclicPackageEdges(pkgRegex: Regex, importRegex: Regex): Set<String> {
        val edges = mutableMapOf<String, MutableSet<String>>()
        for (file in fastmaskPackageDir.walkTopDown().filter { it.extension == "kt" }.sortedBy { it.invariantSeparatorsPath }) {
            val lines = file.readLines()
            val owner = lines.firstNotNullOfOrNull { pkgRegex.find(it.trim())?.groupValues?.get(1) } ?: continue
            val deps = edges.getOrPut(owner) { mutableSetOf() }
            for (line in lines) {
                val target = importRegex.find(line.trim())?.groupValues?.get(1) ?: continue
                if (target != owner) deps.add(target)
            }
        }
        return findStronglyConnectedEdges(edges)
    }

    /**
     * Computes all directed edges whose endpoints belong to the same strongly connected component
     * (via Tarjan's algorithm). An edge participates in at least one directed cycle iff both of its
     * endpoints lie in the same SCC, so ratcheting these edges catches any new cycle or new edge
     * added inside an existing cyclic group without traversal-order blind spots.
     */
    internal fun findStronglyConnectedEdges(edges: Map<String, Set<String>>): Set<String> {
        val nodes = (edges.keys + edges.values.flatten()).sorted()
        var nextIndex = 0
        val index = mutableMapOf<String, Int>()
        val lowlink = mutableMapOf<String, Int>()
        val onStack = mutableSetOf<String>()
        val stack = ArrayDeque<String>()
        val sccs = mutableListOf<Set<String>>()

        fun strongConnect(v: String) {
            index[v] = nextIndex
            lowlink[v] = nextIndex
            nextIndex++
            stack.addLast(v)
            onStack.add(v)

            for (w in edges[v].orEmpty().sorted()) {
                if (w !in index) {
                    strongConnect(w)
                    lowlink[v] = minOf(lowlink.getValue(v), lowlink.getValue(w))
                } else if (w in onStack) {
                    lowlink[v] = minOf(lowlink.getValue(v), index.getValue(w))
                }
            }

            if (lowlink.getValue(v) == index.getValue(v)) {
                val component = linkedSetOf<String>()
                while (true) {
                    val w = stack.removeLast()
                    onStack.remove(w)
                    component.add(w)
                    if (w == v) break
                }
                sccs.add(component)
            }
        }

        for (node in nodes) {
            if (node !in index) strongConnect(node)
        }

        val cyclicEdges = sortedSetOf<String>()
        for (scc in sccs) {
            if (scc.size > 1) {
                for (u in scc) {
                    for (v in edges[u].orEmpty()) {
                        if (v in scc) {
                            cyclicEdges.add("$u -> $v")
                        }
                    }
                }
            } else {
                val only = scc.single()
                if (only in edges[only].orEmpty()) {
                    cyclicEdges.add("$only -> $only")
                }
            }
        }
        return cyclicEdges
    }

    private fun assertMatchesAllowlist(
        rule: String,
        actual: Map<String, String>,
        allowed: Set<String>,
    ) {
        val unexpected = actual.keys - allowed
        val stale = allowed - actual.keys
        if (unexpected.isEmpty() && stale.isEmpty()) return

        val message = buildString {
            appendLine("$rule:")
            if (unexpected.isNotEmpty()) {
                appendLine("Unexpected violations:")
                for (key in unexpected.sorted()) {
                    appendLine("  - ${actual.getValue(key)}")
                }
            }
            if (stale.isNotEmpty()) {
                appendLine("Stale allowlist entries (violation resolved; remove these to tighten the ratchet):")
                for (key in stale.sorted()) {
                    appendLine("  - $key")
                }
            }
        }
        assertTrue(message, false)
    }

    private fun locateAppDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return when {
            File(cwd, "src/main/AndroidManifest.xml").isFile -> cwd
            File(cwd, "app/src/main/AndroidManifest.xml").isFile -> File(cwd, "app")
            else -> error("Could not locate app/ directory from ${cwd.absolutePath}")
        }
    }

    private companion object {
        const val MAX_SETTINGS_FILE_LINES = 400

        val LEGACY_NON_UI_IMPORTS: Set<String> = emptySet()

        val LEGACY_TOP_LEVEL_CYCLIC_EDGES: Set<String> = emptySet()

        val LEGACY_SECOND_LEVEL_CYCLIC_EDGES: Set<String> = emptySet()

        val LEGACY_OVERSIZED_SETTINGS_FILES: Set<String> = emptySet()
    }
}
