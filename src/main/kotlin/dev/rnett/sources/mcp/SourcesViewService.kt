package dev.rnett.sources.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.ossreviewtoolkit.model.AnalyzerResult
import org.ossreviewtoolkit.model.Identifier
import org.ossreviewtoolkit.model.Package
import org.ossreviewtoolkit.model.Scope
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration as KotlinDuration
import kotlin.time.Duration.Companion.minutes

internal class ServerBusyException : IOException(BARRIER_BUSY_MESSAGE)

private const val BARRIER_BUSY_MESSAGE =
    "Server is busy preparing dependency sources for another operation; retry shortly."

internal fun resolveParallelism(env: Map<String, String> = System.getenv()): Int =
    (env["SOURCES_VIEW_PARALLELISM"]?.toIntOrNull()
        ?: Runtime.getRuntime().availableProcessors()).coerceAtLeast(1)

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class SourcesViewService(
    private val dependencyAnalyzer: DependencyAnalyzer,
    private val downloader: DependencySourcesDownloader,
    private val env: SourcesMcpEnvironment = SourcesMcpEnvironment.fromEnv(),
    dedupCacheMaxEntries: Int = 100,
    private val contentDedupCalculator: ContentDedupCalculator = ContentDedupCalculator(
        BoundedLruCache(dedupCacheMaxEntries),
    ),
    private val casGcBarrierTimeout: KotlinDuration = 10.minutes,
    private val viewCacheMaxEntries: Int = MAX_CACHE_SIZE,
    private val parallelism: Int = resolveParallelism(),
) {
    private val logger = LoggerFactory.getLogger(SourcesViewService::class.java)
    private val json = Json { prettyPrint = true }
    private val kmpPairResolver = KmpPairResolver()

    companion object {
        private const val MAX_CACHE_SIZE = 100
        private val isWindows: Boolean = System.getProperty("os.name").lowercase().contains("win")
        private const val WINDOWS_MAX_PATH = 260
        private const val JUNCTION_PATH_WARN_THRESHOLD = 200
        private const val MAX_MANIFEST_SIZE = 10L * 1024 * 1024 // 10MB
        private const val MAX_DEPENDENCIES = 50_000
    }

    private class SyncMutexEntry(
        val mutex: Mutex = Mutex(),
        var users: Int = 0,
    )

    private val viewCache = ConcurrentHashMap<ViewCacheKey, SessionView>()
    private val syncMutexes = ConcurrentHashMap<ViewCacheKey, SyncMutexEntry>()

    internal var capacityEvictionVictimSelectorForTest: ((Set<ViewCacheKey>, Int) -> List<ViewCacheKey>)? = null
    internal var materializeFn: suspend (ArtifactLinkPlan, Path) -> Unit = { plan, sourcesDir ->
        materializeArtifactInternal(plan, sourcesDir)
    }

    init {
        require(viewCacheMaxEntries > 0) { "viewCacheMaxEntries must be positive" }
    }

    /**
     * Analyzes project dependencies, downloads all source artifacts, and creates a view directory
     * containing symlinks (junctions on Windows) to every dependency's source tree.
     *
     * @param projectRoot absolute path to the project root directory (any ecosystem supported by ORT).
     * @param scopes filter dependencies by ORT scope name (OR logic). Empty set includes all dependencies.
     * @param mode controls caching behavior. Use [SyncMode.CACHED] for full caching,
     *   [SyncMode.REFRESH_ANALYSIS] to force ORT re-analysis (reuses cached downloads),
     *   [SyncMode.REDOWNLOAD_SOURCES] to force re-download, or [SyncMode.FULL_REFRESH] for both.
     * @return [SessionView] containing the `viewPath` directory for source exploration, plus manifest metadata.
     */
    suspend fun sync(
        projectRoot: Path,
        scopes: Set<String> = emptySet(),
        mode: SyncMode = SyncMode.CACHED,
    ): SessionView {
        val cacheKey = ViewCacheKey.create(projectRoot, scopes)

        // Evict from in-memory cache only when analysis needs refreshing.
        // REDOWNLOAD_SOURCES reuses cached analysis — let the caller reach download code but
        // bypass the early-return cache hit for that mode.
        if (mode == SyncMode.REFRESH_ANALYSIS || mode == SyncMode.FULL_REFRESH) {
            viewCache.remove(cacheKey)
        }

        // REDOWNLOAD_SOURCES proceeds past the cache check to force re-download while reusing analysis.
        if (mode != SyncMode.REDOWNLOAD_SOURCES) {
            getValidCachedView(cacheKey)?.let { return it }
        }

        val entry = syncMutexes.compute(cacheKey) { _, existing ->
            (existing ?: SyncMutexEntry()).also { it.users++ }
        }!!
        return try {
            entry.mutex.withLock {
                // REDOWNLOAD_SOURCES bypasses the cached-view shortcut to force re-download.
                if (mode != SyncMode.REDOWNLOAD_SOURCES) {
                    getValidCachedView(cacheKey)?.let { return@withLock it }
                }
                val analyzeResult = dependencyAnalyzer.analyzeDependencies(
                    projectRoot,
                    force = mode == SyncMode.REFRESH_ANALYSIS || mode == SyncMode.FULL_REFRESH
                )

                val filteredPackages = filterPackagesByScopes(analyzeResult.result, scopes)
                val potentiallyKmp = KmpPlatformSuffixes.hasAnyPlatformSuffix(
                    filteredPackages.map { it.id.name },
                )

                val sessionId = UUID.randomUUID().toString()
                val baseDir = env.viewsDir.resolve(sessionId)
                val sourcesDir = baseDir.resolve("sources")

                // Reuse managed files from analyzeDependencies — avoids duplicate findManagedFiles call (Invariant #29).
                val depHash = dependencyAnalyzer.computeDepHash(projectRoot, analyzeResult.managedFiles)

                try {
                    baseDir.createDirectories()
                    sourcesDir.createDirectories()

                    // Pre-validate all dependency identifiers before processing
                    validateDependencyIdentifiers(filteredPackages, sourcesDir)

                    val barrier = try {
                        FileLockManager.acquireSuspend(
                            env.casGcBarrierLockFile,
                            timeout = casGcBarrierTimeout,
                        )
                    } catch (exception: LockAcquisitionException) {
                        logger.warn("Failed to acquire the CAS garbage-collection barrier", exception)
                        throw ServerBusyException()
                    }

                    val manifest = try {
                        val (dependencies, failedDependencies) = downloadAndLinkDependencies(
                            packages = filteredPackages,
                            sourcesDir = sourcesDir,
                            redownload = mode == SyncMode.REDOWNLOAD_SOURCES || mode == SyncMode.FULL_REFRESH,
                            deduplicate = potentiallyKmp,
                        )

                        ViewManifest(
                            sessionId = sessionId,
                            timestamp = Instant.now().toString(),
                            projectRoot = projectRoot.toAbsolutePath().normalize().toString(),
                            scopes = scopes,
                            depHash = depHash,
                            dependencies = dependencies,
                            failedDependencies = failedDependencies,
                        ).also { completedManifest ->
                            baseDir.resolve("manifest.json").writeText(
                                json.encodeToString(ViewManifest.serializer(), completedManifest)
                            )
                        }
                    } finally {
                        barrier.release()
                    }

                    val sessionView = SessionView(
                        sessionId = sessionId,
                        baseDir = baseDir,
                        sourcesDir = sourcesDir,
                        manifest = manifest,
                    )

                    viewCache[cacheKey] = sessionView
                    evictCacheIfNecessary()
                    sessionView
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (baseDir.exists()) {
                        baseDir.deleteRecursively()
                    }
                    throw e
                }
            }
        } finally {
            syncMutexes.compute(cacheKey) { _, existing ->
                if (existing == null) {
                    null
                } else {
                    existing.users--
                    if (existing.users == 0) null else existing
                }
            }
        }
    }

    private fun filterPackagesByScopes(
        result: AnalyzerResult,
        scopes: Set<String>,
    ): List<Package> {
        val allDepsWithScopes = extractDependenciesWithScopes(result)
        return if (scopes.isEmpty()) {
            allDepsWithScopes.map { it.first }
        } else {
            allDepsWithScopes.filter { (_, depScopes) ->
                depScopes.any { depScope ->
                    scopes.any { userScope ->
                        depScope == userScope || depScope.endsWith(":$userScope")
                    }
                }
            }.map { it.first }
        }
    }

    private fun validateDependencyIdentifiers(packages: List<Package>, sourcesDir: Path) {
        val allowlist = Regex("^[a-zA-Z0-9._\\[\\]-]*$")

        for (pkg in packages) {
            val components = listOf(
                "ecosystem" to pkg.id.type,
                "namespace" to pkg.id.namespace,
                "name" to pkg.id.name,
                "version" to pkg.id.version,
            )
            for ((fieldName, value) in components) {
                require(!value.contains("/") && !value.contains("\\")) {
                    "Dependency $fieldName contains path separator: '$value'"
                }
                require(allowlist.matches(value)) {
                    "Dependency $fieldName contains unsafe characters: '$value'"
                }
            }

            val testPath = sourcesDir.resolve("${pkg.id.type}/${pkg.id.namespace}/${pkg.id.name}/${pkg.id.version}").normalize()
            require(testPath.startsWith(sourcesDir)) {
                "Dependency path escapes sources directory"
            }
        }
    }

    private data class DownloadedArtifact(
        val dependency: ViewDependency,
        val casPath: Path,
    )

    private suspend fun downloadAndLinkDependencies(
        packages: List<Package>,
        sourcesDir: Path,
        redownload: Boolean,
        deduplicate: Boolean,
    ): Pair<List<ViewDependency>, List<FailedDependency>> = coroutineScope {
        val results = packages.chunked(parallelism.coerceAtLeast(1)).flatMap { chunk ->
            chunk.map { pkg ->
                async {
                    try {
                        val casPath = withContext(Dispatchers.IO) {
                            downloader.downloadSources(pkg, forceRedownload = redownload)
                        }
                        val relativeCasKey = env.casDir.toAbsolutePath().normalize()
                            .relativize(casPath.toAbsolutePath().normalize())
                            .joinToString("/") { it.toString() }
                        val dependency = ViewDependency(
                            id = pkg.id.toCoordinates(),
                            casKey = relativeCasKey,
                            ecosystem = pkg.id.type,
                            namespace = pkg.id.namespace,
                            name = pkg.id.name,
                            version = pkg.id.version,
                        )
                        DownloadedArtifact(dependency, casPath) to null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: LockAcquisitionException) {
                        throw e
                    } catch (e: Exception) {
                        logger.warn("Failed to process dependency ${pkg.id.toCoordinates()}: ${e.message}")
                        val reason = when (e) {
                            is NoSourceAvailableException -> DependencyFailureReason.NO_SOURCE_AVAILABLE
                            is DownloadFailedException -> DependencyFailureReason.DOWNLOAD_FAILED
                            else -> DependencyFailureReason.INTERNAL
                        }
                        null to FailedDependency(pkg.id.toCoordinates(), reason)
                    }
                }
            }.awaitAll()
        }

        val downloaded = results.mapNotNull { it.first }
        val downloadFailures = results.mapNotNull { it.second }
        val plans = if (deduplicate) {
            createArtifactLinkPlans(downloaded)
        } else {
            downloaded.map { ArtifactLinkPlan.FullDirectory(it.dependency, it.casPath) }
        }

        val materialized = plans.chunked(parallelism.coerceAtLeast(1)).flatMap { chunk ->
            chunk.map { plan ->
                async {
                    try {
                        materializeFn(plan, sourcesDir)
                        manifestDependency(plan) to null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.warn("Failed to materialize dependency ${plan.dependency.id}: ${e.message}")
                        cleanupPartialLink(plan.dependency, sourcesDir)
                        null to FailedDependency(plan.dependency.id, DependencyFailureReason.INTERNAL)
                    }
                }
            }.awaitAll()
        }
        val dependencies = materialized.mapNotNull { it.first }
        val materializeFailures = materialized.mapNotNull { it.second }
        dependencies to (downloadFailures + materializeFailures)
    }

    private suspend fun cleanupPartialLink(dependency: ViewDependency, sourcesDir: Path) {
        val linkDir = dependencyLinkDir(dependency, sourcesDir)
        runCatching {
            withContext(Dispatchers.IO) {
                if (linkDir.exists()) linkDir.deleteRecursively()
            }
        }.onFailure { failure ->
            logger.warn("Failed to clean partial link state for ${dependency.id}", failure)
        }
    }

    private suspend fun createArtifactLinkPlans(
        artifacts: List<DownloadedArtifact>,
    ): List<ArtifactLinkPlan> {
        val byId = artifacts.associateBy { it.dependency.id }
        val dedupByPlatformId = mutableMapOf<String, DedupResult>()

        for (pair in kmpPairResolver.resolve(artifacts.map { it.dependency })) {
            val common = byId[pair.common.id] ?: continue
            val platform = byId[pair.platform.id] ?: continue
            val result = try {
                contentDedupCalculator.calculate(
                    common = common.dependency,
                    platform = platform.dependency,
                    platformLabel = pair.platformLabel,
                    commonCasDir = common.casPath,
                    platformCasDir = platform.casPath,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(
                    "Dedup calculation failed for pair ${common.dependency.id} / ${platform.dependency.id}",
                )
                DedupResult.EMPTY
            }
            if (result != DedupResult.EMPTY) {
                val existing = dedupByPlatformId[platform.dependency.id] ?: DedupResult.EMPTY
                dedupByPlatformId[platform.dependency.id] = DedupResult(
                    exclusions = existing.exclusions + result.exclusions,
                    suffixRenames = existing.suffixRenames + result.suffixRenames,
                )
            }
        }

        return artifacts.map { artifact ->
            val result = dedupByPlatformId[artifact.dependency.id]
            if (result == null || result == DedupResult.EMPTY) {
                ArtifactLinkPlan.FullDirectory(artifact.dependency, artifact.casPath)
            } else {
                ArtifactLinkPlan.ConstructedDirectory(
                    dependency = artifact.dependency,
                    casPath = artifact.casPath,
                    exclusions = result.exclusions.mapTo(linkedSetOf()) { it.relativePath },
                    suffixRenames = result.suffixRenames.associate { it.originalPath to it.suffixedName },
                )
            }
        }
    }

    private fun dependencyLinkDir(dependency: ViewDependency, sourcesDir: Path): Path = sourcesDir.resolve(
        "${dependency.ecosystem}/${dependency.namespace}/${dependency.name}/${dependency.version}",
    ).normalize()

    private suspend fun materializeArtifactInternal(plan: ArtifactLinkPlan, sourcesDir: Path) {
        val dependency = plan.dependency
        val linkDir = dependencyLinkDir(dependency, sourcesDir)
        withContext(Dispatchers.IO) {
            linkDir.parent.createDirectories()
        }

        when (plan) {
            is ArtifactLinkPlan.FullDirectory -> {
                if (!linkDir.exists()) createLink(linkDir, plan.casPath)
            }
            is ArtifactLinkPlan.ConstructedDirectory -> materializeConstructedDirectory(plan, linkDir)
        }
    }

    private suspend fun materializeConstructedDirectory(
        plan: ArtifactLinkPlan.ConstructedDirectory,
        linkDir: Path,
    ) = withContext(Dispatchers.IO) {
        linkDir.createDirectories()
        Files.walk(plan.casPath).use { paths ->
            paths.filter { Files.isRegularFile(it) }.forEach { sourceFile ->
                val relativePath = plan.casPath.relativize(sourceFile)
                val relativeName = relativePath.toString().replace('\\', '/')
                if (relativeName in plan.exclusions) return@forEach

                val exposedPath = plan.suffixRenames[relativeName]?.let(Path::of) ?: relativePath
                val linkFile = linkDir.resolve(exposedPath)
                linkFile.parent.createDirectories()
                createPerFileLink(linkFile, sourceFile)
            }
        }
    }

    private fun createPerFileLink(linkFile: Path, sourceFile: Path) {
        if (!isWindows) {
            Files.createSymbolicLink(linkFile, sourceFile)
            return
        }

        try {
            Files.createSymbolicLink(linkFile, sourceFile)
        } catch (_: IOException) {
            logger.warn("Per-file symlink unavailable for $linkFile, falling back to copy")
            Files.copy(sourceFile, linkFile, COPY_ATTRIBUTES, REPLACE_EXISTING)
        }
    }

    private fun manifestDependency(plan: ArtifactLinkPlan): ViewDependency = when (plan) {
        is ArtifactLinkPlan.FullDirectory -> plan.dependency
        is ArtifactLinkPlan.ConstructedDirectory -> plan.dependency.copy(
            dedup = ArtifactDedupMetadata(
                excludedFiles = plan.exclusions,
                renamedFiles = plan.suffixRenames,
            ),
        )
    }

    /**
     * Performs a lightweight staleness check by comparing the hash of the project's dependency
     * declaration files against the stored hash from the most recently synced view.
     *
     * @param projectRoot absolute path to the project root directory.
     * @param scopes filter dependencies by ORT scope name. Empty set matches any view.
     * @return [StalenessCheck] with `fresh: true` when hashes match (view is current),
     *   `fresh: false` or `viewExists: false` when `sync()` is needed, plus diagnostic fields.
     */
    suspend fun check(projectRoot: Path, scopes: Set<String> = emptySet()): StalenessCheck {
        val currentDepHash: String = try {
            dependencyAnalyzer.computeDepHash(projectRoot)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Ordinary hash failures remain the specified non-error empty-hash result.
            return StalenessCheck(
                viewExists = false,
                fresh = false,
                age = null,
                depHash = null,
                currentDepHash = "",
                dependencyCount = null,
            )
        }

        val normalizedRoot = runCatching { projectRoot.toAbsolutePath().normalize().toRealPath() }
            .getOrDefault(projectRoot.toAbsolutePath().normalize())

        val candidates = mutableListOf<ViewManifest>()

        // In-memory cache: entries whose normalized root matches, whose view directory still exists
        // (dead entries are evicted), and whose scope set matches the scope rule. A check never adds entries.
        for ((key, view) in viewCache.entries) {
            if (key.normalizedProjectRoot != normalizedRoot) continue
            if (!view.isValid()) {
                viewCache.remove(key)
                logger.warn("Evicted stale cache entry for view ${view.sessionId} - directory no longer exists")
                continue
            }
            if (!matchesScopeRule(key.scopes, scopes)) continue
            candidates += view.manifest
        }

        // On-disk scan: view directories whose manifest passes the existing safety validation, whose
        // resolved project root matches, and whose scope set matches the scope rule.
        val viewsDir = env.viewsDir
        if (viewsDir.exists() && viewsDir.isDirectory()) {
            candidates += scanViewManifests(viewsDir, normalizedRoot, scopes)
        }

        if (candidates.isEmpty()) {
            return StalenessCheck(
                viewExists = false,
                fresh = false,
                age = null,
                depHash = null,
                currentDepHash = currentDepHash,
                dependencyCount = null,
            )
        }

        // Collapse candidates sharing a sessionId into one; the on-disk manifest is authoritative on
        // any divergence, so later (on-disk) entries overwrite earlier (cached) ones.
        val bySession = LinkedHashMap<String, ViewManifest>()
        for (manifest in candidates) {
            bySession[manifest.sessionId] = manifest
        }

        // Winner = greatest (parsed Instant timestamp, lexicographically greater sessionId).
        // Timestamps are compared chronologically, never as raw strings; unparseable timestamps rank
        // as Instant.EPOCH; sessionIds are unique, so the order is total with exactly one winner.
        val winner = bySession.values.maxWithOrNull(
            compareBy<ViewManifest> { parseTimestamp(it.timestamp) }
                .thenBy { it.sessionId }
        ) ?: return StalenessCheck(
            viewExists = false,
            fresh = false,
            age = null,
            depHash = null,
            currentDepHash = currentDepHash,
            dependencyCount = null,
        )

        val age = computeAge(winner.timestamp)
        return StalenessCheck(
            viewExists = true,
            fresh = winner.depHash == currentDepHash,
            age = age,
            depHash = winner.depHash,
            currentDepHash = currentDepHash,
            dependencyCount = winner.dependencies.size,
            scopes = winner.scopes,
            failedDependencies = winner.failedDependencies,
        )
    }

    private fun computeAge(timestamp: String): Duration? =
        runCatching { Duration.between(Instant.parse(timestamp), Instant.now()) }.getOrNull()

    private fun parseTimestamp(timestamp: String): Instant =
        runCatching { Instant.parse(timestamp) }.getOrDefault(Instant.EPOCH)

    private fun matchesScopeRule(manifestScopes: Set<String>, requested: Set<String>): Boolean =
        requested.isEmpty() || manifestScopes == requested

    private fun scanViewManifests(
        viewsDir: Path,
        normalizedRoot: Path,
        scopes: Set<String>,
    ): List<ViewManifest> {
        val viewDirs = Files.list(viewsDir).use { stream ->
            stream.filter { it.isDirectory() }.toList()
        }

        val candidates = mutableListOf<ViewManifest>()

        for (dir in viewDirs) {
            val manifestFile = dir.resolve("manifest.json")
            if (!manifestFile.exists()) continue

            if (manifestFile.toFile().length() > MAX_MANIFEST_SIZE) {
                logger.warn("Skipping oversized manifest: $manifestFile")
                continue
            }

            val manifest = runCatching {
                json.decodeFromString(ViewManifest.serializer(), manifestFile.readText())
            }.getOrNull() ?: continue

            if (manifest.dependencies.size > MAX_DEPENDENCIES) {
                logger.warn("Skipping manifest with too many dependencies: ${manifest.dependencies.size}")
                continue
            }

            // Safety validation: reject UNC paths (both `\\` and `//` prefixes), overlength strings,
            // and non-local paths. All checks run on the raw deserialized string before any `Path.of`
            // or `resolve` construction (Invariant #17).
            val projectRootStr = manifest.projectRoot
            val safeToResolve = projectRootStr.length <= MAX_PROJECT_ROOT_LENGTH &&
                !isUncPathPrefix(projectRootStr) &&
                (isWindows && projectRootStr.matches(Regex("^[A-Za-z]:\\\\.*")) ||
                 !isWindows && projectRootStr.startsWith("/"))

            if (!safeToResolve) continue

            val resolved = runCatching {
                Path.of(projectRootStr).toAbsolutePath().normalize().toRealPath().toString()
            }.getOrNull() ?: continue

            if (resolved != normalizedRoot.toString()) continue

            // Scope rule: exact set equality when scoped, all variants when empty.
            if (matchesScopeRule(manifest.scopes, scopes)) {
                candidates += manifest
            }
        }

        return candidates
    }

    /**
     * Returns the cached [SessionView] for the given project root and scopes, or `null` if no
     * view has been synced for this combination.
     *
     * @param projectRoot absolute path to the project root directory.
     * @param scopes scope filter used during the sync call.
     * @return the cached [SessionView], or `null` if not found.
     */
    fun getView(projectRoot: Path, scopes: Set<String> = emptySet()): SessionView? {
        val cacheKey = ViewCacheKey.create(projectRoot, scopes)
        return getValidCachedView(cacheKey)
    }

    /**
     * Removes the cached [SessionView] for the given project root and scopes from the in-memory cache only.
     * Does not delete the view directory or manifest from disk.
     *
     * @param projectRoot absolute path to the project root directory.
     * @param scopes scope filter used during the sync call.
     */
    fun evictView(projectRoot: Path, scopes: Set<String> = emptySet()) {
        val cacheKey = ViewCacheKey.create(projectRoot, scopes)
        viewCache.remove(cacheKey)
    }

    internal fun viewCacheKeysSnapshot(): Set<ViewCacheKey> = viewCache.keys.toSet()

    internal fun syncMutexKeysSnapshot(): Set<ViewCacheKey> = syncMutexes.keys.toSet()

    internal fun syncMutexUsersForTest(key: ViewCacheKey): Int? {
        var users: Int? = null
        syncMutexes.computeIfPresent(key) { _, entry ->
            users = entry.users
            entry
        }
        return users
    }

    internal fun installIdleSyncMutexHolderForTest(key: ViewCacheKey) {
        require(viewCache.containsKey(key)) { "An idle holder requires an existing view-cache key" }
        syncMutexes.compute(key) { _, existing ->
            require(existing == null) { "A sync-mutex holder already exists for the key" }
            SyncMutexEntry()
        }
    }

    private suspend fun createLink(linkPath: Path, targetPath: Path) {
        if (isWindows) {
            createJunction(linkPath, targetPath)
        } else {
            withContext(Dispatchers.IO) {
                Files.createSymbolicLink(linkPath, targetPath)
            }
        }
    }

    private suspend fun createJunction(linkPath: Path, targetPath: Path) {
        if (linkPath.exists()) return

        val linkStr = linkPath.toAbsolutePath().normalize().toString()
        val targetStr = targetPath.toAbsolutePath().normalize().toString()
        val linkPathStr = linkPath.fileName.toString()

        if (linkStr.length > JUNCTION_PATH_WARN_THRESHOLD) {
            logger.warn("Junction path ($linkStr) may approach Windows MAX_PATH ($WINDOWS_MAX_PATH chars) limit (${linkStr.length} chars)")
        }

        withContext(Dispatchers.IO) {
            val process = ProcessBuilder("cmd", "/d", "/c", "mklink", "/J", linkStr, targetStr)
                .redirectErrorStream(true)
                .start()

            val exited = process.waitFor(30, TimeUnit.SECONDS)
            if (!exited) {
                process.destroyForcibly()
                throw RuntimeException("mklink /J timed out creating junction for $linkPathStr")
            }
            val exitCode = process.exitValue()
            if (exitCode != 0) {
                val error = process.inputStream.bufferedReader().readText()
                if (!linkPath.exists()) {
                    throw RuntimeException("Failed to create junction for $linkPathStr: $error")
                } else {
                    logger.warn("mklink /J reported non-zero exit code ($exitCode) but junction exists for $linkPathStr. May point to wrong target. Error: $error")
                }
            }
        }
    }

    private fun collectScopeDeps(
        scopes: Collection<Scope>,
        depToScopes: MutableMap<Identifier, MutableSet<String>>
    ) {
        for (scope in scopes) {
            for (depId in scope.collectDependencies()) {
                depToScopes.getOrPut(depId) { mutableSetOf() } += scope.name
            }
        }
    }

    private fun extractDependenciesWithScopes(result: AnalyzerResult): List<Pair<Package, Set<String>>> {
        val depToScopes = mutableMapOf<Identifier, MutableSet<String>>()
        val packagesById = result.packages.associateBy { it.id }

        collectScopeDeps(result.dependencyGraphs.values.flatMap { it.createScopes() }, depToScopes)
        collectScopeDeps(result.projects.flatMap { it.scopes }, depToScopes)

        return depToScopes.mapNotNull { (id, scopes) ->
            packagesById[id]?.let { it to scopes }
        }
    }

    private fun SessionView.isValid(): Boolean = baseDir.exists() && sourcesDir.exists()

    private fun getValidCachedView(key: ViewCacheKey): SessionView? {
        val view = viewCache[key] ?: return null
        if (view.isValid()) return view
        viewCache.remove(key)
        logger.warn("Evicted stale cache entry for view ${view.sessionId} - directory no longer exists")
        return null
    }

    /**
     * Immediately trims [viewCache] to [viewCacheMaxEntries] using the existing approximate order.
     *
     * Paired registry cleanup removes idle holders, but retains in-flight holders so overlapping
     * callers keep one mutex. The final registered caller then removes the holder (Invariant #32's
     * in-flight exemption). A later in-flight sync may legitimately reinsert the evicted view.
     */
    private fun evictCacheIfNecessary() {
        if (viewCache.size <= viewCacheMaxEntries) return

        val excess = viewCache.size - viewCacheMaxEntries
        val snapshot = viewCache.keys.toSet()
        val keysToEvict = capacityEvictionVictimSelectorForTest?.invoke(snapshot, excess)?.also { selected ->
            require(selected.size == excess) { "Capacity victim selector must return exactly $excess keys" }
            require(selected.toSet().size == selected.size) { "Capacity victim selector returned duplicate keys" }
            require(selected.all(snapshot::contains)) { "Capacity victim selector returned an unknown key" }
        } ?: viewCache.keys.take(excess)

        for (key in keysToEvict) {
            viewCache.remove(key)
            syncMutexes.computeIfPresent(key) { _, entry ->
                if (entry.users == 0) null else entry
            }
        }
    }
}