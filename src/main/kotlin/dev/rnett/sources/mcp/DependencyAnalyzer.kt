package dev.rnett.sources.mcp

import org.ossreviewtoolkit.analyzer.Analyzer
import org.ossreviewtoolkit.analyzer.PackageManagerFactory
import org.ossreviewtoolkit.model.AnalyzerResult
import org.ossreviewtoolkit.model.config.AnalyzerConfiguration
import org.ossreviewtoolkit.model.config.RepositoryConfiguration
import org.ossreviewtoolkit.model.utils.convertToDependencyGraph
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Result of analyzing dependencies, carrying both the analysis output
 * and the managed files metadata used for caching.
 */
data class AnalyzeResult(val result: AnalyzerResult, val managedFiles: Analyzer.ManagedFileInfo)

/**
 * Reports a project-root precondition failure using an exact, path-free message.
 * Full project paths are retained only in server-side logs.
 */
internal sealed class ProjectAnalysisException(message: String) : IllegalArgumentException(message) {
    class RootNotFound : ProjectAnalysisException("projectRoot does not exist")
    class RootNotDirectory : ProjectAnalysisException("projectRoot is not a directory")
    class NoSupportedProjects : ProjectAnalysisException("projectRoot contains no supported projects")
    class SetupPyResolutionRejected : ProjectAnalysisException(
        "project requires insecure setup.py resolution"
    )
}

class ProjectAnalysisFailedException : IllegalStateException("Dependency analysis failed.")

/**
 * Coordination callbacks for deterministic managed-files cache tests.
 *
 * Implementations may observe protocol entry and pause a cache-miss winner, but cannot replace
 * resolution, mutate cache state, or bypass the synchronized cache protocol.
 */
interface ManagedFilesCacheTestGate {
    fun beforeProtocolLock(projectRoot: Path)

    fun afterMissBeforeResolution(projectRoot: Path)
}

/**
 * Resolves dependencies and caches managed-file discovery results in a process-local bounded LRU.
 *
 * The discovery cache is limited to [managedFilesCacheMaxEntries] entries (values above 100 are
 * silently clamped to 100 by [BoundedLruCache], and non-positive values are rejected). Entries use
 * insertion-based [managedFilesTtl]; hits do not extend their lifetime. [BoundedLruCache] makes
 * individual operations thread-safe, while an outer monitor makes get, TTL validation,
 * invalidation, and miss computation one atomic protocol. This satisfies Invariant #30 without
 * caching file contents: the discovered file set is cached, but hashes always read current bytes.
 *
 * [managedFilesCacheTestGate] is a null-default coordination seam for tests only. It observes entry
 * before the protocol lock and a confirmed miss while that lock is held; it cannot alter policy or
 * provide a resolution.
 */
