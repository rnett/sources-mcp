package dev.rnett.sources.mcp

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.io.path.name
import kotlin.test.assertTrue

@Tag("full-path-coverage")
class ConanSyncIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @TempDir
    lateinit var homeDir: Path

    @Test
    fun conanFullPathSyncIntegrationTest() = runTest {
        Assumptions.assumeTrue(conanAvailable(), "conan not available; skipping")
        val projectRoot = tempDir.resolve("conan-sync")
        testProject(projectRoot) {
            conan {
                require("zlib/1.3.1")
            }
        }
        val result = FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            homeDir = homeDir.resolve("home-conan")
        )
        val manifest = result.manifest
        assertTrue(manifest.failedDependencies.isEmpty(), "no dependency should fail: " + manifest.failedDependencies)
        assertTrue(manifest.dependencies.any { it.ecosystem == "Conan" && it.name == "zlib" && it.version == "1.3.1" }, "zlib 1.3.1 should be in the view: " + manifest.dependencies)
        val hasSource = Files.walk(result.casRoot).use { s -> s.anyMatch { it.name == "zlib.h" } }
        assertTrue(hasSource, "zlib.h should be in the normalized CAS entry")
    }
}
