package dev.rnett.sources.mcp

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@Tag("full-path-coverage")
class BundlerSyncIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @TempDir
    lateinit var homeDir: Path

    @Test
    fun bundlerFullPathSyncIntegrationTest() = runTest {
        Assumptions.assumeTrue(bundlerAvailable() || bundleAvailable(), "bundle not available; skipping")
        val projectRoot = tempDir.resolve("bundler-sync")
        testProject(projectRoot) {
            bundler {
                gem("rake", "13.0.6")
            }
        }
        val result = FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            homeDir = homeDir.resolve("home-bundler")
        ) { r ->
            listOf("vendor", "bundle").forEach { pruned ->
                assertFalse(Files.exists(r.casRoot.resolve(pruned)), "$pruned should be absent in CAS")
                assertTrue(r.indexEntryPaths.none { it.endsWith(pruned) || it.contains("/$pruned") || it == pruned }, "$pruned should not appear in indexEntryPaths")
                assertFalse(Files.exists(r.viewRoot.resolve(pruned)), "$pruned should be absent in view")
            }
        }
        assertTrue(result.casKey.startsWith("norm-v1-"))
        assertTrue(Files.isDirectory(result.casRoot))
        assertTrue(result.indexEntryPaths.isNotEmpty() || result.manifest.dependencies.isNotEmpty(), "indexEntryPaths or manifest should be non-empty")
    }
}
