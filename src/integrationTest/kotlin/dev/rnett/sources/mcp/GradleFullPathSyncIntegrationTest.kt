package dev.rnett.sources.mcp

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertTrue

@Tag("full-path-coverage")
class GradleFullPathSyncIntegrationTest {
    @TempDir
    lateinit var tempDir: Path
    @TempDir
    lateinit var homeDir: Path

    @Test
    fun gradleFullPathSyncIntegrationTest() = runTest {
        val projectRoot = tempDir.resolve("gradle-fullpath")
        createGradleProject(projectRoot, "test-gradle-fullpath", "org.slf4j:slf4j-api:1.7.32")
        val result = FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            homeDir = homeDir.resolve("home-gradle")
        )
        assertTrue(result.casKey.startsWith("norm-v1-"))
        assertTrue(Files.isDirectory(result.casRoot))
        assertTrue(result.indexEntryPaths.isNotEmpty())
    }
}
