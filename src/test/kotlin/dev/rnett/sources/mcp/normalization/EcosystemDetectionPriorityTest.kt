package dev.rnett.sources.mcp.normalization

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import org.ossreviewtoolkit.model.Identifier
import kotlin.test.assertEquals

class EcosystemDetectionPriorityTest {
    @TempDir
    lateinit var tempDir: Path

    private val step = EcosystemDetectionStep()

    @Test
    fun jvmWinsOverNpm() = runTest {
        createFile("pom.xml", "<project/>")
        createFile("package.json", "{}")
        assertDetected(Ecosystem.JVM)
    }

    @Test
    fun jvmWinsOverPythonAndGo() = runTest {
        createFile("build.gradle", "")
        createFile("requirements.txt", "")
        createFile("go.mod", "module example")
        assertDetected(Ecosystem.JVM)
    }

    @Test
    fun npmWinsOverPython() = runTest {
        createFile("package.json", "{}")
        createFile("requirements.txt", "requests==1.0")
        assertDetected(Ecosystem.NPM)
    }

    @Test
    fun npmWinsOverCargoAndGo() = runTest {
        createFile("package.json", "{}")
        createFile("Cargo.toml", "[package]")
        createFile("go.mod", "module example")
        assertDetected(Ecosystem.NPM)
    }

    @Test
    fun pythonWinsOverCargo() = runTest {
        createFile("setup.py", "")
        createFile("Cargo.toml", "[package]")
        assertDetected(Ecosystem.PYTHON)
    }

    @Test
    fun pythonWinsOverGo() = runTest {
        createFile("pyproject.toml", "")
        createFile("go.mod", "module example")
        assertDetected(Ecosystem.PYTHON)
    }

    @Test
    fun cargoWinsOverGo() = runTest {
        createFile("Cargo.toml", "[package]")
        createFile("go.mod", "module example")
        assertDetected(Ecosystem.CARGO)
    }

    @Test
    fun goDetectedWhenOnlyGoPresent() = runTest {
        createFile("go.mod", "module example")
        assertDetected(Ecosystem.GO)
    }

    @Test
    fun unknownWhenNoManifest() = runTest {
        createFile("README.md", "hello")
        assertDetected(Ecosystem.UNKNOWN)
    }

    @Test
    fun priorityRespectsSimilarMarkers() = runTest {
        // All Python markers map to PYTHON; ensure priority still holds vs GO
        createFile("setup.cfg", "")
        createFile("go.mod", "module example")
        assertDetected(Ecosystem.PYTHON)
    }

    @Test
    fun detectsOneLevelDeepWithPriority() = runTest {
        // Root has no manifest, but subdirectory has both NPM and GO; NPM should win via one-level-deep scan
        tempDir.resolve("subdir").createDirectories()
        tempDir.resolve("subdir/package.json").writeText("{}")
        tempDir.resolve("subdir/go.mod").writeText("module example")
        assertDetected(Ecosystem.NPM)
    }

    @Test
    fun rootTakesPrecedenceOverNested() = runTest {
        // Root GO should be detected even if nested has JVM
        createFile("go.mod", "module example")
        tempDir.resolve("nested").createDirectories()
        tempDir.resolve("nested/pom.xml").writeText("<project/>")
        assertDetected(Ecosystem.GO)
    }

    private suspend fun assertDetected(expected: Ecosystem) {
        val ctx = NormalizationContext(
            workDir = tempDir,
            packageId = Identifier("Unknown", "", "example", "1.0.0"),
            ecosystem = Ecosystem.UNKNOWN,
            provenance = ProvenanceKind.ARTIFACT,
            vcsSubdirectory = null,
        )
        val result = step.apply(ctx)
        assertEquals(expected, result.ecosystem, "Expected $expected but got ${result.ecosystem} with files: ${tempDir.toFile().listFiles()?.map { it.name }}")
    }

    private fun createFile(relative: String, content: String) {
        val path = tempDir.resolve(relative)
        path.parent.createDirectories()
        path.writeText(content)
    }
}
