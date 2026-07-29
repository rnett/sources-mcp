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

class TargetedPruningStepTest {
    @TempDir
    lateinit var tempDir: Path

    private val step = TargetedPruningStep()

    @Test
    fun npmWithSourceRemovesGeneratedDirectories() = runTest {
        createFile("src/index.ts")
        createFile("dist/index.js")
        createFile("lib/index.js")

        step.apply(context(Ecosystem.NPM))

        assertTrue(tempDir.resolve("src/index.ts").exists(), "NPM source should be preserved")
        assertFalse(tempDir.resolve("dist").exists(), "NPM dist should be removed when source exists")
        assertFalse(tempDir.resolve("lib").exists(), "NPM lib should be removed when source exists")
    }

    @Test
    fun transpiledOnlyNpmKeepsGeneratedDirectories() = runTest {
        createFile("dist/index.js")
        createFile("lib/index.js")

        step.apply(context(Ecosystem.NPM))

        assertTrue(tempDir.resolve("dist/index.js").exists(), "Transpiled-only NPM dist is source and should remain")
        assertTrue(tempDir.resolve("lib/index.js").exists(), "Transpiled-only NPM lib is source and should remain")
    }

    @Test
    fun pythonRemovesMetadataAndBuildOutputs() = runTest {
        createFile("example.egg-info/PKG-INFO")
        createFile("nested/example.dist-info/METADATA")
        createFile("build/generated.py")
        createFile("src/example.py")

        step.apply(context(Ecosystem.PYTHON))

        assertFalse(tempDir.resolve("example.egg-info").exists(), "Python egg-info should be removed")
        assertFalse(tempDir.resolve("nested/example.dist-info").exists(), "Nested Python dist-info should be removed")
        assertFalse(tempDir.resolve("build").exists(), "Python build output should be removed")
        assertTrue(tempDir.resolve("src/example.py").exists(), "Python source should remain")
    }

    @Test
    fun cargoRemovesTargetAndLockfile() = runTest {
        createFile("target/debug/library.rlib")
        createFile("Cargo.lock")
        createFile("src/lib.rs")

        step.apply(context(Ecosystem.CARGO))

        assertFalse(tempDir.resolve("target").exists(), "Cargo target should be removed")
        assertFalse(tempDir.resolve("Cargo.lock").exists(), "Cargo lockfile should be removed")
        assertTrue(tempDir.resolve("src/lib.rs").exists(), "Cargo source should remain")
    }

    @Test
    fun jvmRemovesBuildOutputDirectories() = runTest {
        listOf("build", "out", "target", "bin", "classes").forEach { createFile("$it/output.class") }
        createFile("src/main/kotlin/Api.kt")

        step.apply(context(Ecosystem.JVM))

        listOf("build", "out", "target", "bin", "classes").forEach { directory ->
            assertFalse(tempDir.resolve(directory).exists(), "JVM output directory should be removed: $directory")
        }
        assertTrue(tempDir.resolve("src/main/kotlin/Api.kt").exists(), "JVM source should remain")
    }

    @Test
    fun goRemovesGeneratedAndVendoredDirectories() = runTest {
        listOf("bin", "obj", "vendor").forEach { createFile("$it/output.go") }
        createFile("pkg/api.go")

        step.apply(context(Ecosystem.GO))

        listOf("bin", "obj", "vendor").forEach { directory ->
            assertFalse(tempDir.resolve(directory).exists(), "Go pruned directory should be removed: $directory")
        }
        assertTrue(tempDir.resolve("pkg/api.go").exists(), "Go source should remain")
    }

    @Test
    fun unknownEcosystemIsUnchanged() = runTest {
        createFile("build/output.bin")

        step.apply(context(Ecosystem.UNKNOWN))

        assertTrue(tempDir.resolve("build/output.bin").exists(), "Unknown ecosystems should not be pruned")
    }

    private fun createFile(relativePath: String) {
        val path = tempDir.resolve(relativePath)
        path.parent.createDirectories()
        path.writeText(relativePath)
    }

    private fun context(ecosystem: Ecosystem) = NormalizationContext(
        workDir = tempDir,
        packageId = Identifier("Unknown", "", "example", "1.0.0"),
        ecosystem = ecosystem,
        provenance = ProvenanceKind.ARTIFACT,
        vcsSubdirectory = null,
    )
}
