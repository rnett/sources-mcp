package dev.rnett.sources.mcp.normalization

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.model.Identifier
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class MonorepoIsolationStepTest {
    @TempDir
    lateinit var tempDir: Path

    private val step = MonorepoIsolationStep()

    @Test
    fun vcsSubdirectoryIsIsolatedToWorkRoot() = runTest {
        tempDir.resolve("README.md").writeText("monorepo")
        tempDir.resolve("packages/core/src").createDirectories().resolve("Core.kt").writeText("core")

        step.apply(context(ProvenanceKind.VCS, "packages/core"))

        assertTrue(tempDir.resolve("src/Core.kt").exists(), "Selected package contents should be moved to the work root")
        assertFalse(tempDir.resolve("packages").exists(), "The original monorepo hierarchy should be removed")
        assertFalse(tempDir.resolve("README.md").exists(), "Files outside the selected package should be excluded")
    }

    @Test
    fun vcsWithoutSubdirectoryIsUnchanged() = runTest {
        val source = tempDir.resolve("source.kt").also { it.writeText("source") }

        step.apply(context(ProvenanceKind.VCS, null))

        assertTrue(source.exists(), "VCS source without a subdirectory should remain unchanged")
    }

    @Test
    fun artifactWithSubdirectoryIsUnchanged() = runTest {
        val nested = tempDir.resolve("packages/core").createDirectories().resolve("source.kt").also { it.writeText("source") }

        step.apply(context(ProvenanceKind.ARTIFACT, "packages/core"))

        assertTrue(nested.exists(), "Artifact provenance must not isolate a VCS subdirectory")
    }

    @Test
    fun nestedVcsSubdirectoryIsIsolated() = runTest {
        tempDir.resolve("packages/core/lib").createDirectories().resolve("api.kt").writeText("api")

        step.apply(context(ProvenanceKind.VCS, "packages/core/lib"))

        assertTrue(tempDir.resolve("api.kt").exists(), "Deeply nested package contents should be hoisted")
        assertTrue(tempDir.resolve("api.kt").readText() == "api")
        assertFalse(tempDir.resolve("packages").exists(), "Nested source hierarchy should be removed")
    }

    @Test
    fun blankSubdirectoryIsNoOp() = runTest {
        val source = tempDir.resolve("source.kt").also { it.writeText("source") }

        step.apply(context(ProvenanceKind.VCS, "   "))

        assertTrue(source.exists(), "Blank subdirectory should be treated as no-op")
    }

    @Test
    fun dotDotTraversalIsRejected() = runTest {
        assertFailsWith<IllegalArgumentException> {
            step.apply(context(ProvenanceKind.VCS, "../etc"))
        }
    }

    @Test
    fun absolutePathIsRejected() = runTest {
        assertFailsWith<IllegalArgumentException> {
            step.apply(context(ProvenanceKind.VCS, "/absolute/path"))
        }
    }

    @Test
    fun subdirectoryEqualToWorkDirIsRejected() = runTest {
        val source = tempDir.resolve("source.kt").also { it.writeText("source") }

        assertFailsWith<IllegalArgumentException> {
            step.apply(context(ProvenanceKind.VCS, "."))
        }

        assertTrue(source.exists(), "Source should still exist after rejected call")
    }

    @Test
    fun nonexistentSubdirectoryIsGracefulNoOp() = runTest {
        val source = tempDir.resolve("source.kt").also { it.writeText("source") }

        step.apply(context(ProvenanceKind.VCS, "does/not/exist"))

        assertTrue(source.exists(), "Nonexistent VCS subdirectory should leave tree unchanged")
    }
    private fun context(provenance: ProvenanceKind, vcsSubdirectory: String?) = NormalizationContext(
        workDir = tempDir,
        packageId = Identifier("NPM", "", "example", "1.0.0"),
        ecosystem = Ecosystem.NPM,
        provenance = provenance,
        vcsSubdirectory = vcsSubdirectory,
    )
}
