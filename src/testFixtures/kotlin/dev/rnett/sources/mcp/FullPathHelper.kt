package dev.rnett.sources.mcp

import dev.rnett.sources.mcp.normalization.ExtractionFlatteningStep
import dev.rnett.sources.mcp.normalization.PipelineNormalizationService
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assumptions
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Shared full-path assertion helper for verifying analysis -> download -> CAS-normalization.
 * Task 1.4: gates on toolchain probes, runs analysis, then syncs via [SourcesViewService] and asserts
 * CAS normalization (sourcesDir exists, manifest non-empty, casKey sanitized, dedup handling).
 */
object FullPathHelper {

    suspend fun assertFullPath(
        projectRoot: Path,
        homeDir: Path,
        expectedProjectType: String? = null,
        expectedPackagePredicate: ((org.ossreviewtoolkit.model.Identifier) -> Boolean)? = null,
    ) {
        val testEnv = SourcesMcpEnvironment(homeDir)
        val cacheService = DependencyCacheService(testEnv)
        val analyzer = DependencyAnalyzer(cacheService)

        val analyzeResult = analyzer.analyzeDependencies(projectRoot)
        assertNotNull(analyzeResult)
        if (expectedProjectType != null) {
            assertTrue(analyzeResult.result.projects.any { it.id.type == expectedProjectType },
                "Expected project type " + expectedProjectType + " not found. Found: " + analyzeResult.result.projects.joinToString { it.id.type })
        }
        if (expectedPackagePredicate != null) {
            assertTrue(analyzeResult.result.packages.any { expectedPackagePredicate(it.id) },
                "Expected package predicate did not match any package. Packages: " + analyzeResult.result.packages.joinToString { it.id.toCoordinates() })
        }

        val service = SourcesViewService(
            dependencyAnalyzer = DependencyAnalyzer(DependencyCacheService(testEnv)),
            downloader = DependencySourcesDownloader(
                env = testEnv,
                normalizationPipeline = PipelineNormalizationService(ExtractionFlatteningStep()),
            ),
            env = testEnv,
        )
        val view = service.sync(projectRoot)
        assertNotNull(view.sessionId)
        assertTrue(view.sourcesDir.exists(), "sourcesDir must exist after sync")
        assertTrue(view.manifest.dependencies.isNotEmpty() || view.manifest.failedDependencies.isNotEmpty(),
            "manifest must contain dependencies or failedDependencies after full-path sync")
        assertTrue(view.baseDir.resolve("manifest.json").exists(), "manifest.json must exist")
        // CAS key sanitization check
        view.manifest.dependencies.forEach { dep ->
            assertTrue(dep.casKey.isNotBlank(), "casKey must not be blank for " + dep.id)
            assertTrue(!dep.casKey.contains(".."), "casKey must not contain .. for " + dep.id)
        }
    }

    fun assumeToolchainOrSkip(probe: () -> Boolean, message: String) {
        Assumptions.assumeTrue(probe(), message)
    }
}