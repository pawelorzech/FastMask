package com.fastmask

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Machine-enforceable architectural anti-regression checks. Runs in every unit-test gate to
 * prevent non-UI leaks into Compose/UI and circular package dependencies.
 */
class ArchitectureContractTest {
    private val appDir: File by lazy { locateAppDir() }
    private val mainJavaDir: File by lazy { File(appDir, "src/main/java/com/fastmask") }

    @Test
    fun nonUiPackagesNeverDependOnUiOrCompose() {
        val nonUiPackages = mainJavaDir
            .listFiles()
            ?.filter { it.isDirectory && it.name != "ui" }
            ?.map { it.name }
            .orEmpty()
            .sorted()

        val violationsByKey = linkedMapOf<String, String>()
        for (pkg in nonUiPackages) {
            val dir = File(mainJavaDir, pkg)
            for (file in dir.walkTopDown().filter { it.extension == "kt" }.sortedBy { it.invariantSeparatorsPath }) {
                val relativePath = file.relativeTo(mainJavaDir).invariantSeparatorsPath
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
        val cycles = findPackageCycles(
            pkgRegex = Regex("""^package\s+com\.fastmask\.([a-z0-9_]+)"""),
            importRegex = Regex("""^import\s+com\.fastmask\.([a-z0-9_]+)\."""),
        )
        assertMatchesAllowlist(
            rule = "Top-level packages must have no circular dependencies",
            actual = cycles.associateWith { it },
            allowed = LEGACY_TOP_LEVEL_CYCLES,
        )
    }

    @Test
    fun secondLevelPackagesHaveNoCircularDependencies() {
        val cycles = findPackageCycles(
            pkgRegex = Regex("""^package\s+com\.fastmask\.([a-z0-9_]+(?:\.[a-z0-9_]+)?)"""),
            importRegex = Regex("""^import\s+com\.fastmask\.([a-z0-9_]+(?:\.[a-z0-9_]+)?)\."""),
        )
        assertMatchesAllowlist(
            rule = "Second-level packages must have no circular dependencies",
            actual = cycles.associateWith { it },
            allowed = LEGACY_SECOND_LEVEL_CYCLES,
        )
    }

    private fun findPackageCycles(pkgRegex: Regex, importRegex: Regex): Set<String> {
        val edges = mutableMapOf<String, MutableSet<String>>()
        for (file in mainJavaDir.walkTopDown().filter { it.extension == "kt" }.sortedBy { it.invariantSeparatorsPath }) {
            val lines = file.readLines()
            val owner = lines.firstNotNullOfOrNull { pkgRegex.find(it.trim())?.groupValues?.get(1) } ?: continue
            val deps = edges.getOrPut(owner) { mutableSetOf() }
            for (line in lines) {
                val target = importRegex.find(line.trim())?.groupValues?.get(1) ?: continue
                if (target != owner) deps.add(target)
            }
        }

        val visiting = mutableSetOf<String>()
        val visited = mutableSetOf<String>()
        val cycles = linkedSetOf<String>()
        fun dfs(node: String, path: List<String>) {
            visiting.add(node)
            for (next in edges[node].orEmpty().sorted()) {
                if (next in visiting) {
                    val start = path.indexOf(next)
                    cycles.add((path.subList(start, path.size) + next).joinToString(" -> "))
                } else if (next !in visited) {
                    dfs(next, path + next)
                }
            }
            visiting.remove(node)
            visited.add(node)
        }
        for (node in edges.keys.sorted()) {
            if (node !in visited) dfs(node, listOf(node))
        }
        return cycles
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
        // Pre-existing non-UI imports of UI/Compose; remove entries as follow-up refactors resolve them.
        val LEGACY_NON_UI_IMPORTS: Set<String> = setOf(
            "quickmask/QuickMaskRunner.kt -> import com.fastmask.ui.common.UiErrors",
        )

        val LEGACY_TOP_LEVEL_CYCLES: Set<String> = emptySet()

        // Pre-existing second-level UI package cycles; remove entries as follow-up refactors resolve them.
        val LEGACY_SECOND_LEVEL_CYCLES: Set<String> = setOf(
            "ui.adaptive -> ui.components -> ui.adaptive",
            "ui.adaptive -> ui.create -> ui.adaptive",
            "ui.adaptive -> ui.create -> ui.navigation -> ui.adaptive",
            "ui.adaptive -> ui.create -> ui.navigation -> ui.detail -> ui.adaptive",
            "ui.adaptive -> ui.create -> ui.navigation -> ui.detail -> ui.list -> ui.adaptive",
            "ui.adaptive -> ui.create -> ui.navigation -> ui.settings -> ui.adaptive",
            "ui.common -> ui.adaptive -> ui.components -> ui.common",
            "ui.common -> ui.adaptive -> ui.create -> ui.common",
            "ui.common -> ui.adaptive -> ui.create -> ui.navigation -> ui.auth -> ui.common",
            "ui.common -> ui.adaptive -> ui.create -> ui.navigation -> ui.detail -> ui.common",
            "ui.common -> ui.adaptive -> ui.create -> ui.navigation -> ui.detail -> ui.list -> ui.common",
            "ui.common -> ui.adaptive -> ui.create -> ui.navigation -> ui.pro -> ui.common",
            "ui.common -> ui.adaptive -> ui.create -> ui.navigation -> ui.settings -> ui.common",
            "ui.common -> ui.adaptive -> ui.create -> ui.navigation -> ui.settings -> ui.lock -> ui.common",
            "ui.common -> ui.adaptive -> ui.create -> ui.navigation -> ui.welcome -> ui.common",
            "ui.create -> ui.navigation -> ui.create",
            "ui.navigation -> ui.detail -> ui.navigation",
            "ui.navigation -> ui.pro -> ui.navigation",
        )
    }
}
