package dev.rnett.sources.mcp.normalization

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.model.Identifier
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals

class EcosystemDetectionStepTest {
    @TempDir
    lateinit var tempDir: Path

    private val step = EcosystemDetectionStep()

    @Test
    fun mavenPomAtRootDetectsJvm() = runTest {
        tempDir.resolve("pom.xml").writeText("<project />")

        assertDetected(Ecosystem.JVM)
    }

    @Test
    fun jvmWinsOverNpmAtRoot() = runTest {
        tempDir.resolve("build.gradle").writeText("")
        tempDir.resolve("package.json").writeText("{}")

        assertDetected(Ecosystem.JVM)
    }

    @Test
    fun npmWinsOverPythonAtRoot() = runTest {
        tempDir.resolve("package.json").writeText("{}")
        tempDir.resolve("requirements.txt").writeText("")

        assertDetected(Ecosystem.NPM)
    }

    @Test
    fun immediateSubdirectoryIsScannedWhenRootHasNoManifest() = runTest {
        tempDir.resolve("module").createDirectories().resolve("Cargo.toml").writeText("[package]")

        assertDetected(Ecosystem.CARGO)
    }

    @Test
    fun missingManifestDetectsUnknown() = runTest {
        tempDir.resolve("nested/deeper").createDirectories().resolve("go.mod").writeText("module example")

        assertDetected(Ecosystem.UNKNOWN)
    }

    private suspend fun assertDetected(expected: Ecosystem) {
        val result = step.apply(context())

        assertEquals(expected, result.ecosystem, "Detected ecosystem should follow manifest priority and scan depth")
    }

    private fun context() = NormalizationContext(
        workDir = tempDir,
        packageId = Identifier("Unknown", "", "example", "1.0.0"),
        ecosystem = Ecosystem.UNKNOWN,
        provenance = ProvenanceKind.ARTIFACT,
        vcsSubdirectory = null,
    )
}
