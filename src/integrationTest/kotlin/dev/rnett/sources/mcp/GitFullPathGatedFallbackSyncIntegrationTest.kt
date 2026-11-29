package dev.rnett.sources.mcp

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@Tag("full-path-coverage")
@Tag("gated-fallback")
class GitFullPathGatedFallbackSyncIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @TempDir
    lateinit var homeDir: Path

    @Test
    fun gitFullPathGatedFallbackSyncIntegrationTest() = runTest {
        // canonical preflight egress probe at TEST ENTRY — first line, NOT inside helper (#18/#21/#25)
        val egressProbeSuccess = if (!isToolAvailable("curl", listOf("--version"))) {
            false
        } else withContext(Dispatchers.IO) {
            val proc = ProcessBuilder("curl", "--max-time", "5", "https://proxy.golang.org/direct").start()
            try {
                if (!proc.waitFor(6, TimeUnit.SECONDS)) {
                    proc.destroyForcibly()
                    false
                } else proc.exitValue() == 0
            } catch (e: CancellationException) {
                proc.destroyForcibly()
                throw e
            } catch (_: Exception) {
                try { proc.destroyForcibly() } catch (_: Exception) {}
                false
            }
        }
        Assumptions.assumeTrue(egressProbeSuccess, "go egress gated — fallback path")
        Assumptions.assumeTrue(gitAvailable(), "git not available; skipping")

        val projectRoot = tempDir.resolve("git-fallback")
        ProjectFixture(projectRoot).bareGitFixture()
        val result = FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            homeDir = homeDir.resolve("home-git-fallback"),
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
