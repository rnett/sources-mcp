package dev.rnett.sources.mcp

import org.ossreviewtoolkit.analyzer.Analyzer
import org.ossreviewtoolkit.analyzer.PackageManagerFactory
import org.ossreviewtoolkit.model.AnalyzerResult
import org.ossreviewtoolkit.model.config.AnalyzerConfiguration
import org.ossreviewtoolkit.model.config.RepositoryConfiguration
import org.ossreviewtoolkit.model.utils.convertToDependencyGraph
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

/**
 * Result of analyzing dependencies, carrying both the analysis output
 * and the managed files metadata used for caching.
 */
data class AnalyzeResult(val result: AnalyzerResult, val managedFiles: Analyzer.ManagedFileInfo)

class DependencyAnalyzer(
    private val cacheService: DependencyCacheService = DependencyCacheService()
) {
    /**
     * Takes a project root (any ecosystem) and returns an ORT dependency analysis result.
     */
    fun analyzeDependencies(
        projectRoot: Path,
        packageManagerOptions: Map<String, Map<String, String>> = emptyMap(),
        force: Boolean = false
    ): AnalyzeResult {
        require(projectRoot.exists()) { "Project root does not exist: $projectRoot" }
        require(projectRoot.isDirectory()) { "Project root is not a directory: $projectRoot" }

        var analyzerConfig = AnalyzerConfiguration()
        packageManagerOptions.forEach { (name, options) ->
            options.forEach { (key, value) ->
                analyzerConfig = analyzerConfig.withPackageManagerOption(name, key, value)
            }
        }

        val managedFiles = findProjectManagedFiles(projectRoot)

        if (managedFiles.managedFiles.isEmpty()) {
            throw IllegalArgumentException("No supported projects found in $projectRoot")
        }

        if (!force) {
            val cachedResult = cacheService.getCachedResult(managedFiles)
            if (cachedResult != null) {
                return AnalyzeResult(cachedResult, managedFiles)
            }
        }

        val analyzer = Analyzer(analyzerConfig)
        val ortResult = analyzer.analyze(managedFiles).analyzer!!.result.convertToDependencyGraph()

        val issues = ortResult?.issues.orEmpty()
        if (issues.isNotEmpty()) {
            val errorDetails = issues.entries.joinToString("\n") { (id, projectIssues) ->
                "Project ${id.toCoordinates()}:\n  ${projectIssues.joinToString("\n  ") { it.message }}"
            }
            throw RuntimeException("Dependency analysis failed with the following issues:\n$errorDetails")
        }

        return AnalyzeResult(cacheService.saveResult(managedFiles, ortResult), managedFiles)
    }

    /**
     * Computes a content-based hash of the managed source files for change detection.
     *
     * @param projectRoot absolute path to the project root directory.
     * @param managedFiles optional pre-resolved managed files; when omitted, discovers
     *   them from [projectRoot] using an internal TTL-cache to amortize repeated calls.
     */
    fun computeDepHash(projectRoot: Path, managedFiles: Analyzer.ManagedFileInfo? = null): String {
        val mf = managedFiles ?: resolveManagedFilesCached(projectRoot)
        return DependencyCacheService.calculateCacheKey(mf)
    }

    /**
     * Resolves managed files with a TTL-based cache keyed by project root.
     * Prevents redundant [Analyzer.findManagedFiles] calls during sync/check cycles.
     */
    private fun resolveManagedFilesCached(projectRoot: Path): Analyzer.ManagedFileInfo {
        val now = System.nanoTime()
        val ttlNanos = TimeUnit.SECONDS.toNanos(60)

        val cached = managedFilesCache.computeIfPresent(projectRoot) { _, entry ->
            if (now - entry.first < ttlNanos) {
                entry // Hit: within TTL
            } else {
                null // Expired: evict
            }
        }

        val resolved = cached?.second ?: run {
            // Cache miss or expired: re-resolve
            findProjectManagedFiles(projectRoot)
        }

        // Ensure entry exists/refreshed with current timestamp
        managedFilesCache.getOrPut(projectRoot) { now to resolved }

        return resolved
    }

    private val managedFilesCache = mutableMapOf<Path, Pair<Long, Analyzer.ManagedFileInfo>>()

    private fun findProjectManagedFiles(projectRoot: Path) = Analyzer(AnalyzerConfiguration()).findManagedFiles(
        absoluteProjectPath = projectRoot.toFile(), // ORT API requires java.io.File
        packageManagers = PackageManagerFactory.ALL.values.filter { it.descriptor.id != "Unmanaged" },
        repositoryConfiguration = RepositoryConfiguration()
    )
}
