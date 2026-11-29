package dev.rnett.sources.mcp.normalization

import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import org.ossreviewtoolkit.model.Identifier
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NormalizationGoldenTest {
    @TempDir
    lateinit var tempDir: Path

    private val step = TargetedPruningStep()

    @Test
    fun goPruningGoldenPrunable() = runTest {
        // Input is the retained (unpruned) tree, expected is the prunable (pruned) golden
        val retainedLines = readFixture("/normalization/golden/go-sum-prunable/go-sum-retained.tree")
        val prunedLines = readFixture("/normalization/golden/go-sum-prunable/go-sum-prunable.tree")
        materialize(retainedLines, tempDir)
        step.apply(
            NormalizationContext(
                workDir = tempDir,
                packageId = Identifier("Go", "", "example", "1.0.0"),
                ecosystem = Ecosystem.GO,
                provenance = ProvenanceKind.ARTIFACT,
                vcsSubdirectory = null,
            ),
        )
        val actual = snapshot(tempDir)
        assertEquals(prunedLines.filter { it.isNotBlank() }.sorted(), actual, "GO pruned golden should be byte-exact")
        // GO pruning removes bin/obj/vendor but retains go.mod and go.sum; verify go.sum is retained
        assertTrue(Files.exists(tempDir.resolve("go.sum")), "go.sum should be retained after GO pruning")
        assertTrue(prunedLines.any { it == "F|go.sum|h1:abc" }, "pruned golden should document retained go.sum")
        assertTrue(actual.any { it == "F|go.sum|h1:abc" }, "actual snapshot should retain go.sum")
    }

    @Test
    fun goPruningGoldenRetained() = runTest {
        val retainedLines = readFixture("/normalization/golden/go-sum-prunable/go-sum-retained.tree")
        materialize(retainedLines, tempDir)
        step.apply(
            NormalizationContext(
                workDir = tempDir,
                packageId = Identifier("Go", "", "example", "1.0.0"),
                ecosystem = Ecosystem.UNKNOWN,
                provenance = ProvenanceKind.ARTIFACT,
                vcsSubdirectory = null,
            ),
        )
        val actual = snapshot(tempDir)
        assertEquals(retainedLines.filter { it.isNotBlank() }.sorted(), actual, "GO retained golden should be byte-exact when ecosystem UNKNOWN")
    }

    @Test
    fun pythonPruningGoldenConditional() = runTest {
        // Python pruning is conditional on toolchain availability per spec; still provide fixtures.
        val prunableLines = readFixture("/normalization/golden/python-pruning/python-dist-prunable.tree")
        val retainedLines = readFixture("/normalization/golden/python-pruning/python-dist-retained.tree")
        // Verify fixtures are byte-exact and non-empty
        assertTrue(prunableLines.isNotEmpty(), "python prunable golden should be non-empty")
        assertTrue(retainedLines.isNotEmpty(), "python retained golden should be non-empty")
        assertTrue(prunableLines != retainedLines, "prunable and retained goldens should differ")

        // Materialize retained (unpruned) as input, apply PYTHON pruning, compare to prunable
        materialize(retainedLines, tempDir)
        step.apply(
            NormalizationContext(
                workDir = tempDir,
                packageId = Identifier("PIP", "", "example", "1.0.0"),
                ecosystem = Ecosystem.PYTHON,
                provenance = ProvenanceKind.ARTIFACT,
                vcsSubdirectory = null,
            ),
        )
        val actualPruned = snapshot(tempDir)
        assertEquals(prunableLines.filter { it.isNotBlank() }.sorted(), actualPruned, "Python pruned golden should be byte-exact")
    }

    @Test
    fun pythonRetainedGoldenUnchanged() = runTest {
        val retainedLines = readFixture("/normalization/golden/python-pruning/python-dist-retained.tree")
        materialize(retainedLines, tempDir)
        step.apply(
            NormalizationContext(
                workDir = tempDir,
                packageId = Identifier("PIP", "", "example", "1.0.0"),
                ecosystem = Ecosystem.UNKNOWN,
                provenance = ProvenanceKind.ARTIFACT,
                vcsSubdirectory = null,
            ),
        )
        val actual = snapshot(tempDir)
        assertEquals(retainedLines.filter { it.isNotBlank() }.sorted(), actual, "Python retained golden should remain unchanged for UNKNOWN ecosystem")
    }

    private fun readFixture(resourcePath: String): List<String> =
        requireNotNull(javaClass.getResourceAsStream(resourcePath)) {
            "Missing golden fixture: $resourcePath"
        }.bufferedReader().use { it.readLines() }

    private fun materialize(entries: List<String>, root: Path) {
        entries.filter { it.isNotBlank() }.forEach { entry ->
            val parts = entry.split('|', limit = 3)
            val path = root.resolve(parts[1])
            when (parts[0]) {
                "D" -> path.createDirectories()
                "F" -> {
                    path.parent.createDirectories()
                    path.writeText(parts.getOrElse(2) { "" })
                }
                else -> error("Unsupported golden fixture entry: $entry")
            }
        }
    }

    private fun snapshot(root: Path): List<String> = Files.walk(root).use { paths ->
        paths
            .filter { it != root }
            .map { path ->
                val relative = root.relativize(path).toString().replace('\\', '/')
                if (Files.isDirectory(path)) "D|$relative" else "F|$relative|${path.readText()}"
            }
            .sorted()
            .toList()
    }
}
