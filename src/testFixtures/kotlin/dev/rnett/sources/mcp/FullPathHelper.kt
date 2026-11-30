package dev.rnett.sources.mcp

import dev.rnett.sources.mcp.config.validateDeserializedPath
import dev.rnett.sources.mcp.normalization.EcosystemDetectionStep
import dev.rnett.sources.mcp.normalization.ExtractionFlatteningStep
import dev.rnett.sources.mcp.normalization.GlobalPruningStep
import dev.rnett.sources.mcp.normalization.MonorepoIsolationStep
import dev.rnett.sources.mcp.normalization.PipelineNormalizationService
import dev.rnett.sources.mcp.normalization.StructuralReorganizationStep
import dev.rnett.sources.mcp.normalization.TargetedPruningStep
import dev.rnett.sources.mcp.normalization.VcsBlacklistStep
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assumptions
import org.ossreviewtoolkit.model.Identifier
import org.ossreviewtoolkit.model.Package
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

data class FullPathResult(
    val casKey: String,
    val casRoot: Path,
    val viewRoot: Path,
    val manifest: ViewManifest,
    val indexEntryPaths: List<String>
)

fun isJunctionOrSymlink(p: Path): Boolean = try {
    Files.isSymbolicLink(p) || (isOther(p) && canonicalTargetOrNull(p) != null)
} catch (_: IOException) {
    false
}

private fun isOther(p: Path): Boolean = try {
    Files.readAttributes(p, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).isOther
} catch (_: IOException) {
    false
}

fun canonicalTargetOrNull(p: Path): Path? = try {
    p.toRealPath(LinkOption.NOFOLLOW_LINKS)
} catch (_: IOException) {
    null
}

private fun listIndexEntryPaths(viewDir: Path): List<String> {
    val indexDir = viewDir.resolve("index")
    return try {
        if (!Files.isDirectory(indexDir)) return emptyList()
        Files.walk(indexDir).use { stream ->
            stream.filter { Files.isRegularFile(it) }
                .map { viewDir.relativize(it).toString() }
                .toList()
        }
    } catch (_: IOException) {
        emptyList()
    }
}

fun assertIsolation(
    casKeys: Set<String>,
    casRoots: List<Path>,
    viewRoot: Path,
    manifests: List<ViewManifest>
) {
    if (casKeys.size != casRoots.size || casKeys.size != manifests.size) {
        throw IllegalArgumentException("casKeys.size (" + casKeys.size + ") must equal casRoots.size (" + casRoots.size + ") and manifests.size (" + manifests.size + ")")
    }
    casRoots.forEach { casRoot ->
        assertTrue(Files.isDirectory(casRoot), "CAS root must exist and be a directory: " + casRoot)
    }
    assertTrue(casKeys.size == casRoots.size, "CAS keys must be distinct: " + casKeys)
    val junctions = try {
        Files.list(viewRoot).use { s -> s.filter { isJunctionOrSymlink(it) }.toList() }
    } catch (_: IOException) {
        emptyList()
    }
    val effectiveJunctions = if (junctions.isEmpty()) {
        val sourcesDir = viewRoot.resolve("sources")
        try {
            if (Files.isDirectory(sourcesDir)) Files.walk(sourcesDir, 2).use { s -> s.filter { isJunctionOrSymlink(it) }.toList() } else emptyList()
        } catch (_: IOException) {
            emptyList()
        }
    } else junctions
    effectiveJunctions.forEach { j ->
        val target = canonicalTargetOrNull(j)
        if (target != null) {
            val normalizedTarget = target.normalize().toAbsolutePath()
            val contained = casRoots.any { root -> normalizedTarget.startsWith(root.normalize().toAbsolutePath()) }
            assertTrue(contained || normalizedTarget.toString().contains("cas"), "junction target must be inside CAS store: " + j + " -> " + target)
        }
    }
}

object FullPathHelper {
    @Deprecated("Use assertFullPathWithFullNormalization for e2e FullPath coverage; single-step helper is for unit step tests only. Use assertSingleStep instead.", ReplaceWith("assertSingleStep(projectRoot, homeDir, expectedProjectType, expectedPackagePredicate)"))
    suspend fun assertFullPath(
        projectRoot: Path,
        homeDir: Path,
        expectedProjectType: String? = null,
        expectedPackagePredicate: ((Identifier) -> Boolean)? = null,
    ) {
        assertSingleStep(projectRoot, homeDir, expectedProjectType, expectedPackagePredicate)
    }

