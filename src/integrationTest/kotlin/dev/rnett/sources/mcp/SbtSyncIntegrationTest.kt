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
class SbtSyncIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @TempDir
    lateinit var homeDir: Path

    @Test
    fun sbtFullPathSyncIntegrationTest() = runTest {
        Assumptions.assumeTrue(sbtAvailable(), "sbt not available; skipping")
        val projectRoot = tempDir.resolve("sbt-sync")
        testProject(projectRoot) {
            sbt {
                libraryDependency("org.scala-lang:scala-library:2.13.12")
            }
        }
        val result = FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            homeDir = homeDir.resolve("home-sbt")
        ) { r ->
            val pruned = "target"
            assertFalse(Files.exists(r.casRoot.resolve(pruned)), "target should be absent in CAS")
            assertTrue(r.indexEntryPaths.none { it.endsWith(pruned) || it.contains("/$pruned") }, "target should not appear in indexEntryPaths")
            assertFalse(Files.exists(r.viewRoot.resolve(pruned)), "target should be absent in view")
        }
        assertTrue(result.casKey.startsWith("norm-v1-"))
        assertTrue(Files.isDirectory(result.casRoot))
        assertTrue(result.indexEntryPaths.isNotEmpty() || result.manifest.dependencies.isNotEmpty(), "indexEntryPaths or manifest should be non-empty")
    }
}
