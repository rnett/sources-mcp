package dev.rnett.sources.mcp

import dev.rnett.sources.mcp.config.ConfigWarningCode
import dev.rnett.sources.mcp.config.ConfigWarning
import dev.rnett.sources.mcp.config.EffectiveOrtConfig
import dev.rnett.sources.mcp.config.OrtConfigLoader
import dev.rnett.sources.mcp.config.validateDeserializedPath
import org.ossreviewtoolkit.analyzer.Analyzer
import org.ossreviewtoolkit.analyzer.PackageManagerFactory
import org.ossreviewtoolkit.model.AnalyzerResult
import org.ossreviewtoolkit.model.utils.convertToDependencyGraph
import org.slf4j.LoggerFactory
import java.io.File
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Result of analyzing dependencies, carrying both the analysis output
 * and the managed files metadata used for caching, plus effective ORT config.
 */
data class AnalyzeResult(val result: AnalyzerResult, val managedFiles: Analyzer.ManagedFileInfo, val effective: EffectiveOrtConfig = EffectiveOrtConfig(
    mergedAnalyzerConfiguration = org.ossreviewtoolkit.model.config.AnalyzerConfiguration(),
    repositoryConfiguration = org.ossreviewtoolkit.model.config.RepositoryConfiguration(),
    globalFile = null,
    globalMtimeMs = null,
    repoFile = null,
    repoMtimeMs = null,
    envSnapshotHash = "",
    warnings = emptyList()
))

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
 */
interface ManagedFilesCacheTestGate {
    fun beforeProtocolLock(projectRoot: Path)
    fun afterMissBeforeResolution(projectRoot: Path)
}

class DependencyAnalyzer(
    private val cacheService: DependencyCacheService = DependencyCacheService(),
    managedFilesCacheMaxEntries: Int = 100,
    private val managedFilesTtl: Duration = 60.seconds,
    private val nanoTimeSource: () -> Long = System::nanoTime,
    private val managedFilesCacheTestGate: ManagedFilesCacheTestGate? = null,
    private val ortConfigLoader: OrtConfigLoader = OrtConfigLoader()
) {
    private val logger = LoggerFactory.getLogger(DependencyAnalyzer::class.java)
    private val managedFilesCache =
        BoundedLruCache<Path, Pair<Long, Analyzer.ManagedFileInfo>>(managedFilesCacheMaxEntries)
    private var managedFilesResolutionCount = 0L

    fun analyzeDependencies(
        projectRoot: Path,
        options: DependencyRequestOptions = DependencyRequestOptions(),
        force: Boolean = false,
        scopes: Set<String> = emptySet(),
        sessionId: String? = null
    ): AnalyzeResult {
        if (!projectRoot.exists()) {
            logger.warn("Dependency analysis rejected non-existent project root: {}", projectRoot)
            throw ProjectAnalysisException.RootNotFound()
        }
        if (!projectRoot.isDirectory()) {
            logger.warn("Dependency analysis rejected non-directory project root: {}", projectRoot)
            throw ProjectAnalysisException.RootNotDirectory()
        }

        val explicitGlobal = options.ortConfigFile?.takeIf { it.isNotBlank() }?.let { raw ->
            if (!validateDeserializedPath(raw)) {
                logger.warn("ortConfigFile failed validation: {}", raw.take(100))
                null
            } else File(raw)
        }
        val explicitRepo = options.ortRepoConfigFile?.takeIf { it.isNotBlank() }?.let { raw ->
            if (!validateDeserializedPath(raw)) {
                logger.warn("ortRepoConfigFile failed validation: {}", raw.take(100))
                null
            } else File(raw)
        }

        val effective = ortConfigLoader.loadEffective(
            projectRoot = projectRoot,
            explicitGlobal = explicitGlobal,
            explicitRepo = explicitRepo,
            scopes = scopes,
            sessionId = sessionId,
            fresh = force
        )

        val managedFiles = findProjectManagedFiles(projectRoot, effective)

        if (managedFiles.managedFiles.isEmpty()) {
            logger.warn("Dependency analysis found no supported projects under project root: {}", projectRoot)
            throw ProjectAnalysisException.NoSupportedProjects()
        }

        rejectInsecureSetupPyIfNeeded(managedFiles, effective)

        if (!force) {
            val cachedResult = cacheService.getCachedResult(managedFiles)
            if (cachedResult != null) {
                return AnalyzeResult(cachedResult, managedFiles, effective)
            }
        }

        val analyzer = Analyzer(effective.mergedAnalyzerConfiguration)
        val ortResult = analyzer.analyze(managedFiles).analyzer!!.result.convertToDependencyGraph()

        val issues = ortResult?.issues.orEmpty()
        if (issues.isNotEmpty()) {
            val errorDetails = issues.entries.joinToString("\n") { (id, projectIssues) ->
                "Project ${id.toCoordinates()}:\n  ${projectIssues.joinToString("\n  ") { it.message }}"
            }
            logger.error("Dependency analysis failed with the following issues:\n{}", errorDetails)
            throw ProjectAnalysisFailedException()
        }

        return AnalyzeResult(cacheService.saveResult(managedFiles, ortResult), managedFiles, effective)
    }

    private fun rejectInsecureSetupPyIfNeeded(
        managedFiles: Analyzer.ManagedFileInfo,
        effective: EffectiveOrtConfig
    ) {
        val insecure = effective.warnings.any { it.code == ConfigWarningCode.PIP_INSECURE_ENABLED }
        if (insecure) return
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
            now to findProjectManagedFiles(projectRoot, null)
        }.second
    }

    internal fun managedFilesCacheSize(): Long = managedFilesCache.size()

    @Synchronized
    internal fun managedFilesResolutionCount(): Long = managedFilesResolutionCount

    private fun findProjectManagedFiles(
        projectRoot: Path,
        effective: EffectiveOrtConfig?
    ): Analyzer.ManagedFileInfo {
        val analyzerConfig = effective?.mergedAnalyzerConfiguration ?: org.ossreviewtoolkit.model.config.AnalyzerConfiguration()
        val repoConfig = effective?.repositoryConfiguration ?: org.ossreviewtoolkit.model.config.RepositoryConfiguration()
        return Analyzer(analyzerConfig).findManagedFiles(
            absoluteProjectPath = projectRoot.toFile(),
            packageManagers = supportedPackageManagers(),
            repositoryConfiguration = repoConfig
        )
    }

    private fun findProjectManagedFiles(
        projectRoot: Path,
        repositoryConfiguration: org.ossreviewtoolkit.model.config.RepositoryConfiguration
    ): Analyzer.ManagedFileInfo = Analyzer(org.ossreviewtoolkit.model.config.AnalyzerConfiguration()).findManagedFiles(
        absoluteProjectPath = projectRoot.toFile(),
        packageManagers = supportedPackageManagers(),
        repositoryConfiguration = repositoryConfiguration
    )
}

internal fun supportedPackageManagers(): List<PackageManagerFactory> =
    PackageManagerFactory.ALL.values.filter { it.descriptor.id != "Unmanaged" }
