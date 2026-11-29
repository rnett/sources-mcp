package dev.rnett.sources.mcp

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.io.path.name
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@Tag("full-path-coverage")
class BowerSyncIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @TempDir
    lateinit var homeDir: Path

    @Test
    fun bowerFullPathSyncIntegrationTest() = runTest {
        Assumptions.assumeTrue(bowerAvailable(), "bower not available; skipping")
        val projectRoot = tempDir.resolve("bower-sync")
        testProject(projectRoot) {
            bower {
                dependency("jquery", "3.7.1")
            }
        }
        val result = FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            homeDir = homeDir.resolve("home-bower")
        ) { r ->
            val pruned = "bower_components"
            assertFalse(Files.exists(r.casRoot.resolve(pruned)), "bower_components should be absent in CAS")
            assertFalse(Files.exists(r.viewRoot.resolve(pruned)), "bower_components should be absent in view")
        }
        val manifest = result.manifest
        assertTrue(manifest.failedDependencies.isEmpty(), "no dependency should fail: " + manifest.failedDependencies)
        assertTrue(manifest.dependencies.any { it.ecosystem == "Bower" && it.name == "jquery" && it.version == "3.7.1" }, "jquery 3.7.1 should be in the view: " + manifest.dependencies)
        val hasSource = Files.walk(result.casRoot).use { s -> s.anyMatch { it.name == "jquery.js" } }
        assertTrue(hasSource, "jquery.js should be in the normalized CAS entry")
    }
}
