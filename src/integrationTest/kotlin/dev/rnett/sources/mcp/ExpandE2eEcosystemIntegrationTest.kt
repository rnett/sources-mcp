package dev.rnett.sources.mcp

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExpandE2eEcosystemIntegrationTest {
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
    fun goFullPathDownloadAndCasNormalization() = runTest {
        // canonical preflight egress probe at TEST ENTRY — first line, NOT inside helper (#18/#21/#25)
        // EGRESS_PROBE_TIMEOUT=6s distinct from GO_MOD_TIDY_TIMEOUT=60s
        @Suppress("UNUSED_VARIABLE")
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
        val projectRoot = tempDir.resolve("go-fullpath")
        testProject(projectRoot) {
            go {
                moduleName("example.com/test")
                require("github.com/pkg/errors v0.9.1")
            }
        }
        // go mod tidy with distinct timeout GO_MOD_TIDY_TIMEOUT=60s vs EGRESS_PROBE_TIMEOUT=6s (#18/#21)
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
            homeDir = homeDir.resolve("home-go"),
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

    @Test
    fun bundlerFullPath() = runTest {
        Assumptions.assumeTrue(bundlerAvailable(), "bundle not available; skipping")
        val projectRoot = tempDir.resolve("bundler-fullpath")
        testProject(projectRoot) {
            bundler {
                gem("rake", "13.0.6")
            }
        }
        FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            homeDir = homeDir.resolve("home-bundler")
        ) { r ->
            listOf("vendor", "bundle").forEach { pruned ->
                assertFalse(Files.exists(r.casRoot.resolve(pruned)), "$pruned should be absent in CAS")
                assertTrue(r.indexEntryPaths.none { it.endsWith(pruned) || it.contains("/$pruned") || it == pruned }, "$pruned should not appear in indexEntryPaths")
                assertFalse(Files.exists(r.viewRoot.resolve(pruned)), "$pruned should be absent in view")
            }
        }
    }

    @Test
    fun composerFullPath() = runTest {
        Assumptions.assumeTrue(composerAvailable(), "composer not available; skipping")
        val projectRoot = tempDir.resolve("composer-fullpath")
        testProject(projectRoot) {
            composer {
                require("psr/log", "^2.0")
            }
        }
        FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            homeDir = homeDir.resolve("home-composer")
        ) { r ->
            val pruned = "vendor"
            assertFalse(Files.exists(r.casRoot.resolve(pruned)), "vendor should be absent in CAS")
            assertTrue(r.indexEntryPaths.none { it.endsWith(pruned) || it.contains("/$pruned") }, "vendor should not appear in indexEntryPaths")
            assertFalse(Files.exists(r.viewRoot.resolve(pruned)), "vendor should be absent in view")
        }
    }

    @Test
    fun pubFullPath() = runTest {
        Assumptions.assumeTrue(dartAvailable(), "dart not available; skipping")
        val projectRoot = tempDir.resolve("pub-fullpath")
        testProject(projectRoot) {
            pub {
                dependency("collection", "any")
            }
        }
        FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            homeDir = homeDir.resolve("home-pub")
        ) { r ->
            val pruned = ".dart_tool"
            assertFalse(Files.exists(r.casRoot.resolve(pruned)), ".dart_tool should be absent in CAS")
            assertTrue(r.indexEntryPaths.none { it.endsWith(pruned) || it.contains(pruned) }, ".dart_tool should not appear in indexEntryPaths")
            assertFalse(Files.exists(r.viewRoot.resolve(pruned)), ".dart_tool should be absent in view")
        }
    }

    @Test
    fun sbtFullPath() = runTest {
        Assumptions.assumeTrue(sbtAvailable(), "sbt not available; skipping")
        val projectRoot = tempDir.resolve("sbt-fullpath")
        testProject(projectRoot) {
            sbt {
                libraryDependency("org.scala-lang:scala-library:2.13.12")
            }
        }
        FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            homeDir = homeDir.resolve("home-sbt")
        ) { r ->
            val pruned = "target"
            assertFalse(Files.exists(r.casRoot.resolve(pruned)), "target should be absent in CAS")
            assertTrue(r.indexEntryPaths.none { it.endsWith(pruned) || it.contains("/$pruned") }, "target should not appear in indexEntryPaths")
            assertFalse(Files.exists(r.viewRoot.resolve(pruned)), "target should be absent in view")
        }
    }

    @Test
    fun stackFullPath() = runTest {
        Assumptions.assumeTrue(stackAvailable(), "stack not available; skipping")
        val projectRoot = tempDir.resolve("stack-fullpath")
        testProject(projectRoot) {
            stack {}
        }
        FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            homeDir = homeDir.resolve("home-stack")
        ) { r ->
            val pruned = ".stack-work"
            assertFalse(Files.exists(r.casRoot.resolve(pruned)), ".stack-work should be absent in CAS")
            assertTrue(r.indexEntryPaths.none { it.endsWith(pruned) || it.contains(pruned) }, ".stack-work should not appear in indexEntryPaths")
            assertFalse(Files.exists(r.viewRoot.resolve(pruned)), ".stack-work should be absent in view")
        }
    }
}