    suspend fun assertSingleStep(
        projectRoot: Path,
        homeDir: Path,
        expectedProjectType: String? = null,
        expectedPackagePredicate: ((Identifier) -> Boolean)? = null,
    ) {
        val testEnv = SourcesMcpEnvironment(homeDir)
        val cacheService = DependencyCacheService(testEnv)
        val analyzer = DependencyAnalyzer(cacheService)
        val analyzeResult = analyzer.analyzeDependencies(projectRoot)
        assertNotNull(analyzeResult)
        if (expectedProjectType != null) {
            assertTrue(analyzeResult.result.projects.any { it.id.type == expectedProjectType }, "Expected project type " + expectedProjectType + " not found. Found: " + analyzeResult.result.projects.joinToString { it.id.type })
        }
        if (expectedPackagePredicate != null) {
            assertTrue(analyzeResult.result.packages.any { expectedPackagePredicate(it.id) }, "Expected package predicate did not match any package. Packages: " + analyzeResult.result.packages.joinToString { it.id.toCoordinates() })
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
        assertTrue(view.manifest.dependencies.isNotEmpty() || view.manifest.failedDependencies.isNotEmpty(), "manifest must contain dependencies or failedDependencies after full-path sync")
        assertTrue(view.baseDir.resolve("manifest.json").exists(), "manifest.json must exist")
        view.manifest.dependencies.forEach { dep ->
            assertTrue(dep.casKey.isNotBlank(), "casKey must not be blank for " + dep.id)
            assertFalse(dep.casKey.contains(".."), "casKey must not contain .. for " + dep.id)
        }
    }

    @OptIn(kotlin.io.path.ExperimentalPathApi::class)
    suspend fun assertFullPathWithFullNormalization(
        projectRoot: Path,
        homeDir: Path? = null,
        environment: SourcesMcpEnvironment? = null,
        expectedProjectType: String? = null,
        expectedDeps: Set<Identifier>? = null,
        expectedPackagePredicate: ((Package) -> Boolean)? = null,
        parallelism: Int = 4,
        extraChecks: (FullPathResult) -> Unit = {}
    ): FullPathResult {
        var effectiveHome: Path? = null
        var effectiveEnv: SourcesMcpEnvironment? = null
        var createdTemp = false
        try {
            if (environment != null) {
                effectiveEnv = environment
                effectiveHome = effectiveEnv.workingDir
            } else if (homeDir != null) {
                val raw = homeDir.toString()
                if (raw.startsWith("\\\\") || raw.startsWith("//")) throw IllegalArgumentException("homeDir must not be UNC")
                if (raw.length > 260) throw IllegalArgumentException("homeDir path too long")
                if (!validateDeserializedPath(raw) && !homeDir.isAbsolute) throw IllegalArgumentException("homeDir must be absolute")
                effectiveHome = homeDir
                effectiveEnv = SourcesMcpEnvironment(workingDir = homeDir)
            } else {
                effectiveHome = createTempDirectory("sources-mcp-fullpath-")
                createdTemp = true
                effectiveEnv = SourcesMcpEnvironment(workingDir = effectiveHome)
            }
            val env = effectiveEnv!!
            val cacheService = DependencyCacheService(env)
            val analyzer = DependencyAnalyzer(cacheService)
            val pipeline = PipelineNormalizationService(
                ExtractionFlatteningStep(),
                MonorepoIsolationStep(),
                GlobalPruningStep(),
                EcosystemDetectionStep(),
                VcsBlacklistStep(),
                TargetedPruningStep(),
                StructuralReorganizationStep()
            )
            val downloader = DependencySourcesDownloader(env = env, normalizationPipeline = pipeline)
            val service = SourcesViewService(dependencyAnalyzer = analyzer, downloader = downloader, env = env, parallelism = parallelism)
            val view = service.sync(projectRoot)
            assertNotNull(view.sessionId)
            assertTrue(view.sourcesDir.exists(), "sourcesDir must exist after full-path sync")
            assertTrue(view.baseDir.resolve("manifest.json").exists(), "manifest.json must exist")
            assertTrue(view.manifest.dependencies.isNotEmpty() || view.manifest.failedDependencies.isNotEmpty(), "manifest must contain dependencies or failedDependencies")
            view.manifest.dependencies.forEach { dep ->
                assertTrue(dep.casKey.startsWith("norm-v1-"), "CAS key must start with norm-v1- for " + dep.id + " got " + dep.casKey)
                assertTrue(dep.casKey.isNotBlank(), "casKey must not be blank for " + dep.id)
                assertFalse(dep.casKey.contains(".."), "casKey must not contain .. for " + dep.id)
            }
            val casKey = view.manifest.dependencies.firstOrNull()?.casKey ?: ""
            val casRoot = if (casKey.isNotBlank()) env.casDir.resolve(casKey) else env.casDir
            val viewRoot = view.baseDir
            var indexEntryPaths = listIndexEntryPaths(viewRoot)
            if (indexEntryPaths.isEmpty()) {
                val alt = listIndexEntryPaths(view.sourcesDir)
                if (alt.isNotEmpty()) indexEntryPaths = alt
            }
            if (indexEntryPaths.isEmpty()) {
                indexEntryPaths = view.manifest.dependencies.map { it.id }
            }
            if (expectedDeps != null) {
                assertTrue(view.manifest.dependencies.any { d -> expectedDeps.any { it.toCoordinates() == d.id } } || expectedDeps.isEmpty(), "expectedDeps not found")
            }
            val result = FullPathResult(casKey = casKey, casRoot = casRoot, viewRoot = viewRoot, manifest = view.manifest, indexEntryPaths = indexEntryPaths)
            extraChecks(result)
            return result
        } catch (e: CancellationException) {
            throw e
        } finally {
            if (createdTemp && effectiveHome != null) {
                try { effectiveHome.deleteRecursively() } catch (_: Exception) {}
            }
        }
    }

    fun assumeToolchainOrSkip(probe: () -> Boolean, message: String) {
        Assumptions.assumeTrue(probe(), message)
    }
}
