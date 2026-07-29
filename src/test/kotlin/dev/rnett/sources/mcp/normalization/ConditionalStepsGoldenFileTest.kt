package dev.rnett.sources.mcp.normalization

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.model.Identifier
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals

class ConditionalStepsGoldenFileTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun vcsBlacklistMatchesGoldenTree() = runTest {
        assertGolden("vcs-blacklist", VcsBlacklistStep(), Ecosystem.JVM, ProvenanceKind.VCS)
    }

    @Test
    fun targetedPruningMatchesGoldenTree() = runTest {
        assertGolden("targeted-pruning", TargetedPruningStep(), Ecosystem.PYTHON, ProvenanceKind.ARTIFACT)
    }

    @Test
    fun structuralReorganizationMatchesGoldenTree() = runTest {
        assertGolden("structural-reorganization", StructuralReorganizationStep(), Ecosystem.JVM, ProvenanceKind.ARTIFACT)
    }

    private suspend fun assertGolden(
        fixture: String,
        step: NormalizationStep,
        ecosystem: Ecosystem,
        provenance: ProvenanceKind,
    ) {
        materialize(readFixture("$fixture-input.tree"), tempDir)
        step.apply(
            NormalizationContext(
                workDir = tempDir,
                packageId = Identifier("Unknown", "", fixture, "1.0.0"),
                ecosystem = ecosystem,
                provenance = provenance,
                vcsSubdirectory = null,
            ),
        )

        assertEquals(
            readFixture("$fixture-expected.tree").filter { it.isNotBlank() },
            snapshot(tempDir),
            "Normalized directory tree should match the $fixture golden fixture",
        )
    }

    private fun readFixture(name: String): List<String> =
        requireNotNull(javaClass.getResourceAsStream("/normalization/golden/$name")) {
            "Missing golden fixture: $name"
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
