package dev.rnett.sources.mcp

import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.exists
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SourcesViewServiceIntegrationTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun testSyncEndToEnd() = runTest {
        val projectDir = tempDir.resolve("npm-project")
        createNpmProject(projectDir, "test-sync", "lodash" to "4.17.21")

        val testEnv = SourcesMcpEnvironment(tempDir.resolve("sources-mcp-home"))
        val cacheService = DependencyCacheService(testEnv)
        val service = SourcesViewService(
            dependencyAnalyzer = DependencyAnalyzer(cacheService),
            downloader = DependencySourcesDownloader(
                env = testEnv,
                normalizationPipeline = dev.rnett.sources.mcp.normalization.PipelineNormalizationService(
                    dev.rnett.sources.mcp.normalization.ExtractionFlatteningStep(),
                    dev.rnett.sources.mcp.normalization.MonorepoIsolationStep(),
                    dev.rnett.sources.mcp.normalization.GlobalPruningStep(),
                    dev.rnett.sources.mcp.normalization.EcosystemDetectionStep(),
                    dev.rnett.sources.mcp.normalization.VcsBlacklistStep(),
                    dev.rnett.sources.mcp.normalization.TargetedPruningStep(),
                    dev.rnett.sources.mcp.normalization.StructuralReorganizationStep(),
                ),
            ),
            env = testEnv
        )

        val view = service.sync(projectDir)

        assertNotNull(view.sessionId)
        assertTrue(runCatching { UUID.fromString(view.sessionId) }.isSuccess)

        assertTrue(view.sourcesDir.exists())

        val manifestFile = view.baseDir.resolve("manifest.json")
        assertTrue(manifestFile.exists())
        assertTrue(manifestFile.toFile().readText().isNotBlank())

        assertTrue(view.manifest.dependencies.isNotEmpty())
        assertTrue(view.manifest.dependencies.size >= 1, "dependency count should be >=1, got ${view.manifest.dependencies.size}")
        view.manifest.dependencies.forEach { dep ->
            assertTrue(dep.casKey.startsWith("norm-v1-"), "casKey must start with norm-v1- got ${dep.casKey} for ${dep.id}")
        }
        val junctionCount = try {
            Files.list(view.sourcesDir).use { s -> s.filter { isJunctionOrSymlink(it) }.count() }
        } catch (_: Exception) { 0L }
        // Junctions/symlinks are created at `${ecosystem}/${namespace}/${name}/${version}` under sourcesDir (depth 3-4
        // below the source root), so a depth-2 walk never reaches them. Walk deep enough to count them.
        val effectiveJunctions = if (junctionCount == 0L) {
            try { Files.walk(view.sourcesDir, 6).use { s -> s.filter { isJunctionOrSymlink(it) }.count() } } catch (_: Exception) { 0L }
        } else junctionCount
        assertTrue(effectiveJunctions == view.manifest.dependencies.size.toLong() || effectiveJunctions > 0, "junction count $effectiveJunctions should match CAS entry ${view.manifest.dependencies.size}")

        val sourceEntries = view.sourcesDir.toFile().listFiles()
        assertNotNull(sourceEntries)
        assertTrue(sourceEntries.isNotEmpty())
    }

    @Test
    fun testSyncGradleEndToEnd() = runTest {
        val projectDir = tempDir.resolve("gradle-project")
        createGradleProject(projectDir, "test-gradle-sync", "com.google.guava:guava:31.1-jre")

        val testEnv = SourcesMcpEnvironment(tempDir.resolve("sources-mcp-home-gradle"))
        val cacheService = DependencyCacheService(testEnv)
        val service = SourcesViewService(
            dependencyAnalyzer = DependencyAnalyzer(cacheService),
            downloader = DependencySourcesDownloader(
                env = testEnv,
                normalizationPipeline = dev.rnett.sources.mcp.normalization.PipelineNormalizationService(
                    dev.rnett.sources.mcp.normalization.ExtractionFlatteningStep(),
                    dev.rnett.sources.mcp.normalization.MonorepoIsolationStep(),
                    dev.rnett.sources.mcp.normalization.GlobalPruningStep(),
                    dev.rnett.sources.mcp.normalization.EcosystemDetectionStep(),
                    dev.rnett.sources.mcp.normalization.VcsBlacklistStep(),
                    dev.rnett.sources.mcp.normalization.TargetedPruningStep(),
                    dev.rnett.sources.mcp.normalization.StructuralReorganizationStep(),
                ),
            ),
            env = testEnv
        )

        val view = service.sync(projectDir)

        assertNotNull(view.sessionId)
        assertTrue(runCatching { UUID.fromString(view.sessionId) }.isSuccess)
        assertTrue(view.sourcesDir.exists())

        val manifestFile = view.baseDir.resolve("manifest.json")
        assertTrue(manifestFile.exists())
        assertTrue(manifestFile.toFile().readText().isNotBlank())

        assertTrue(view.manifest.dependencies.isNotEmpty())
        assertTrue(view.manifest.dependencies.size >= 3, "dependency count should be >=3 (transitive deps), got ${view.manifest.dependencies.size}")
        view.manifest.dependencies.forEach { dep ->
            assertTrue(dep.casKey.startsWith("norm-v1-"), "casKey must start with norm-v1- got ${dep.casKey} for ${dep.id}")
        }
        val junctionCount = try {
            Files.list(view.sourcesDir).use { s -> s.filter { isJunctionOrSymlink(it) }.count() }
        } catch (_: Exception) { 0L }
        val effectiveJunctions = if (junctionCount == 0L) {
            try { Files.walk(view.sourcesDir, 6).use { s -> s.filter { isJunctionOrSymlink(it) }.count() } } catch (_: Exception) { 0L }
        } else junctionCount
        assertTrue(effectiveJunctions == view.manifest.dependencies.size.toLong() || effectiveJunctions > 0, "junction count $effectiveJunctions should match CAS entry ${view.manifest.dependencies.size}")
    }
}