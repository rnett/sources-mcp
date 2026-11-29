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
class StackSyncIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @TempDir
    lateinit var homeDir: Path

    @Test
    fun stackFullPathSyncIntegrationTest() = runTest {
        Assumptions.assumeTrue(stackAvailable(), "stack not available; skipping")
        val projectRoot = tempDir.resolve("stack-sync")
        testProject(projectRoot) {
            stack {}
        }
        val result = FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            homeDir = homeDir.resolve("home-stack")
        ) { r ->
            val pruned = ".stack-work"
            assertFalse(Files.exists(r.casRoot.resolve(pruned)), ".stack-work should be absent in CAS")
            assertTrue(r.indexEntryPaths.none { it.endsWith(pruned) || it.contains(pruned) }, ".stack-work should not appear in indexEntryPaths")
            assertFalse(Files.exists(r.viewRoot.resolve(pruned)), ".stack-work should be absent in view")
        }
        assertTrue(result.casKey.startsWith("norm-v1-"))
        assertTrue(Files.isDirectory(result.casRoot))
        assertTrue(result.indexEntryPaths.isNotEmpty() || result.manifest.dependencies.isNotEmpty(), "indexEntryPaths or manifest should be non-empty")
    }
}
