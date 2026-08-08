package dev.rnett.sources.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.ossreviewtoolkit.model.Package
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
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
    private val viewCacheManager: ViewCacheManager = ViewCacheManager(
        viewCacheMaxEntries = viewCacheMaxEntries,
    ),
    private val scopeFilterService: ScopeFilterService = ScopeFilterService(),
    private val viewStalenessChecker: ViewStalenessChecker = ViewStalenessChecker(
        dependencyAnalyzer = dependencyAnalyzer,
        env = env,
        scopeFilterService = scopeFilterService,
        viewCacheManager = viewCacheManager,
    ),
    private val platformLinkService: PlatformLinkService = PlatformLinkService(
        contentDedupCalculator = contentDedupCalculator,
    ),
) {
    private val logger = LoggerFactory.getLogger(SourcesViewService::class.java)
    private val json = Json { prettyPrint = true }

    companion object {
        private const val MAX_CACHE_SIZE = 100
    }

    internal var capacityEvictionVictimSelectorForTest
        get() = viewCacheManager.capacityEvictionVictimSelectorForTest
        set(value) {
            viewCacheManager.capacityEvictionVictimSelectorForTest = value
        }

    internal var materializeFn
        get() = platformLinkService.materializeFn
        set(value) {
            platformLinkService.materializeFn = value
        }

    suspend fun sync(
        projectRoot: Path,
        scopes: Set<String> = emptySet(),
        mode: SyncMode = SyncMode.CACHED,
        options: DependencyRequestOptions = DependencyRequestOptions(),
    ): SessionView {
        val cacheKey = ViewCacheKey.create(projectRoot, scopes)
        // Evict from in-memory cache only when analysis needs refreshing; REDOWNLOAD_SOURCES reuses cached analysis.
        if (mode == SyncMode.REFRESH_ANALYSIS || mode == SyncMode.FULL_REFRESH) {
            viewCacheManager.evictBothCaches(cacheKey)
        }
        if (mode != SyncMode.REDOWNLOAD_SOURCES) {
            viewCacheManager.getValidCachedView(cacheKey)?.let { return it }
        }
        return viewCacheManager.withPerViewMutex(cacheKey) {
            if (mode != SyncMode.REDOWNLOAD_SOURCES) {
                viewCacheManager.getValidCachedView(cacheKey)?.let { return@withPerViewMutex it }
            }
            val analyzeResult = dependencyAnalyzer.analyzeDependencies(
                projectRoot,
                options = options,
                force = mode == SyncMode.REFRESH_ANALYSIS || mode == SyncMode.FULL_REFRESH
            )
            val filteredPackages = scopeFilterService.filterPackagesByScopes(analyzeResult.result, scopes)
            val potentiallyKmp = KmpPlatformSuffixes.hasAnyPlatformSuffix(
                filteredPackages.map { it.id.name },
            )
            val sessionId = UUID.randomUUID().toString()
            val baseDir = env.viewsDir.resolve(sessionId)
            val sourcesDir = baseDir.resolve("sources")
            // Reuse managed files from analyzeDependencies to avoid a duplicate findManagedFiles call (Invariant #29).
            val depHash = dependencyAnalyzer.computeDepHash(projectRoot, analyzeResult.managedFiles)
            try {
                baseDir.createDirectories()
                sourcesDir.createDirectories()
                scopeFilterService.validateDependencyIdentifiers(filteredPackages, sourcesDir)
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
                viewCacheManager.putView(cacheKey, sessionView)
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
    }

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
            platformLinkService.createArtifactLinkPlans(downloaded)
        } else {
            downloaded.map { ArtifactLinkPlan.FullDirectory(it.dependency, it.casPath) }
        }
        val materialized = plans.chunked(parallelism.coerceAtLeast(1)).flatMap { chunk ->
            chunk.map { plan ->
                async {
                    try {
                        materializeFn(plan, sourcesDir)
                        platformLinkService.manifestDependency(plan) to null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.warn("Failed to materialize dependency ${plan.dependency.id}: ${e.message}")
                        platformLinkService.cleanupPartialLink(plan.dependency, sourcesDir)
                        null to FailedDependency(plan.dependency.id, DependencyFailureReason.INTERNAL)
                    }
                }
            }.awaitAll()
        }
        val dependencies = materialized.mapNotNull { it.first }
        val materializeFailures = materialized.mapNotNull { it.second }
        dependencies to (downloadFailures + materializeFailures)
    }

    suspend fun check(projectRoot: Path, scopes: Set<String> = emptySet()): StalenessCheck =
        viewStalenessChecker.check(projectRoot, scopes)

    fun getView(projectRoot: Path, scopes: Set<String> = emptySet()): SessionView? =
        viewCacheManager.getView(projectRoot, scopes)

    fun evictView(projectRoot: Path, scopes: Set<String> = emptySet()) {
        viewCacheManager.evictView(projectRoot, scopes)
    }

    internal fun viewCacheKeysSnapshot(): Set<ViewCacheKey> = viewCacheManager.keysSnapshot()

    internal fun syncMutexKeysSnapshot(): Set<ViewCacheKey> = viewCacheManager.syncMutexKeysSnapshot()

    internal fun syncMutexUsersForTest(key: ViewCacheKey): Int? = viewCacheManager.syncMutexUsersForTest(key)

    internal fun installIdleSyncMutexHolderForTest(key: ViewCacheKey) {
        viewCacheManager.installIdleSyncMutexHolderForTest(key)
    }
}
