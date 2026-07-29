package dev.rnett.sources.mcp.normalization

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.model.Identifier
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.test.assertEquals

class GlobalPruningStepGoldenTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun outputMatchesGoldenDirectory() = runTest {
        val input = resourcePath("normalization/global-pruning/input")
        val expected = resourcePath("normalization/global-pruning/expected")
        copyDirectory(input, tempDir)

        GlobalPruningStep().apply(
            NormalizationContext(
                workDir = tempDir,
                packageId = Identifier("Maven", "dev.rnett", "golden", "1.0.0"),
                ecosystem = Ecosystem.JVM,
                provenance = ProvenanceKind.ARTIFACT,
                vcsSubdirectory = null,
            ),
        )

        assertEquals(snapshot(expected), snapshot(tempDir), "Pruned tree should match the golden output snapshot")
    }

    private fun resourcePath(name: String): Path = Path.of(
        requireNotNull(javaClass.classLoader.getResource(name)) { "Missing test resource: $name" }.toURI(),
    )

    private fun copyDirectory(source: Path, destination: Path) {
        Files.walk(source).use { paths ->
            paths.forEach { sourcePath ->
                val target = destination.resolve(source.relativize(sourcePath).toString())
                if (Files.isDirectory(sourcePath)) {
                    Files.createDirectories(target)
                } else {
                    Files.createDirectories(target.parent)
                    Files.copy(sourcePath, target, StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
    }

    private fun snapshot(root: Path): Map<String, String> = Files.walk(root).use { paths ->
        paths
            .filter(Files::isRegularFile)
            .toList()
            .associate { path -> root.relativize(path).toString() to Files.readString(path) }
            .toSortedMap()
    }
}
