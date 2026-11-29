package dev.rnett.sources.mcp

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@Tag("full-path-coverage")
class GitFullPathSyncIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @TempDir
    lateinit var homeDir: Path

    @Test
    fun gitFullPathSyncIntegrationTest() = runTest {
        val projectRoot = tempDir.resolve("git-fullpath")
        ProjectFixture(projectRoot).bareGitFixture()
        val result = FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            homeDir = homeDir.resolve("home-git"),
            expectedPackagePredicate = { it.id.type == "Git" }
        ) { r ->
            assertTrue(r.casKey.startsWith("norm-v1-"), "CAS key must start with norm-v1-: ${r.casKey}")
            assertTrue(Files.isDirectory(r.casRoot), "CAS root must exist")
            assertTrue(r.indexEntryPaths.isNotEmpty(), "indexEntryPaths must be non-empty")
            assertFalse(Files.exists(r.casRoot.resolve(".git")), ".git should be absent in CAS")
            assertFalse(Files.exists(r.casRoot.resolve(".git/objects")), ".git/objects should be absent in CAS")
            assertFalse(Files.exists(r.casRoot.resolve(".git/HEAD")), ".git/HEAD should be absent in CAS")
            assertFalse(Files.exists(r.viewRoot.resolve(".git")), ".git should be absent in view")
            assertFalse(Files.exists(r.viewRoot.resolve(".git/objects")), ".git/objects should be absent in view")
            assertFalse(Files.exists(r.viewRoot.resolve(".git/HEAD")), ".git/HEAD should be absent in view")
            val casHasGit = try {
                Files.walk(r.casRoot).use { s -> s.anyMatch { it.fileName != null && it.fileName.toString() == ".git" } }
            } catch (_: Exception) { false }
            assertFalse(casHasGit, ".git dir should not exist anywhere in CAS")
            val viewHasGit = try {
                Files.walk(r.viewRoot).use { s -> s.anyMatch { it.fileName != null && it.fileName.toString() == ".git" } }
            } catch (_: Exception) { false }
            assertFalse(viewHasGit, ".git dir should not exist anywhere in view")
            // PlatformLinkService materializes at sources/{ecosystem}/{namespace}/{name}/{version} (depth 4 under sourcesDir);
            // a depth-1 list never reaches junctions. Walk deep (6) to count them.
            val hasJunction = try {
                Files.walk(r.viewRoot, 6).use { s -> s.anyMatch { isJunctionOrSymlink(it) } }
            } catch (_: Exception) { false }
            val sourcesDir = r.viewRoot.resolve("sources")
            val hasJunctionInSources = try {
                if (Files.isDirectory(sourcesDir)) Files.walk(sourcesDir, 6).use { s -> s.anyMatch { isJunctionOrSymlink(it) } } else false
            } catch (_: Exception) { false }
            assertTrue(hasJunction || hasJunctionInSources, "view junction should be present")
        }
        assertTrue(result.casKey.startsWith("norm-v1-"))
        assertTrue(Files.isDirectory(result.casRoot))
        assertTrue(result.indexEntryPaths.isNotEmpty())
    }
}
