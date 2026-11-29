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
class GoFullPathGatedFallbackSyncIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @TempDir
    lateinit var homeDir: Path

    private fun isPrunable(distPath: Path, distDir: Path): Boolean =
        distPath.normalize().toString().replace('\\', '/').trimStart('/').startsWith(
            distDir.normalize().toString().replace('\\', '/').trimStart('/') + "/",
            ignoreCase = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
        )

    @Test
    fun goFullPathGatedFallbackSyncIntegrationTest() = runTest {
        // egress probe at test entry — first line, NOT inside helper (#18/#21/#25)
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
        Assumptions.assumeTrue(goAvailable(), "go not available; skipping")

        val projectRoot = tempDir.resolve("go-fallback")
        testProject(projectRoot) {
            go {
                moduleName("example.com/test")
                require("github.com/pkg/errors v0.9.1")
            }
        }
        // go mod tidy with distinct timeout (GO_MOD_TIDY_TIMEOUT=60s vs EGRESS_PROBE_TIMEOUT=6s)
        withContext(Dispatchers.IO) {
            val proc = ProcessBuilder("go", "mod", "tidy")
                .directory(projectRoot.toFile())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            try {
                if (!proc.waitFor(60, TimeUnit.SECONDS)) {
                    proc.destroyForcibly()
                    throw IllegalStateException("go mod tidy timed out for ${projectRoot.fileName}")
                }
                check(proc.exitValue() == 0) { "go mod tidy failed with exit code ${proc.exitValue()} for ${projectRoot.fileName}" }
            } catch (e: CancellationException) {
                proc.destroyForcibly()
                throw e
            }
        }

        val result = FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            homeDir = homeDir.resolve("home-go-fallback"),
            expectedProjectType = "GoMod"
        ) { r ->
            if (isPrunable(r.casRoot.resolve("go.sum"), r.casRoot)) {
                assertFalse(Files.exists(r.casRoot.resolve("go.sum")), "go.sum should be pruned when prunable")
                assertTrue(r.indexEntryPaths.none { it == "go.sum" }, "indexEntryPaths should not contain go.sum")
                assertFalse(Files.exists(r.viewRoot.resolve("go.sum")), "go.sum should be absent in view when prunable")
            }
        }
        assertTrue(result.casKey.startsWith("norm-v1-"))
        assertTrue(Files.isDirectory(result.casRoot))
    }
}
