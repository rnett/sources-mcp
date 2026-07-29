package dev.rnett.sources.mcp.normalization

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.model.Identifier
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VcsBlacklistStepTest {
    @TempDir
    lateinit var tempDir: Path

    private val step = VcsBlacklistStep()

    @Test
    fun removesEveryVcsBlacklistCategory() = runTest {
        val blacklisted = listOf(
            "docs/guide.md",
            "examples/sample.kt",
            "test-data/input.json",
            "scripts/release.sh",
            "assets/logo.txt",
            "Cargo.lock",
        )
        blacklisted.forEach(::createFile)
        createFile("src/main.kt")

        step.apply(context(ProvenanceKind.VCS))

        blacklisted.forEach { path ->
            assertFalse(tempDir.resolve(path).exists(), "Blacklisted VCS entry should be removed: $path")
        }
        assertTrue(tempDir.resolve("src/main.kt").exists(), "Library sources should be preserved")
    }

    @Test
    fun removesBlacklistedDirectoriesAtNestedLevels() = runTest {
        createFile("module/fixtures/data.json")
        createFile("module/src/api.kt")

        step.apply(context(ProvenanceKind.VCS))

        assertFalse(tempDir.resolve("module/fixtures").exists(), "Nested blacklist directories should be removed")
        assertTrue(tempDir.resolve("module/src/api.kt").exists(), "Nested source directories should be preserved")
    }

    @Test
    fun artifactProvenanceSkipsBlacklist() = runTest {
        createFile("examples/sample.kt")
        createFile("package-lock.json")

        step.apply(context(ProvenanceKind.ARTIFACT))

        assertTrue(tempDir.resolve("examples/sample.kt").exists(), "Artifact examples should not be blacklisted")
        assertTrue(tempDir.resolve("package-lock.json").exists(), "Artifact lockfiles should not be blacklisted")
    }

    private fun createFile(relativePath: String) {
        val path = tempDir.resolve(relativePath)
        path.parent.createDirectories()
        path.writeText(relativePath)
    }

    private fun context(provenance: ProvenanceKind) = NormalizationContext(
        workDir = tempDir,
        packageId = Identifier("Git", "", "example", "1.0.0"),
        ecosystem = Ecosystem.JVM,
        provenance = provenance,
        vcsSubdirectory = null,
    )
}
