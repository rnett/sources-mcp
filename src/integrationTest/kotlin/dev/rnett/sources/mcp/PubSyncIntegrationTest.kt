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
class PubSyncIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @TempDir
    lateinit var homeDir: Path

    @Test
    fun pubFullPathSyncIntegrationTest() = runTest {
        Assumptions.assumeTrue(dartAvailable(), "dart not available; skipping")
        val projectRoot = tempDir.resolve("pub-sync")
        testProject(projectRoot) {
            pub {
                dependency("collection", "any")
            }
        }
        val result = FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            homeDir = homeDir.resolve("home-pub")
        ) { r ->
            val pruned = ".dart_tool"
            assertFalse(Files.exists(r.casRoot.resolve(pruned)), ".dart_tool should be absent in CAS")
            assertTrue(r.indexEntryPaths.none { it.endsWith(pruned) || it.contains(pruned) }, ".dart_tool should not appear in indexEntryPaths")
            assertFalse(Files.exists(r.viewRoot.resolve(pruned)), ".dart_tool should be absent in view")
        }
        assertTrue(result.casKey.startsWith("norm-v1-"))
        assertTrue(Files.isDirectory(result.casRoot))
        assertTrue(result.indexEntryPaths.isNotEmpty() || result.manifest.dependencies.isNotEmpty(), "indexEntryPaths or manifest should be non-empty")
    }
}
