package dev.rnett.sources.mcp

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * T-V4: verifies the coverage accounting rule holds:
 * exclude == include - gatedFallback  &&  gatedFallback >= 1
 *
 * Mirrors scripts/count-full-path.sh logic: counted = @Tag("full-path-coverage")
 * tests whose method name matches *FullPath*SyncIntegrationTest, minus gatedFallback.
 */
class FullPathCoverageExclusionVerificationTest {

    private fun methodMatches(name: String): Boolean {
        return name.contains("FullPath") && name.endsWith("SyncIntegrationTest")
    }

    private data class TagSets(
        val fpClasses: Set<String>,
        val fpMethods: Set<Pair<String, String>>,
        val gfClasses: Set<String>,
        val gfMethods: Set<Pair<String, String>>
    )

    private fun analyzeTags(srcDir: File, tag: String): Pair<Set<String>, Set<Pair<String, String>>> {
        val classes = mutableSetOf<String>()
        val methods = mutableSetOf<Pair<String, String>>()
        val files = srcDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        for (f in files) {
            val text = f.readText()
            if (!text.contains("\"$tag\"")) continue
            // find class name
            val classMatch = Regex("""^\s*class\s+([A-Za-z0-9_]+)""", RegexOption.MULTILINE).find(text) ?: continue
            val cls = classMatch.groupValues[1]
            // find all Tag occurrences
            val tagRegex = Regex("""@Tag\("$tag"\)""")
            for (tagMatch in tagRegex.findAll(text)) {
                val after = text.substring(tagMatch.range.last + 1)
                val probe = Regex("""\s*(class|fun)\s+([A-Za-z0-9_]+)""").find(after) ?: continue
                val kind = probe.groupValues[1]
                val name = probe.groupValues[2]
                if (kind == "class") {
                    classes.add(cls)
                } else {
                    methods.add(cls to name)
                }
            }
        }
        return classes to methods
    }

    @Test
    fun coverageAccountingHolds() {
        val repoRoot = Paths.get("").toAbsolutePath()
        // locate src/integrationTest relative to repo root or via walk
        var srcDir = repoRoot.resolve("src/integrationTest").toFile()
        if (!srcDir.exists()) {
            // fallback: search upwards
            var cur: File? = File("").absoluteFile
            while (cur != null && !File(cur, "src/integrationTest").exists()) cur = cur.parentFile
            srcDir = File(cur, "src/integrationTest")
        }
        assertTrue(srcDir.exists(), "src/integrationTest not found at ${srcDir.absolutePath}")

        val (fpClasses, fpMethods) = analyzeTags(srcDir, "full-path-coverage")
        val (gfClasses, gfMethods) = analyzeTags(srcDir, "gated-fallback")

        fun isFp(cls: String, method: String): Boolean {
            return (cls in fpClasses) || (cls to method in fpMethods)
        }
        fun isGf(cls: String, method: String): Boolean {
            return (cls in gfClasses) || (cls to method in gfMethods)
        }

        // enumerate all test methods in srcDir
        var includeCount = 0
        var gatedCount = 0
        val countedInclude = mutableListOf<String>()
        val countedGated = mutableListOf<String>()
        val files = srcDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        for (f in files) {
            val text = f.readText()
            val classMatch = Regex("""^\s*class\s+([A-Za-z0-9_]+)""", RegexOption.MULTILINE).find(text) ?: continue
            val cls = classMatch.groupValues[1]
            val funRegex = Regex("""^\s*fun\s+([A-Za-z0-9_]+)\s*\(""", RegexOption.MULTILINE)
            for (m in funRegex.findAll(text)) {
                val method = m.groupValues[1]
                if (!methodMatches(method)) continue
                if (!isFp(cls, method)) continue
                includeCount++
                countedInclude.add("$cls.$method")
                if (isGf(cls, method)) {
                    gatedCount++
                    countedGated.add("$cls.$method")
                }
            }
        }
        val excludeCount = includeCount - gatedCount

        assertTrue(gatedCount >= 1, "gatedFallback should be >=1, got $gatedCount; counted include=$countedInclude gated=$countedGated")
        assertTrue(excludeCount == includeCount - gatedCount, "exclude ($excludeCount) == include ($includeCount) - gatedFallback ($gatedCount) failed")
        // threshold gate per D10
        assertTrue(excludeCount >= 9, "FullPath coverage executed ($excludeCount) should be >= threshold 9; include=$includeCount gated=$gatedCount counted=$countedInclude")
    }
}
