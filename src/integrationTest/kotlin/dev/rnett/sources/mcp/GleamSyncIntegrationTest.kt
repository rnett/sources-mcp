package dev.rnett.sources.mcp

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.io.path.name
import kotlin.test.assertTrue

/**
 * Not gated on a toolchain: with `manifest.toml` present, ORT's Gleam manager reads the lockfile and the Hex API and
 * never runs the `gleam` CLI.
 */
@Tag("full-path-coverage")
class GleamSyncIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @TempDir
    lateinit var homeDir: Path

    @Test
    fun gleamFullPathSyncIntegrationTest() = runTest {
        val projectRoot = tempDir.resolve("gleam-sync")
        testProject(projectRoot) {
            gleam {
                hexPackage("gleam_stdlib", "0.44.0", "a6e55e309a6778206aad4038d9c49e15df71027a1db13c6ada06bfdb6cf1260e")
            }
        }
        val result = FullPathHelper.assertFullPathWithFullNormalization(
            projectRoot = projectRoot,
            homeDir = homeDir.resolve("home-gleam")
        )
        val manifest = result.manifest
        assertTrue(manifest.failedDependencies.isEmpty(), "no dependency should fail: " + manifest.failedDependencies)
        assertTrue(manifest.dependencies.any { it.ecosystem == "Hex" && it.name == "gleam_stdlib" && it.version == "0.44.0" }, "gleam_stdlib 0.44.0 should be in the view: " + manifest.dependencies)
        val hasSource = Files.walk(result.casRoot).use { s -> s.anyMatch { it.name == "list.gleam" } }
        assertTrue(hasSource, "list.gleam should be in the normalized CAS entry")
    }
}