class DependencyAnalyzer(
    private val cacheService: DependencyCacheService = DependencyCacheService(),
    managedFilesCacheMaxEntries: Int = 100,
    private val managedFilesTtl: Duration = 60.seconds,
    private val nanoTimeSource: () -> Long = System::nanoTime,
    private val managedFilesCacheTestGate: ManagedFilesCacheTestGate? = null,
) {
    private val logger = LoggerFactory.getLogger(DependencyAnalyzer::class.java)
    private val managedFilesCache =
        BoundedLruCache<Path, Pair<Long, Analyzer.ManagedFileInfo>>(managedFilesCacheMaxEntries)
    private var managedFilesResolutionCount = 0L
    /**
     * Takes a project root (any ecosystem) and returns an ORT dependency analysis result.
     */
    fun analyzeDependencies(
        projectRoot: Path,
        options: DependencyRequestOptions = DependencyRequestOptions(),
        force: Boolean = false
    ): AnalyzeResult {
        if (!projectRoot.exists()) {
            logger.warn("Dependency analysis rejected non-existent project root: {}", projectRoot)
            throw ProjectAnalysisException.RootNotFound()
        }
        if (!projectRoot.isDirectory()) {
            logger.warn("Dependency analysis rejected non-directory project root: {}", projectRoot)
            throw ProjectAnalysisException.RootNotDirectory()
        }

        var analyzerConfig = AnalyzerConfiguration()
        options.packageManagerOptions.forEach { (name, opts) ->
            opts.forEach { (key, value) ->
                analyzerConfig = analyzerConfig.withPackageManagerOption(name, key, value)
            }
        }
        // Secure-by-default: ORT's PipConfig default is `true`, so override it at our boundary so that
        // setup.py execution is only permitted when the caller explicitly opts in (Invariant #24).
        analyzerConfig = analyzerConfig.withPackageManagerOption(
            "PIP",
            "analyzeSetupPyInsecurely",
            options.analyzeSetupPyInsecurely.toString()
        )

        // Derive a single shared RepositoryConfiguration from the caller's excludes/includes and use the SAME
        // instance for both managed-file discovery and analysis, so the same scope decision applies to both
        // (Invariant #29 / single-scan). The instance flows into analyze via ManagedFileInfo.repositoryConfiguration.
        val repositoryConfiguration = RepositoryConfiguration(
            excludes = options.excludes,
            includes = options.includes,
        )

        val managedFiles = findProjectManagedFiles(projectRoot, repositoryConfiguration)

        if (managedFiles.managedFiles.isEmpty()) {
            logger.warn("Dependency analysis found no supported projects under project root: {}", projectRoot)
            throw ProjectAnalysisException.NoSupportedProjects()
        }

        rejectInsecureSetupPyIfNeeded(managedFiles, options)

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
            logger.error("Dependency analysis failed with the following issues:\n{}", errorDetails)
            throw ProjectAnalysisFailedException()
        }

        return AnalyzeResult(cacheService.saveResult(managedFiles, ortResult), managedFiles)
    }

    /**
     * Reject projects that require `setup.py` resolution when [options] has not explicitly opted into insecure
     * analysis. The rejection is path-free (Invariant #24); the full path is logged server-side only.
     */
    private fun rejectInsecureSetupPyIfNeeded(
        managedFiles: Analyzer.ManagedFileInfo,
        options: DependencyRequestOptions,
    ) {
        if (options.analyzeSetupPyInsecurely) return

        val requiresSetupPy = managedFiles.managedFiles.any { (_, files) ->
            files.any { it.name == "setup.py" }
        }
        if (requiresSetupPy) {
            logger.warn(
                "Dependency analysis rejected insecure setup.py resolution for project root: {}",
                managedFiles.absoluteProjectPath
            )
            throw ProjectAnalysisException.SetupPyResolutionRejected()
        }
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

    private fun resolveManagedFilesCached(projectRoot: Path): Analyzer.ManagedFileInfo {
        managedFilesCacheTestGate?.beforeProtocolLock(projectRoot)
        return resolveManagedFilesUnderLock(projectRoot)
    }

    @Synchronized
    private fun resolveManagedFilesUnderLock(projectRoot: Path): Analyzer.ManagedFileInfo {
        val now = nanoTimeSource()
        val cached = managedFilesCache[projectRoot]
        if (cached != null && now - cached.first < managedFilesTtl.inWholeNanoseconds) {
            return cached.second
        }
        if (cached != null) {
            managedFilesCache.invalidate(projectRoot)
        }

        return managedFilesCache.computeIfAbsent(projectRoot) {
            managedFilesCacheTestGate?.afterMissBeforeResolution(projectRoot)
            managedFilesResolutionCount++
            now to findProjectManagedFiles(projectRoot, RepositoryConfiguration())
        }.second
    }

    internal fun managedFilesCacheSize(): Long = managedFilesCache.size()

    @Synchronized
    internal fun managedFilesResolutionCount(): Long = managedFilesResolutionCount

    private fun findProjectManagedFiles(
        projectRoot: Path,
        repositoryConfiguration: RepositoryConfiguration,
    ) = Analyzer(AnalyzerConfiguration()).findManagedFiles(
        absoluteProjectPath = projectRoot.toFile(), // ORT API requires java.io.File
        packageManagers = supportedPackageManagers(),
        repositoryConfiguration = repositoryConfiguration
    )
}

/**
 * The package-manager factories used for managed-file discovery: every factory in
 * [PackageManagerFactory.ALL] except the `Unmanaged` one. Keeping `Unmanaged` out ensures a
 * directory without real manifests is never reported as a project (see the "no supported
 * projects" precondition in [DependencyAnalyzer.analyzeDependencies]).
 */
internal fun supportedPackageManagers(): List<PackageManagerFactory> =
    PackageManagerFactory.ALL.values.filter { it.descriptor.id != "Unmanaged" }
