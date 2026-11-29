package dev.rnett.sources.mcp

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertTrue

@Tag("full-path-coverage")
class NpmFullPathSyncIntegrationTest {
    @TempDir
    lateinit var tempDir: Path
    @TempDir
    lateinit var homeDir: Path

    @Test
    fun npmFullPathSyncIntegrationTest() = runTest {
        val projectRoot = tempDir.resolve("npm-fullpath")
        createNpmProject(projectRoot, "test-npm-fullpath", "lodash" to "4.17.21")
        val result = FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            homeDir = homeDir.resolve("home-npm")
        )
        assertTrue(result.casKey.startsWith("norm-v1-"))
        assertTrue(Files.isDirectory(result.casRoot))
        assertTrue(result.indexEntryPaths.isNotEmpty())
    }
}
